package com.par9uet.jm.ui.component

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.feature.detail.ComicDetailViewModel
import com.par9uet.jm.ui.feature.detail.CoverLaunch
import org.koin.androidx.viewmodel.ext.android.getViewModel

private class CoverAnchor(var coordinates: LayoutCoordinates? = null)

@Composable
fun Comic(
    comic: Comic,
    modifier: Modifier = Modifier,
    editing: Boolean = false,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onToggleSelected: (() -> Unit)? = null,
    onBeforeOpenDetail: () -> Unit = {},
    comicDetailViewModel: ComicDetailViewModel? = null,
) {
    val nav = LocalMainNavController.current
    val activity = LocalActivity.current as? ComponentActivity
    val colors = MaterialTheme.colorScheme
    val anchor = remember(comic.id) { CoverAnchor() }
    val motion = LocalMotionPolicy.current.expressive
    val returning = remember(comic.id) { CoverLaunch.returned(comic.id) && motion }
    val landing = if (returning) {
        val settle = remember(comic.id) { Animatable(0f) }
        LaunchedEffect(comic.id) { settle.animateTo(1f, tween(220)) }
        Modifier.graphicsLayer {
            val remaining = 1 - settle.value
            scaleX = 1f + 0.065f * remaining
            scaleY = scaleX
            rotationY = 6f * remaining
            cameraDistance = 18f * density
        }
    } else Modifier
    Column(
        modifier = modifier.jellyPress().clip(MaterialTheme.shapes.medium)
            .semantics {
                if (editing) stateDescription = if (selected) "已选择" else "未选择"
            }
            .combinedClickable(
                onClick = {
                    if (editing && onToggleSelected != null) {
                        onToggleSelected()
                    } else {
                        // Read geometry once, not on every frame as the grid scrolls.
                        anchor.coordinates?.takeIf { motion && it.isAttached }?.let {
                            CoverLaunch.start(comic.id, it.boundsInWindow())
                        }
                        onBeforeOpenDetail()
                        // Resolve the Activity-scoped detail model only on open, not
                        // for every cover composed or prefetched by a lazy grid.
                        val detail = comicDetailViewModel ?: requireNotNull(activity).getViewModel<ComicDetailViewModel>()
                        detail.reset(comic.id)
                        nav.navigate("comicDetail/${comic.id}") { launchSingleTop = true }
                    }
                },
                onLongClick = onLongClick,
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().onPlaced { anchor.coordinates = it }.then(landing),
        ) {
            ComicCoverImage(
                comic,
                modifier = Modifier.fillMaxWidth().then(
                    if (editing && selected) Modifier.border(3.dp, colors.primary, MaterialTheme.shapes.medium)
                    else Modifier,
                ),
            )
            if (editing) {
                val ring = if (selected) colors.primary else colors.surface
                Box(
                    modifier = Modifier.align(Alignment.TopEnd).padding(7.dp).size(24.dp)
                        .background(ring, CircleShape).border(1.dp, colors.outlineVariant, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(17.dp), tint = colors.onPrimary)
                }
            }
        }
        Text(
            comic.name,
            color = colors.onSurface,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis,
        )
        val authors = remember(comic.authorList) { comic.authorList.joinToString("、") }
        if (authors.isNotBlank()) {
            Text(
                authors, color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
