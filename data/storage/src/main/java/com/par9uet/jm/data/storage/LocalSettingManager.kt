package com.par9uet.jm.data.storage

import com.par9uet.jm.core.model.BlockedTagTemplate
import com.par9uet.jm.core.model.LauncherDisguise
import com.par9uet.jm.core.model.LocalSetting
import com.par9uet.jm.data.storage.LocalSettingStorage
import com.par9uet.jm.core.common.AppInitTask
import com.par9uet.jm.core.common.AppTaskInfo
import com.par9uet.jm.core.common.LauncherDisguiseApplier
import com.par9uet.jm.core.common.flattenBlockedTagTemplates
import com.par9uet.jm.core.common.log
import com.par9uet.jm.core.common.normalizeBlockedTag
import com.par9uet.jm.core.common.normalizeBlockedTagList
import com.par9uet.jm.core.common.normalizeBlockedTagTemplates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class LocalSettingManager(
    private val localSettingStorage: LocalSettingStorage,
    private val launcherDisguiseApplier: LauncherDisguiseApplier,
) : AppInitTask {
    private val _localSettingState = MutableStateFlow(LocalSetting())
    val localSettingState = _localSettingState.asStateFlow()

    fun updateOnboardingCompleted(completed: Boolean) =
        updateSetting { it.copy(onboardingCompleted = completed) }

    fun updateClipboardAutoDetectEnabled(enabled: Boolean) =
        updateSetting { it.copy(clipboardAutoDetectEnabled = enabled) }

    fun updateAutoSignInEnabled(enabled: Boolean) =
        updateSetting { it.copy(autoSignInEnabled = enabled) }

    fun updateTheme(theme: String) = updateSetting { it.copy(theme = theme) }

    fun setPalette(
        preset: String,
        primary: String? = null,
        secondary: String? = null,
        tertiary: String? = null,
        error: String? = null,
    ) = updateSetting {
        it.copy(
            colorPalettePreset = preset,
            customColorPrimary = primary,
            customColorSecondary = secondary,
            customColorTertiary = tertiary,
            customColorError = error,
        )
    }

    fun setGridColumns(home: Int, collect: Int, download: Int, history: Int, search: Int) =
        updateSetting {
            it.copy(
                homeGridColumns = home.coerceIn(0, 6),
                collectGridColumns = collect.coerceIn(0, 6),
                downloadGridColumns = download.coerceIn(0, 6),
                historyGridColumns = history.coerceIn(0, 6),
                searchGridColumns = search.coerceIn(0, 6),
            )
        }

    fun updatePrefetchCount(prefetchCount: String) =
        updateSetting { it.copy(prefetchCount = prefetchCount.toInt()) }

    fun updateReadMode(readMode: String) = updateSetting { it.copy(readMode = readMode) }

    fun closeShowComicScrollReadTip() =
        updateSetting { it.copy(showComicScrollReadTip = false) }

    fun closeShowComicPageReadTip() =
        updateSetting { it.copy(showComicPageReadTip = false) }

    fun updateReadTapMode(readTapMode: String) =
        updateSetting { it.copy(readTapMode = readTapMode) }

    fun updateLauncherDisguise(launcherDisguise: String) {
        val disguise = LauncherDisguise.fromId(launcherDisguise)
        updateSetting { it.copy(launcherDisguise = disguise.id) }
        launcherDisguiseApplier.apply(disguise)
    }

    fun updateNotificationSettings(show: Boolean, showName: Boolean) =
        updateSetting {
            it.copy(
                showComicCacheNotification = show,
                showComicCacheNotificationName = show && showName
            )
        }

    fun updateShowComicCacheNotification(show: Boolean) =
        updateSetting { it.copy(showComicCacheNotification = show) }

    fun updateShowComicCacheNotificationName(show: Boolean) =
        updateSetting { it.copy(showComicCacheNotificationName = show) }

    fun addBlockedTag(tag: String) {
        val normalizedTag = normalizeBlockedTag(tag)
        if (normalizedTag.isBlank()) return
        updateSetting {
            it.copy(
                blockedTagList = normalizeBlockedTagList(it.blockedTagList + normalizedTag)
            )
        }
    }

    fun replaceBlockedTags(tags: List<String>) =
        updateSetting { it.copy(blockedTagList = normalizeBlockedTagList(tags)) }

    fun removeBlockedTag(tag: String) {
        val normalizedTag = normalizeBlockedTag(tag)
        updateSetting {
            it.copy(
                blockedTagList = it.blockedTagList.filterNot { item ->
                    item.equals(normalizedTag, ignoreCase = true)
                }
            )
        }
    }

    fun saveBlockedTagTemplate(index: Int?, name: String, tags: List<String>) {
        val normalizedTags = normalizeBlockedTagList(tags)
        if (normalizedTags.isEmpty()) return
        val template = BlockedTagTemplate(
            name = name.trim().ifBlank { "排除模板" },
            tagList = normalizedTags
        )
        updateSetting { setting ->
            val mutable = setting.blockedTagTemplateList.toMutableList()
            if (index != null && index in mutable.indices) {
                mutable[index] = template
            } else {
                mutable += template
            }
            setting.withBlockedTagTemplates(mutable)
        }
    }

    fun removeBlockedTagTemplate(index: Int) =
        updateSetting { setting ->
            if (index !in setting.blockedTagTemplateList.indices) {
                setting
            } else {
                setting.withBlockedTagTemplates(
                    setting.blockedTagTemplateList.filterIndexed { i, _ -> i != index }
                )
            }
        }

    fun replaceBlockedTagTemplates(templates: List<BlockedTagTemplate>) =
        updateSetting { it.withBlockedTagTemplates(templates) }

    fun updateAppLockEnabled(enabled: Boolean) =
        updateSetting { it.copy(appLockEnabled = enabled) }

    fun updateAppLockPassword(pwd: String) =
        updateSetting { it.copy(appLockPassword = pwd) }

    fun updateAppLockPasswordLength(len: Int) =
        updateSetting { it.copy(appLockPasswordLength = len.coerceIn(4, 8)) }

    fun updateAppLockPattern(pattern: String) =
        updateSetting { it.copy(appLockPattern = pattern) }

    fun updateAppLockUnlockMode(mode: String) =
        updateSetting { it.copy(appLockUnlockMode = mode) }

    fun updateColorPalettePreset(preset: String) =
        updateSetting { it.copy(colorPalettePreset = preset) }

    fun updateCustomColor(primary: String?, secondary: String?, tertiary: String?, error: String?) =
        updateSetting {
            it.copy(
                customColorPrimary = primary,
                customColorSecondary = secondary,
                customColorTertiary = tertiary,
                customColorError = error,
            )
        }

    fun dismissNsfwWarning() =
        updateSetting { it.copy(nsfwWarningDismissed = true) }

    fun updateHomeGridColumns(columns: Int) =
        updateSetting { it.copy(homeGridColumns = columns.coerceIn(0, 6)) }

    fun updateCollectGridColumns(columns: Int) =
        updateSetting { it.copy(collectGridColumns = columns.coerceIn(0, 6)) }

    fun updateDownloadGridColumns(columns: Int) =
        updateSetting { it.copy(downloadGridColumns = columns.coerceIn(0, 6)) }

    fun updateHistoryGridColumns(columns: Int) =
        updateSetting { it.copy(historyGridColumns = columns.coerceIn(0, 6)) }

    fun updateSearchGridColumns(columns: Int) =
        updateSetting { it.copy(searchGridColumns = columns.coerceIn(0, 6)) }

    fun updateReadDecodeConcurrency(concurrency: Int) =
        updateSetting { it.copy(readDecodeConcurrency = concurrency.coerceIn(1, 4)) }

    /**
     * 应用从备份恢复的 [LocalSetting]。
     *
     * 备份中已剥离 appLockPassword 与 appLockPattern 明文，因此恢复时保留当前设备的应用锁
     * 相关字段（enabled/password/length/pattern/unlockMode），避免恢复后应用锁状态异常。
     * 若恢复导致 launcherDisguise 变化，会重新应用伪装图标。
     */
    fun applyLocalSetting(setting: LocalSetting) {
        val previousLauncherDisguise = _localSettingState.value.launcherDisguise
        updateSetting { current ->
            setting.copy(
                appLockEnabled = current.appLockEnabled,
                appLockPassword = current.appLockPassword,
                appLockPasswordLength = current.appLockPasswordLength,
                appLockPattern = current.appLockPattern,
                appLockUnlockMode = current.appLockUnlockMode,
            )
        }
        val newLauncherDisguise = _localSettingState.value.launcherDisguise
        if (newLauncherDisguise != previousLauncherDisguise) {
            launcherDisguiseApplier.apply(LauncherDisguise.fromId(newLauncherDisguise))
        }
    }

    @Synchronized
    private fun updateSetting(update: (LocalSetting) -> LocalSetting) {
        val current = _localSettingState.value
        val next = update(current)
        if (next == current) return
        localSettingStorage.set(next)
        _localSettingState.value = next
    }

    private fun LocalSetting.withBlockedTagTemplates(templates: List<BlockedTagTemplate>): LocalSetting {
        val normalizedTemplates = normalizeBlockedTagTemplates(templates)
        return copy(
            blockedTagTemplateList = normalizedTemplates,
            blockedTagList = flattenBlockedTagTemplates(normalizedTemplates)
        )
    }

    private var appTaskInfo = AppTaskInfo(
        taskName = "load local app settings",
        // 独立完成锁定和引导判断，不依赖任何远程请求。
        sort = 0,
    )

    /** 本地设置是否已从磁盘读出。界面据此判断能否安全地使用 [localSettingState]。 */
    private val _loaded = MutableStateFlow(false)
    val loaded = _loaded.asStateFlow()

    override suspend fun init() {
        log("local app settings init start")
        _localSettingState.update {
            localSettingStorage.get()
        }
        _loaded.value = true
        launcherDisguiseApplier.apply(LauncherDisguise.fromId(_localSettingState.value.launcherDisguise))
        log("local app settings init finished")
    }

    override fun getAppTaskInfo(): AppTaskInfo = appTaskInfo
}
