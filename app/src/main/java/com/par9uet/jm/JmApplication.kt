package com.par9uet.jm

import android.app.Application
import com.par9uet.jm.core.common.AppEnv
import com.par9uet.jm.core.common.AppInitTask
import com.par9uet.jm.core.common.logError
import com.par9uet.jm.core.common.di.commonModule
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.repository.di.repositoryModule
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.data.storage.di.storageModule
import com.par9uet.jm.di.appModule
import com.par9uet.jm.domain.di.domainModule
import com.par9uet.jm.domain.notification.NotificationIcon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.koin.workManagerFactory
import org.koin.core.context.startKoin

/** 自下而上装配：底层基础设施先于依赖它的上层模块。 */
private val moduleList = listOf(
    commonModule,
    storageModule,
    repositoryModule,
    domainModule,
    appModule
)

class JmApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // 下层模块拿不到宿主的 BuildConfig 与 R，这两项由应用壳注入一次
        AppEnv.init(BuildConfig.DEBUG)
        NativeCore.initialize(this)
        NotificationIcon.init(R.drawable.ic_download_notification)

        val koin = startKoin {
            androidContext(this@JmApplication)
            workManagerFactory()
            modules(moduleList)
        }.koin

        // WorkManager can start a process without ever composing App. Keep the
        // registrations synchronous but resolve services and read storage on IO.
        val scope = koin.get<CoroutineScope>()
        scope.launch(Dispatchers.IO) {
            koin.get<LocalSettingManager>().initialize()
        }
        scope.launch(Dispatchers.IO) {
            koin.getAll<AppInitTask>()
                .filterNot { it is LocalSettingManager }
                .sortedBy { it.getAppTaskInfo().sort }
                .forEach { task -> launch { task.initialize() } }
        }
    }

    private suspend fun AppInitTask.initialize() {
        try {
            init()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError(getAppTaskInfo().taskName, e.message ?: "初始化失败")
        }
    }
}
