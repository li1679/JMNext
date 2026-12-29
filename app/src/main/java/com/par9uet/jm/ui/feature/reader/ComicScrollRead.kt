package com.par9uet.jm.ui.feature.reader

import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import com.par9uet.jm.domain.image.ComicPicImageState
import com.par9uet.jm.ui.component.ComicPicImage
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

@Composable
internal fun ComicScrollRead(
    pages: List<ComicPicImageState>,
    model: ComicReadViewModel,
    jump: Int?,
    onJumpFinished: () -> Unit,
    zoom: ReaderZoomState,
    tapSides: Boolean,
    recover: (Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val initial = remember(model) { model.currentIndexState.intValue }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    val dragging by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging) {
        if (dragging) model.hideToolBar()
    }
    LaunchedEffect(jump) {
        if (jump != null) {
            listState.scrollToItem(jump.coerceIn(pages.indices))
            onJumpFinished()
        }
    }
    // One viewport signal replaces the competing first-index and debounced
    // visible-range requests. Pixel offsets do not dispatch another JNI call.
    LaunchedEffect(listState, pages) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.takeIf { it.isNotEmpty() }?.let {
                Triple(it.first().index, it.last().index, listState.isScrollInProgress)
            }
        }.filterNotNull().collect { (first, last, moving) ->
            val current = if (!listState.canScrollForward && listState.canScrollBackward) last else first
            model.currentIndexState.intValue = current
            model.setViewport(first, last, moving, context)
        }
    }
    Box(
        Modifier.fillMaxSize().clipToBounds().readerGestures(zoom, scroll = true) { point, size ->
            val fraction = if (tapSides) point.x / size.width else point.y / size.height
            val step = when {
                fraction < 1f / 3f -> -1
                fraction > 2f / 3f -> 1
                else -> 0
            }
            val target = model.currentIndexState.intValue + step
            if (step == 0 || zoom.isZoomed || target !in pages.indices) {
                model.triggerToolBar()
            } else {
                model.hideToolBar()
                scope.launch { listState.scrollToItem(target) }
            }
        }
    ) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().readerZoom(zoom)) {
            items(count = pages.size, key = { it }) { index ->
                val page = pages[index]
                ComicPicImage(
                    comicPicImageState = page,
                    onRetry = recover,
                    isOnScreen = { listState.layoutInfo.visibleItemsInfo.any { it.index == index } },
                    modifier = Modifier.fillMaxWidth().aspectRatio(page.aspectRatio)
                )
            }
        }
    }
}
