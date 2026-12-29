package com.par9uet.jm.ui.component

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** Read text or a shared URL, never coerce an arbitrary clipboard URI through a provider. */
internal class TextClipboard(context: Context) {
    private val service = requireNotNull(context.getSystemService(ClipboardManager::class.java))

    fun read(): String {
        val clip = service.primaryClip ?: return ""
        if (clip.itemCount == 0) return ""
        val item = clip.getItemAt(0)
        return (item.text ?: item.uri)?.toString().orEmpty()
    }

    fun copy(value: String) {
        service.setPrimaryClip(ClipData.newPlainText("JMNext", value))
    }
}

@Composable
internal fun rememberClipboard(): TextClipboard {
    val context = LocalContext.current
    return remember(context) { TextClipboard(context) }
}
