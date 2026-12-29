package com.par9uet.jm.domain.store

import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.data.database.model.DownloadReceipt

class DownloadToastAggregator(
    private val toastManager: ToastManager
) {
    /** Membership survives a process restart. Rust returns only the final receipt. */
    fun report(receipt: DownloadReceipt) {
        val (success, failed) = receipt
        toastManager.showAsync(when {
            failed == 0 && success == 1 -> "下载成功"
            success == 0 && failed == 1 -> "下载失败"
            failed == 0 -> "下载成功 $success 个"
            success == 0 -> "下载失败 $failed 个"
            else -> "下载完成 $success 个，失败 $failed 个"
        })
    }
}
