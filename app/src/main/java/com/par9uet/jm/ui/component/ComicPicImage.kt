package com.par9uet.jm.ui.component

import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.domain.image.ComicPicImageState
import com.par9uet.jm.domain.image.ImageResultState

@Composable
fun ComicPicImage(
    modifier: Modifier = Modifier,
    comicPicImageState: ComicPicImageState,
    onRetry: (Int) -> Unit,
    contentScale: ContentScale = ContentScale.FillBounds,
    isOnScreen: () -> Boolean = { true },
) {
    val page = "第 " + (comicPicImageState.index + 1) + " 页"
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        when (val result = comicPicImageState.imageResultState) {
            ImageResultState.Loading -> CircularProgressIndicator(
                modifier = Modifier.size(26.dp),
                strokeWidth = 2.dp
            )
            is ImageResultState.Failure -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("$page · " + result.reason, style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(
                        modifier = Modifier.jellyPress(),
                        onClick = { onRetry(comicPicImageState.index) }
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(result.recovery.label)
                    }
                }
            }
            is ImageResultState.Success -> Image(
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                bitmap = result.decodeImageBitmap,
                contentDescription = page,
            )
            is ImageResultState.Animation -> {
                // Lazy layouts can compose the next page before it is visible.
                // Only animated pages subscribe, and only to visibility changes.
                val visible by remember(isOnScreen) { derivedStateOf(isOnScreen) }
                AnimatedPage(result.drawable, page, contentScale, visible)
            }
        }
    }
}

@Composable
private fun AnimatedPage(drawable: Drawable, description: String, contentScale: ContentScale, visible: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val allowMotion = visible && LocalMotionPolicy.current.expressive
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ImageView(it) },
        update = {
            it.contentDescription = description
            it.scaleType = if (contentScale == ContentScale.Fit) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.FIT_XY
            it.setImageDrawable(drawable)
        }
    )
    DisposableEffect(lifecycle, drawable, allowMotion) {
        val animation = drawable as? Animatable
        if (!allowMotion || animation == null) return@DisposableEffect onDispose {}
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) animation.start()
            if (event == Lifecycle.Event.ON_STOP) animation.stop()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            animation.stop()
        }
    }
}
