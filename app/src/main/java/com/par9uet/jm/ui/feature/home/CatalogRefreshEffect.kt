package com.par9uet.jm.ui.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.par9uet.jm.data.repository.nativecore.NativeCore

/** Recheck metadata when a destination resumes or the data source changes.
 * The native catalogue decides whether an HTTP refresh is needed. */
@Composable
internal fun CatalogRefreshEffect(onActive: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val action by rememberUpdatedState(onActive)
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            NativeCore.sourceRevision.collect { action() }
        }
    }
}
