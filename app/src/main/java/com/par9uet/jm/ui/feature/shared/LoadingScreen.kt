package com.par9uet.jm.ui.feature.shared

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.par9uet.jm.R
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy

/** Only visible while the local preferences load. Never delay entry to finish this motion. */
@Composable
fun LoadingScreen() {
    val expressive = LocalMotionPolicy.current.expressive
    val scale = remember { Animatable(if (expressive) 0.9f else 1f) }
    LaunchedEffect(Unit) { if (expressive) scale.animateTo(1f, tween(260)) }
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxSize().background(
            Brush.radialGradient(listOf(colors.primary.copy(alpha = 0.1f), Color.Transparent))
        ),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(R.drawable.app_logo), "JMNext",
            Modifier.size(82.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                .clip(RoundedCornerShape(22.dp)),
        )
    }
}
