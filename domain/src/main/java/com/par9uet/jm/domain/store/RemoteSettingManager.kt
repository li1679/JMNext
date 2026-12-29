package com.par9uet.jm.domain.store

import com.par9uet.jm.core.common.logError
import com.par9uet.jm.core.model.RemoteSetting
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.RemoteSettingRepository
import com.par9uet.jm.data.repository.nativecore.NativeCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class RemoteSettingManager(
    private val repository: RemoteSettingRepository,
    private val user: UserManager,
    private val scope: CoroutineScope,
) {
    companion object {
        const val FALLBACK_IMG_HOST = "https://cdn-msp.jmapiproxy1.cc"
    }

    // A worker with a cached cover never needs a lookup. A worker without a UI
    // reads .value, so waiting for a Flow subscriber would miss that case.
    val remoteSettingState: StateFlow<RemoteSetting> by lazy {
        val state = MutableStateFlow(RemoteSetting(NativeCore.imageHost.value ?: FALLBACK_IMG_HOST))
        scope.launch {
            user.awaitRestored()
            // A logout publishes a guest route, even if the previous account
            // used a different CDN. A newer revision cancels a slow lookup.
            NativeCore.sourceRevision.collectLatest { revision ->
                val host = NativeCore.imageHost.value
                state.value = RemoteSetting(host ?: FALLBACK_IMG_HOST)
                if (host == null) when (val result = repository.getRemoteSetting()) {
                    is NetWorkResult.Error -> logError("图片线路", result.message)
                    is NetWorkResult.Success -> if (revision == NativeCore.sourceRevision.value) {
                        state.value = result.data.toRemoteSetting()
                    }
                }
            }
        }
        state.asStateFlow()
    }
}
