package com.par9uet.jm.domain.store

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.par9uet.jm.data.database.model.ComicGroupBackup
import com.par9uet.jm.data.database.dao.DownloadComicDao
import com.par9uet.jm.data.repository.nativecore.NativeCore
import java.util.Base64
import com.par9uet.jm.core.model.LocalSetting
import com.par9uet.jm.core.common.logError
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.AEADBadTagException

const val BACKUP_PROTECTION_NONE = "none"
const val BACKUP_PROTECTION_PASSWORD = "password"
const val BACKUP_PROTECTION_PATTERN = "pattern"
const val BACKUP_PROTECTION_BOTH = "both"

const val BACKUP_FORMAT_VERSION = 2

/** 用户选择要备份的内容类型 */
data class BackupContentOptions(
    val includeLocalSetting: Boolean = true,
    val includeComicCache: Boolean = false,
) {
    val isEmpty: Boolean get() = !includeLocalSetting && !includeComicCache
}

/** 备份元信息：版本、时间戳、保护方式与内容标记 */
data class BackupMeta(
    val version: Int = BACKUP_FORMAT_VERSION,
    val timestamp: Long = System.currentTimeMillis(),
    val protectionType: String = BACKUP_PROTECTION_NONE,
    val includeLocalSetting: Boolean = true,
    val includeComicCache: Boolean = false,
    val comicCacheCount: Int = 0,
    val encryptionSalt: String? = null,
)

/**
 * 缓存目录备份整体结构。
 */
data class ComicCacheBackup(
    val groups: List<ComicGroupBackup> = emptyList(),
)

/**
 * 新应用备份文件结构：元数据公开，内容使用密码/图案派生的 AES-GCM 密钥加密。
 */
data class BackupFile(
    val meta: BackupMeta,
    val data: JsonObject = JsonObject(),
    val encryptedData: String? = null,
    @Transient val catalogue: ComicCacheBackup? = null,
    @Transient val setting: LocalSetting? = null,
    @Transient val warning: String? = null,
)

data class RestorePlan(
    val setting: LocalSetting?,
    val groups: List<ComicGroupBackup>,
)

/** Positions are scoped to the immutable catalogue returned by decryptBackup. */
data class RestoreSelection(val defaultChecked: Boolean, val changed: Set<Int>)

class BackupManager(private val downloads: DownloadComicDao) {
    private val cipher = BackupCipher()
    private val gson: Gson = GsonBuilder()
        .disableHtmlEscaping()
        .create()

    private fun command(op: String, fields: JsonObject.() -> Unit) =
        NativeCore.plan(JsonObject().apply {
            addProperty("kind", "backup")
            add("command", JsonObject().apply {
                addProperty("op", op)
                fields()
            })
        })

    /** Must run off the UI thread, as with parsing, decryption and restore planning. */
    suspend fun createBackup(
        localSetting: LocalSetting?,
        options: BackupContentOptions,
        protectionType: String = BACKUP_PROTECTION_NONE,
        password: String? = null,
        pattern: String? = null,
    ): String {
        val fields: JsonObject.() -> Unit = {
            add("options", gson.toJsonTree(options))
            addProperty("protection", protectionType)
            addProperty("timestamp", System.currentTimeMillis())
            if (options.includeLocalSetting && localSetting != null) {
                // Device credentials must not even cross the JNI boundary.
                add("settings", gson.toJsonTree(localSetting.copy(appLockPassword = "", appLockPattern = "")))
            }
        }
        val prepared = if (options.includeComicCache) downloads.prepareBackup(JsonObject().apply(fields))
            else command("prepare", fields)
        val meta = gson.fromJson(prepared["meta"], BackupMeta::class.java)
        return gson.toJson(cipher.protect(meta, prepared["payload"].asString, password, pattern))
    }

    /**
     * 解析新应用备份元数据；内容在凭据校验后解密。
     */
    fun parseBackup(json: String): Result<BackupFile> = runCatching {
        val header = command("header") { addProperty("document", json) }
        BackupFile(
            meta = gson.fromJson(header["meta"], BackupMeta::class.java),
            encryptedData = header["encryptedData"].asString,
        )
    }

    fun decryptBackup(backup: BackupFile, password: String? = null, pattern: String? = null): BackupFile {
        val content = command("decode") {
            add("meta", gson.toJsonTree(backup.meta))
            addProperty("payload", cipher.open(backup, password, pattern))
        }
        // Retain one typed catalogue, not its plaintext JSON and ciphertext too.
        return BackupFile(
            meta = gson.fromJson(content["meta"], BackupMeta::class.java),
            setting = content["localSetting"]?.let { gson.fromJson(it, LocalSetting::class.java) },
            catalogue = content["comicCache"]?.let { gson.fromJson(it, ComicCacheBackup::class.java) },
            warning = content["warning"]?.asString,
        )
    }

    fun planRestore(
        backup: BackupFile,
        options: BackupContentOptions,
        selection: RestoreSelection,
    ): RestorePlan {
        val groups = backup.catalogue?.groups.orEmpty()
        val plan = command("restore") {
            add("options", gson.toJsonTree(options))
            addProperty("has_settings", backup.setting != null)
            addProperty("count", groups.size)
            addProperty("default_checked", selection.defaultChecked)
            add("changed", JsonArray(selection.changed.size).apply { selection.changed.forEach { add(it) } })
        }
        return RestorePlan(
            setting = if (plan["settings"].asBoolean) backup.setting else null,
            groups = if (plan["all"].asBoolean) groups else plan.getAsJsonArray("indices").map { groups[it.asInt] },
        )
    }

    fun extractLocalSetting(backup: BackupFile): LocalSetting? = backup.setting

    /**
     * 从已解密的新应用备份中提取缓存目录信息。
     */
    fun extractComicCache(backup: BackupFile): ComicCacheBackup = backup.catalogue ?: ComicCacheBackup()

    fun needsPassword(backup: BackupFile): Boolean {
        return backup.meta.protectionType == BACKUP_PROTECTION_PASSWORD ||
            backup.meta.protectionType == BACKUP_PROTECTION_BOTH
    }

    fun needsPattern(backup: BackupFile): Boolean {
        return backup.meta.protectionType == BACKUP_PROTECTION_PATTERN ||
            backup.meta.protectionType == BACKUP_PROTECTION_BOTH
    }

    fun readFromUri(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                input.reader(Charsets.UTF_8).readText()
            }
        }.getOrElse {
            logError("BackupManager", "读取备份文件失败: ${it.message}")
            null
        }
    }

    fun writeToUri(context: Context, uri: Uri, content: String): Boolean {
        return runCatching {
            context.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { output ->
                output.write(content)
                true
            } ?: false
        }.getOrElse {
            logError("BackupManager", "写入备份文件失败: ${it.message}")
            false
        }
    }

}

/** The existing v1/v2 JCE transport, independent of Android URI handling and the Rust planner. */
internal class BackupCipher {
    private val random = SecureRandom()

    fun protect(meta: BackupMeta, payload: String, password: String?, pattern: String?): BackupFile {
        val secret = protectionSecret(meta.protectionType, password, pattern)
        if (meta.protectionType != BACKUP_PROTECTION_PATTERN) {
            require(requireNotNull(password).length >= 8) { "新备份密码至少需要 8 个字符" }
        }
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(deriveKey(secret, salt), "AES"), GCMParameterSpec(128, iv))
        val encoder = Base64.getEncoder().withoutPadding()
        return BackupFile(
            meta = meta.copy(encryptionSalt = encoder.encodeToString(salt)),
            encryptedData = encoder.encodeToString(iv + cipher.doFinal(payload.toByteArray(Charsets.UTF_8))),
        )
    }

    fun open(backup: BackupFile, password: String?, pattern: String?): String {
        require(backup.meta.version in 1..BACKUP_FORMAT_VERSION) { "不支持的备份版本：${backup.meta.version}" }
        val encrypted = backup.encryptedData ?: error("备份文件缺少加密数据")
        val salt = backup.meta.encryptionSalt?.let { decodeBase64(it) }
            ?: error("备份文件缺少加密参数")
        require(salt.size == 16) { "备份文件加密参数无效" }
        val secret = protectionSecret(backup.meta.protectionType, password, pattern)
        val bytes = decodeBase64(encrypted)
        require(bytes.size >= 28) { "备份文件加密数据无效" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(deriveKey(secret, salt), "AES"), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return try {
            cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString(throwOnInvalidSequence = true)
        } catch (error: AEADBadTagException) {
            throw IllegalArgumentException("密码或图案错误，或备份文件已损坏", error)
        }
    }

    private fun protectionSecret(type: String, password: String?, pattern: String?): String {
        fun credential(value: String?) = requireNotNull(value?.takeIf { it.isNotEmpty() }) {
            "备份保护凭据不能为空"
        }
        return when (type) {
            BACKUP_PROTECTION_PASSWORD -> credential(password)
            BACKUP_PROTECTION_PATTERN -> credential(pattern)
            BACKUP_PROTECTION_BOTH -> credential(password) + "\u0000" + credential(pattern)
            else -> error("备份保护方式无效")
        }
    }

    private fun deriveKey(secret: String, salt: ByteArray) =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(secret.toCharArray(), salt, 120_000, 256))
            .encoded

    private fun decodeBase64(value: String): ByteArray = try {
        Base64.getDecoder().decode(value)
    } catch (error: IllegalArgumentException) {
        throw IllegalArgumentException("备份文件加密数据格式无效", error)
    }
}
