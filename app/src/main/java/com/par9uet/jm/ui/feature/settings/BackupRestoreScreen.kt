package com.par9uet.jm.ui.feature.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.model.APP_LOCK_TYPE_PATTERN
import com.par9uet.jm.data.database.dao.DownloadComicDao
import com.par9uet.jm.domain.store.BACKUP_PROTECTION_BOTH
import com.par9uet.jm.domain.store.BACKUP_PROTECTION_PASSWORD
import com.par9uet.jm.domain.store.BACKUP_PROTECTION_PATTERN
import com.par9uet.jm.domain.store.BackupContentOptions
import com.par9uet.jm.domain.store.BackupFile
import com.par9uet.jm.domain.store.BackupManager
import com.par9uet.jm.domain.store.DownloadManager
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.domain.store.RemoteSettingManager
import com.par9uet.jm.domain.store.RestoreSelection
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.IslandTask
import kotlinx.coroutines.CancellationException
import com.par9uet.jm.core.designsystem.component.SelectDialog
import com.par9uet.jm.core.designsystem.component.SelectOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.getKoin
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class BackupStep {
    None, SelectContent, SelectProtection, SetPassword, SetPattern
}

private enum class RestoreStep {
    None, VerifyCredentials, SelectContent, SelectComicCache
}

private val protectionOptionList = listOf(
    SelectOption("仅密码", BACKUP_PROTECTION_PASSWORD),
    SelectOption("仅图案", BACKUP_PROTECTION_PATTERN),
    SelectOption("密码 + 图案", BACKUP_PROTECTION_BOTH),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupRestoreScreen(
    localSettingManager: LocalSettingManager = getKoin().get(),
    downloadComicDao: DownloadComicDao = getKoin().get(),
    downloadManager: DownloadManager = getKoin().get(),
    remoteSettingManager: RemoteSettingManager = getKoin().get(),
    toastManager: ToastManager = getKoin().get(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localSetting by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    val remoteSetting by remoteSettingManager.remoteSettingState.collectAsStateWithLifecycle()
    val backupManager = remember(downloadComicDao) { BackupManager(downloadComicDao) }
    var operation by remember { mutableStateOf<String?>(null) }
    IslandTask(operation != null, operation.orEmpty())

    var backupStep by remember { mutableStateOf(BackupStep.None) }
    var contentOptions by remember { mutableStateOf(BackupContentOptions()) }
    var pendingProtectionType by remember { mutableStateOf(BACKUP_PROTECTION_PASSWORD) }
    var pendingPassword by remember { mutableStateOf<String?>(null) }
    var pendingPattern by remember { mutableStateOf<String?>(null) }
    var pendingCreateDocument by remember { mutableStateOf(false) }

    var restoreBackup by remember { mutableStateOf<BackupFile?>(null) }
    var restoreStep by remember { mutableStateOf(RestoreStep.None) }
    // 恢复时用户选择的内容选项
    var restoreContentOptions by remember { mutableStateOf(BackupContentOptions()) }

    fun resetBackupState() {
        backupStep = BackupStep.None
        contentOptions = BackupContentOptions()
        pendingProtectionType = BACKUP_PROTECTION_PASSWORD
        pendingPassword = null
        pendingPattern = null
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) {
            resetBackupState()
            return@rememberLauncherForActivityResult
        }
        val pwd = pendingPassword
        val pat = pendingPattern
        val prot = pendingProtectionType
        val opts = contentOptions
        operation = "正在保存备份"
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val json = backupManager.createBackup(
                        localSetting = if (opts.includeLocalSetting) localSetting else null,
                        options = opts,
                        protectionType = prot,
                        password = pwd,
                        pattern = pat
                    )
                    if (!backupManager.writeToUri(context, uri, json)) {
                        error("写入备份文件失败")
                    }
                }
            }.onSuccess {
                toastManager.showAsync("备份成功")
            }.onFailure {
                if (it is CancellationException) throw it
                toastManager.showAsync("备份失败：${it.message ?: "未知错误"}")
            }
            operation = null
            resetBackupState()
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        restoreBackup = null
        restoreStep = RestoreStep.None
        restoreContentOptions = BackupContentOptions()
        if (uri == null) {
            return@rememberLauncherForActivityResult
        }
        operation = "正在读取备份"
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val json = backupManager.readFromUri(context, uri)
                        ?: error("无法读取备份文件")
                    backupManager.parseBackup(json).getOrThrow()
                }
            }.onSuccess { backup ->
                restoreBackup = backup
                restoreStep = RestoreStep.VerifyCredentials
            }.onFailure {
                if (it is CancellationException) throw it
                toastManager.showAsync("恢复失败：${it.message ?: "未知错误"}")
            }
            operation = null
        }
    }

    fun applyRestore(
        backup: BackupFile,
        options: BackupContentOptions,
        selected: RestoreSelection = RestoreSelection(false, emptySet()),
    ) {
        restoreBackup = null
        restoreStep = RestoreStep.None
        if (options.isEmpty) return
        operation = "正在恢复"
        scope.launch {
            val applied = mutableListOf<String>()
            try {
                val plan = withContext(Dispatchers.IO) {
                    backupManager.planRestore(backup, options, selected)
                }
                plan.setting?.let { setting ->
                    withContext(Dispatchers.IO) { localSettingManager.applyLocalSetting(setting) }
                    applied += "已恢复本地设置"
                }
                if (plan.groups.isNotEmpty()) {
                    val added = downloadManager.restore(plan.groups)
                    applied += if (added.ids.isEmpty()) "所选章节已在下载列表"
                        else "已加入下载 ${added.groups} 部，共 ${added.ids.size} 章"
                }
                toastManager.showAsync(applied.joinToString(" · ").ifEmpty { "未选择需要恢复的内容" })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                applied += "恢复失败：" + (e.message ?: "未知错误")
                toastManager.showAsync(applied.joinToString(" · "))
            } finally {
                operation = null
            }
        }
    }

    fun cancelRestore() {
        restoreBackup = null
        restoreStep = RestoreStep.None
    }

    LaunchedEffect(pendingCreateDocument) {
        if (pendingCreateDocument) {
            pendingCreateDocument = false
            createDocumentLauncher.launch(generateBackupFileName())
        }
    }

    CommonScaffold(title = "备份与恢复") {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    ActionCard(
                        icon = Icons.Rounded.CloudUpload,
                        title = "创建备份",
                        enabled = operation == null,
                        onClick = {
                            resetBackupState()
                            backupStep = BackupStep.SelectContent
                        }
                    )
                }
                item {
                    ActionCard(
                        icon = Icons.Rounded.CloudDownload,
                        title = "从文件恢复",
                        enabled = operation == null,
                        onClick = {
                            openDocumentLauncher.launch(arrayOf("application/json"))
                        }
                    )
                }
            }
        }

        // 步骤 1：选择备份内容
        if (backupStep == BackupStep.SelectContent) {
            BackupContentPickerDialog(
                options = contentOptions,
                onChange = { contentOptions = it },
                onConfirm = {
                    if (contentOptions.isEmpty) {
                        toastManager.showAsync("请至少选择一项备份内容")
                    } else {
                        // 如果选中了缓存目录，先异步读取 DAO 数据
                        if (contentOptions.includeComicCache) {
                            operation = "正在整理下载清单"
                            backupStep = BackupStep.None
                            scope.launch {
                                runCatching {
                                    downloadComicDao.hasDownloads()
                                }.onSuccess { available ->
                                    if (!available) {
                                        toastManager.showAsync("暂无可备份的下载记录")
                                        contentOptions = contentOptions.copy(includeComicCache = false)
                                        backupStep = BackupStep.SelectContent
                                    } else {
                                        backupStep = BackupStep.SelectProtection
                                    }
                                }.onFailure {
                                    if (it is CancellationException) throw it
                                    toastManager.showAsync("读取缓存列表失败：${it.message ?: "未知错误"}")
                                    backupStep = BackupStep.SelectContent
                                }
                                operation = null
                            }
                        } else {
                            backupStep = BackupStep.SelectProtection
                        }
                    }
                },
                onDismiss = { resetBackupState() }
            )
        }

        // 步骤 2：选择保护方式
        if (backupStep == BackupStep.SelectProtection) {
            SelectDialog(
                title = "选择保护方式",
                value = null,
                selectOptionList = protectionOptionList,
                onSelect = { type ->
                    pendingProtectionType = type
                    when (type) {
                        BACKUP_PROTECTION_PASSWORD -> {
                            backupStep = BackupStep.SetPassword
                        }
                        BACKUP_PROTECTION_PATTERN -> {
                            backupStep = BackupStep.SetPattern
                        }
                        BACKUP_PROTECTION_BOTH -> {
                            backupStep = BackupStep.SetPassword
                        }
                    }
                },
                onDismissRequest = { resetBackupState() }
            )
        }

        // 步骤 3a：设置密码
        if (backupStep == BackupStep.SetPassword) {
            SetBackupPasswordDialog(
                onConfirm = { pwd ->
                    pendingPassword = pwd
                    backupStep = if (pendingProtectionType == BACKUP_PROTECTION_BOTH) {
                        BackupStep.SetPattern
                    } else {
                        pendingCreateDocument = true
                        BackupStep.None
                    }
                },
                onDismiss = { resetBackupState() }
            )
        }

        // 步骤 3b：设置图案
        if (backupStep == BackupStep.SetPattern) {
            SetAppLockPasswordDialog(
                lockType = APP_LOCK_TYPE_PATTERN,
                onConfirm = { pattern ->
                    pendingPattern = pattern
                    pendingCreateDocument = true
                    backupStep = BackupStep.None
                },
                onDismiss = { resetBackupState() }
            )
        }


        if (restoreStep == RestoreStep.VerifyCredentials) {
            val backup = restoreBackup
            if (backup != null) {
                VerifyBackupDialog(
                    needsPassword = backupManager.needsPassword(backup),
                    needsPattern = backupManager.needsPattern(backup),
                    onVerify = { password, pattern ->
                        val decrypted = withContext(Dispatchers.IO) {
                            backupManager.decryptBackup(backup, password, pattern)
                        }
                        restoreBackup = decrypted
                        restoreStep = RestoreStep.SelectContent
                    },
                    onDismiss = { cancelRestore() }
                )
            }
        }

        // 选择恢复内容
        if (restoreStep == RestoreStep.SelectContent) {
            val backup = restoreBackup
            if (backup != null) {
                RestoreContentPickerDialog(
                    backup = backup,
                    onConfirm = { options ->
                        restoreContentOptions = options
                        // 如果包含缓存目录，先进入漫画选择步骤
                        if (options.includeComicCache && backup.meta.includeComicCache) {
                            restoreStep = RestoreStep.SelectComicCache
                        } else {
                            applyRestore(backup, options)
                        }
                    },
                    onDismiss = { cancelRestore() }
                )
            }
        }

        // 选择要恢复缓存的漫画
        if (restoreStep == RestoreStep.SelectComicCache) {
            val backup = restoreBackup
            if (backup != null) {
                val cache = remember(backup) { backupManager.extractComicCache(backup) }
                ComicCacheRestoreDialog(
                    groups = cache.groups,
                    imgHost = remoteSetting.imgHost,
                    onConfirm = { selected -> applyRestore(backup, restoreContentOptions, selected) },
                    onSkip = {
                        // 用户选择不恢复缓存，只恢复其他内容
                        applyRestore(backup, restoreContentOptions.copy(includeComicCache = false))
                    },
                    onDismiss = { cancelRestore() }
                )
            }
        }
    }
}

private fun generateBackupFileName(): String {
    val sdf = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINESE)
    return "jmnext-backup-${sdf.format(Date())}.json"
}

