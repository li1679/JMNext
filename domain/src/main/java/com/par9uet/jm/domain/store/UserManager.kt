package com.par9uet.jm.domain.store

import com.par9uet.jm.core.common.AppInitTask
import com.par9uet.jm.core.common.AppTaskInfo
import com.par9uet.jm.core.common.logError
import com.par9uet.jm.core.model.CommonUIState
import com.par9uet.jm.core.model.User
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.UserRepository
import com.par9uet.jm.data.storage.UserStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class UserManager(
    private val userStorage: UserStorage,
    private val userRepository: UserRepository,
    scope: CoroutineScope,
) : AppInitTask {
    private val accountLock = Mutex()
    private val restored = CompletableDeferred<Unit>()
    private val restoring = MutableStateFlow(true)
    val restoringSession = restoring.asStateFlow()
    suspend fun awaitRestored() = restored.await()
    private val state = MutableStateFlow(CommonUIState<User>())
    val userState = state.asStateFlow()
    val isLoginState = state.map { (it.data?.id ?: 0) > 0 }
        .stateIn(scope, SharingStarted.Eagerly, false)

    private suspend fun authorize(call: suspend () -> NetWorkResult<User>): NetWorkResult<User> {
        val previous = state.value.data
        state.value = CommonUIState(isLoading = true, data = previous)
        return try {
            val response = call()
            when (response) {
                is NetWorkResult.Error -> state.value = CommonUIState(
                    data = previous, isError = true, errorMsg = response.message
                )
                is NetWorkResult.Success -> {
                    state.value = CommonUIState(data = response.data)
                }
            }
            response
        } finally {
            if (state.value.isLoading) state.value = state.value.copy(isLoading = false)
        }
    }

    // Native transitions are serialized in Rust. Extend that boundary through
    // the Android keystore write and UI publication, even if a screen leaves.
    private suspend fun <T> publish(block: suspend () -> T): T = accountLock.withLock {
        withContext(NonCancellable + Dispatchers.IO) { block() }
    }

    suspend fun autoLogin(username: String, password: String): NetWorkResult<User> = publish {
        authorize { userRepository.login(username, password) }
    }

    suspend fun reconnect(): String = publish { userRepository.reconnect() }

    suspend fun clearUser(): Unit = publish {
        state.value = CommonUIState(data = User.create())
        val result = userRepository.logout()
        if (result is NetWorkResult.Error) logError("退出登录", result.message)
    }

    override suspend fun init() {
        try {
            publish<Unit> {
                if ((state.value.data?.id ?: 0) > 0) return@publish
                val stored = userStorage.get()
                if (stored.id > 0 && stored.username.isNotEmpty() && stored.password.isNotEmpty()) {
                    authorize { userRepository.restore(stored) }
                }
            }
        } finally {
            restoring.value = false
            restored.complete(Unit)
        }
    }

    override fun getAppTaskInfo() = AppTaskInfo("恢复会话", 1)
}
