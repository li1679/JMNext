package com.par9uet.jm.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.par9uet.jm.core.model.Comment
import com.par9uet.jm.domain.store.RemoteSettingManager
import com.par9uet.jm.data.repository.nativecore.MediaPolicy
import androidx.compose.runtime.remember
import org.koin.compose.getKoin

@Composable
fun Comment(
    comment: Comment,
    showSource: Boolean = false,
    remoteSettingManager: RemoteSettingManager = getKoin().get(),
    onClick: (() -> Unit)? = null,
    action: (@Composable () -> Unit)? = null
) {
    val remoteSetting by remoteSettingManager.remoteSettingState.collectAsStateWithLifecycle()
    val avatarModel = remember(comment.avatar, remoteSetting.imgHost) {
        MediaPolicy.avatar(comment.avatar, remoteSetting.imgHost)
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AsyncImage(
                model = avatarModel,
                imageLoader = getKoin().get<coil.ImageLoader>(),
                contentDescription = "${comment.nickname}的头像",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
            )
            Column(
                modifier = Modifier.weight(1f),
            ) {
                if (showSource) {
                    val sourceText = comment.sourceText()
                    if (sourceText.isNotBlank()) {
                        Text(
                            text = sourceText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }
                Text(
                    text = comment.nickname.ifBlank { comment.username },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = comment.time,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = comment.content,
                    style = MaterialTheme.typography.bodyMedium
                )
                action?.let {
                    Spacer(modifier = Modifier.height(6.dp))
                    it.invoke()
                }
            }
        }
    }
}

private fun Comment.sourceText(): String {
    val comicText = when {
        sourceComicName.isNotBlank() -> sourceComicName
        comicId > 0 -> "漫画 #$comicId"
        else -> ""
    }
    val chapterText = sourceChapterId
        .takeIf { it.isNotBlank() && it != "0" }
        ?.let { "章节/位置 #$it" }
        .orEmpty()
    return listOf(comicText, chapterText)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
}
