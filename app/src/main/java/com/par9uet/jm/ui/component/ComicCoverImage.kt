package com.par9uet.jm.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ImageNotSupported
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import com.par9uet.jm.core.designsystem.util.shimmer
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.RemoteSetting
import com.par9uet.jm.domain.store.RemoteSettingManager
import com.par9uet.jm.data.repository.nativecore.MediaPolicy
import com.par9uet.jm.core.common.ToastManager
import org.koin.compose.getKoin
import org.koin.core.Koin

private enum class CoverLoad { Loading, Ready, Failed }

private class CoverHost(val koin: Koin, val manager: RemoteSettingManager, val remote: State<RemoteSetting>) {
    val loader by lazy(LazyThreadSafetyMode.NONE) { koin.get<ImageLoader>() }
}
private val LocalCoverHost = staticCompositionLocalOf<CoverHost?> { null }

/** Share one lifecycle collector across the whole grid; only covers observe changes to its value. */
@Composable
internal fun ProvideCovers(
    manager: RemoteSettingManager = getKoin().get(),
    content: @Composable () -> Unit,
) {
    val remote = manager.remoteSettingState.collectAsStateWithLifecycle()
    val koin = getKoin()
    val host = remember(koin, manager, remote) { CoverHost(koin, manager, remote) }
    CompositionLocalProvider(LocalCoverHost provides host, content = content)
}

@Composable
fun ComicCoverImage(
    comic: Comic,
    modifier: Modifier = Modifier.fillMaxWidth(),
    showIdChip: Boolean = false,
    koin: Koin = getKoin(),
    remoteSettingManager: RemoteSettingManager? = null,
    imageLoader: ImageLoader? = null,
    toastManager: ToastManager? = null,
) {
    val shared = LocalCoverHost.current?.takeIf { it.koin === koin }
    val manager = remoteSettingManager ?: shared?.manager ?: koin.get<RemoteSettingManager>()
    val remoteSetting by if (shared != null && shared.manager === manager) {
        shared.remote
    } else manager.remoteSettingState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val transition = LocalMotionPolicy.current.expressive
    val request = remember(context, comic.id, remoteSetting.imgHost, transition) {
        val host = remoteSetting.imgHost.trimEnd('/')
        ImageRequest.Builder(context)
            .data(MediaPolicy.cover(comic.id, host))
            .apply {
                // Share unsigned covers across mirrors only. AsyncImage still
                // resolves the constraints and Coil checks sampled bitmap sizes.
                if ((host.startsWith("https://") || host.startsWith("http://")) &&
                    host.indexOf('/', host.indexOf("://") + 3) < 0 && '?' !in host && '#' !in host
                ) {
                    val key = MediaPolicy.coverKey(comic.id)
                    memoryCacheKey(key)
                    diskCacheKey(key)
                }
                if (transition) crossfade(160)
            }
            .build()
    }

    Box(modifier = modifier) {
        // 封面加载前后都占同一块 3:4 区域，避免网格抖动。
        // 加载中走微光占位，失败给一个淡图标——不再显示写着尺寸的占位图。
        val load = remember(request) { mutableStateOf(CoverLoad.Loading) }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        ) {
            CoverPlaceholder(load)
            AsyncImage(
                model = request,
                imageLoader = imageLoader ?: shared?.loader ?: koin.get<ImageLoader>(),
                contentDescription = "${comic.name}的封面",
                contentScale = ContentScale.Crop,
                onState = {
                    load.value = when (it) {
                        is AsyncImagePainter.State.Success -> CoverLoad.Ready
                        is AsyncImagePainter.State.Error -> CoverLoad.Failed
                        else -> CoverLoad.Loading
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (showIdChip) {
            val clipboardManager = rememberClipboard()
            // 点击复制漫画编码
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 10.dp, top = 10.dp)
                    .clickable {
                        clipboardManager.copy(comic.id.toString())
                        (toastManager ?: koin.get<ToastManager>()).showAsync("已复制漫画编码：${comic.id}")
                    },
            ) {
                Text(
                    text = "JM${comic.id}",
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

// A load completion only invalidates the placeholder, never the request or the ID chip.
@Composable
private fun BoxScope.CoverPlaceholder(load: State<CoverLoad>) {
    when (load.value) {
        CoverLoad.Ready -> Unit
        CoverLoad.Failed -> Icon(
            imageVector = Icons.Rounded.ImageNotSupported,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
            modifier = Modifier.align(Alignment.Center).size(32.dp),
        )
        CoverLoad.Loading -> Box(Modifier.fillMaxSize().shimmer())
    }
}
