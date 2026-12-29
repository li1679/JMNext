package com.par9uet.jm.ui.feature.reader

import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy
import com.par9uet.jm.domain.image.ComicPicImageState
import com.par9uet.jm.ui.component.ComicPicImage
import kotlinx.coroutines.launch

@Composable
internal fun ComicPageRead(
    pages: List<ComicPicImageState>,
    model: ComicReadViewModel,
    jump: Int?,
    onJumpFinished: () -> Unit,
    zoom: ReaderZoomState,
    tapOnly: Boolean,
    recover: (Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val motion = LocalMotionPolicy.current.expressive
    val initial = remember(model) { model.currentIndexState.intValue }
    val pager = rememberPagerState(initialPage = initial) { pages.size }
    val dragging by pager.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging) {
        if (dragging) model.hideToolBar()
    }
    LaunchedEffect(jump) {
        if (jump != null) {
            pager.scrollToPage(jump.coerceIn(pages.indices))
            onJumpFinished()
        }
    }
    LaunchedEffect(pager, pages) {
        snapshotFlow { pager.currentPage to pager.isScrollInProgress }
            .collect { (index, moving) ->
                if (index != model.currentIndexState.intValue) {
                    zoom.reset()
                    model.currentIndexState.intValue = index
                }
                model.setViewport(index, index, moving, context)
            }
    }
    Box(
        Modifier.fillMaxSize().clipToBounds().readerGestures(zoom, scroll = false) { point, size ->
            val step = when {
                point.x < size.width / 3f -> -1
                point.x > size.width * 2f / 3f -> 1
                else -> 0
            }
            val target = pager.currentPage + step
            if (step == 0 || zoom.isZoomed || target !in pages.indices) {
                model.triggerToolBar()
            } else {
                model.hideToolBar()
                scope.launch {
                    if (motion) pager.animateScrollToPage(target, animationSpec = tween(175))
                    else pager.scrollToPage(target)
                }
            }
        }
    ) {
        HorizontalPager(
            modifier = Modifier.fillMaxSize().readerZoom(zoom),
            state = pager,
            key = { it },
            userScrollEnabled = !tapOnly && !zoom.isZoomed
        ) { index ->
            ComicPicImage(
                comicPicImageState = pages[index],
                onRetry = recover,
                isOnScreen = { pager.layoutInfo.visiblePagesInfo.any { it.index == index } },
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit
            )
        }
    }
}
