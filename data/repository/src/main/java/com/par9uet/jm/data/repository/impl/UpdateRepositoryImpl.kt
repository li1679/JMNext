package com.par9uet.jm.data.repository.impl

import android.os.Build
import com.par9uet.jm.core.model.GithubRelease
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.UpdateRepository
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.repository.nativecore.args
import com.par9uet.jm.data.repository.nativecore.sourceResult

class UpdateRepositoryImpl : UpdateRepository {
    override suspend fun getLatestRelease(currentVersion: String): NetWorkResult<GithubRelease> = sourceResult {
        val command = args(
            "kind" to "latest",
            "api" to UpdateRepository.RELEASE_API,
            "releases" to UpdateRepository.RELEASES_URL,
            "abis" to Build.SUPPORTED_ABIS,
            "current" to currentVersion,
        )
        NativeCore.value<GithubRelease>("update", args("command" to command))
    }
}
