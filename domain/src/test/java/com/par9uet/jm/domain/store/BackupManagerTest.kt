package com.par9uet.jm.domain.store

import com.google.gson.Gson
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Test

class BackupManagerTest {
    private val cipher = BackupCipher()
    private val payload = """{"localSetting":{}}"""

    @Test
    fun encryptedBackupRoundTripsWithPassword() {
        val backup = cipher.protect(
            BackupMeta(protectionType = BACKUP_PROTECTION_PASSWORD), payload, "test-password", null
        )
        val json = Gson().toJson(backup)
        assertFalse(json.contains("localSetting"))
        assertFalse(json.contains("appLockPassword"))
        val header = Gson().fromJson(json, BackupFile::class.java)
        assertFalse(json.contains("passwordHash"))
        assertFalse(json.contains("patternHash"))
        assertEquals(2, header.meta.version)
        assertEquals(payload, cipher.open(header, "test-password", null))
    }

    @Test
    fun patternRestoreDoesNotUsePasswordFromPreviousRestore() {
        val backup = cipher.protect(
            BackupMeta(protectionType = BACKUP_PROTECTION_PATTERN), payload, null, "0,1,2,5"
        )
        assertEquals(payload, cipher.open(backup, "stale-password", "0,1,2,5"))
    }

    @Test
    fun combinedProtectionRequiresBothCredentialsAndRejectsCorruption() {
        val backup = cipher.protect(
            BackupMeta(protectionType = BACKUP_PROTECTION_BOTH), payload, "test-password", "0,1,2,5"
        )
        assertThrows(IllegalArgumentException::class.java) { cipher.open(backup, "test-password", null) }
        assertThrows(IllegalArgumentException::class.java) { cipher.open(backup, "wrong-password", "0,1,2,5") }
        val bytes = Base64.getDecoder().decode(backup.encryptedData)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        val corrupt = backup.copy(encryptedData = Base64.getEncoder().encodeToString(bytes))
        val error = assertThrows(IllegalArgumentException::class.java) {
            cipher.open(corrupt, "test-password", "0,1,2,5")
        }
        assertTrue(error.message!!.contains("损坏"))
        assertEquals(payload, cipher.open(backup, "test-password", "0,1,2,5"))
    }

    @Test
    fun legacyVersionOneWithFourDigitPasswordStillRestores() {
        val salt = ByteArray(16) { it.toByte() }
        val iv = ByteArray(12) { it.toByte() }
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec("1234".toCharArray(), salt, 120_000, 256)).encoded
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val encrypted = Base64.getEncoder().encodeToString(iv + cipher.doFinal("{\"localSetting\":{}}".toByteArray()))
        val json = """{"meta":{"version":1,"protectionType":"password","passwordHash":"legacy-unused-hash","encryptionSalt":"${Base64.getEncoder().encodeToString(salt)}"},"encryptedData":"$encrypted"}"""
        val backup = Gson().fromJson(json, BackupFile::class.java)
        assertEquals(payload, this.cipher.open(backup, "1234", null))
    }

    @Test
    fun unknownVersionAndWeakNewPasswordAreRejected() {
        val meta = BackupMeta(protectionType = BACKUP_PROTECTION_PASSWORD)
        assertThrows(IllegalArgumentException::class.java) {
            cipher.protect(meta, payload, "1234", null)
        }
        val backup = cipher.protect(meta, payload, "test-password", null)
        assertThrows(IllegalArgumentException::class.java) {
            cipher.open(backup.copy(meta = backup.meta.copy(version = 999)), "test-password", null)
        }
    }
}
