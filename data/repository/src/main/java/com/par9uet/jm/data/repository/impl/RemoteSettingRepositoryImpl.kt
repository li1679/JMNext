package com.par9uet.jm.data.repository.impl

import com.par9uet.jm.data.network.model.RemoteSettingResponse
import com.par9uet.jm.data.repository.RemoteSettingRepository
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.repository.nativecore.sourceResult

class RemoteSettingRepositoryImpl : RemoteSettingRepository {
    override suspend fun getRemoteSetting() = sourceResult {
        NativeCore.value<RemoteSettingResponse>("settings")
    }
}
