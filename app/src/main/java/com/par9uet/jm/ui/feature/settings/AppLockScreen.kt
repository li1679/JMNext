package com.par9uet.jm.ui.feature.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Size
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.ui.feature.user.accountLight
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.model.APP_LOCK_TYPE_PASSWORD
import com.par9uet.jm.core.model.APP_LOCK_TYPE_PATTERN
import kotlinx.coroutines.launch
import kotlin.math.hypot

// 解锁模式常量
const val APP_LOCK_UNLOCK_MODE_PASSWORD = "password"
const val APP_LOCK_UNLOCK_MODE_PATTERN = "pattern"
const val APP_LOCK_UNLOCK_MODE_BOTH = "both"

/**
 * 应用锁全屏遮罩。当应用锁开启且处于锁定状态时，覆盖整个应用界面。
 *
 * 支持 [unlockMode]：
 * - [APP_LOCK_UNLOCK_MODE_PASSWORD]：仅密码解锁
 * - [APP_LOCK_UNLOCK_MODE_PATTERN]：仅图案解锁
 * - [APP_LOCK_UNLOCK_MODE_BOTH]：先密码后图案，两步都成功才解锁
 */
@Composable
fun AppLockScreen(
    unlockMode: String,
    correctPassword: String,
    correctPattern: String,
    passwordLength: Int,
    onUnlock: () -> Unit
) {
    // both 模式下记录是否已通过密码步骤
    var passwordStepDone by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .accountLight()
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            // 平板模式下限制内容宽度，避免键盘区域过宽导致需要滚动
            val maxContentWidth = if (maxWidth >= 600.dp) 420.dp else maxWidth
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .widthIn(max = maxContentWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Surface(
                    modifier = Modifier.size(64.dp).liquidGlass(32.dp),
                    shape = CircleShape,
                    color = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))

                val effectiveMode = when {
                    // both 模式下，密码步骤未完成则先显示密码，否则显示图案
                    unlockMode == APP_LOCK_UNLOCK_MODE_BOTH && !passwordStepDone -> APP_LOCK_TYPE_PASSWORD
                    unlockMode == APP_LOCK_UNLOCK_MODE_BOTH && passwordStepDone -> APP_LOCK_TYPE_PATTERN
                    unlockMode == APP_LOCK_UNLOCK_MODE_PATTERN -> APP_LOCK_TYPE_PATTERN
                    else -> APP_LOCK_TYPE_PASSWORD
                }

                if (effectiveMode == APP_LOCK_TYPE_PATTERN) {
                    PatternLockInput(
                        title = if (passwordStepDone) "最后一步 · 绘制图案" else "绘制解锁图案",
                        correctPassword = correctPattern,
                        onUnlock = onUnlock
                    )
                } else {
                    PasswordLockInput(
                        title = if (unlockMode == APP_LOCK_UNLOCK_MODE_BOTH) "第一步 · 输入数字密码" else "输入数字密码",
                        correctPassword = correctPassword,
                        passwordLength = passwordLength,
                        onUnlock = {
                            if (unlockMode == APP_LOCK_UNLOCK_MODE_BOTH) {
                                // 进入图案步骤
                                passwordStepDone = true
                            } else {
                                onUnlock()
                            }
                        }
                    )
                }
            }
        }
    }
}

/**
 * 密码锁输入：[passwordLength] 位数字 PIN，带数字键盘与圆点进度，错误时抖动。
 */
@Composable
fun PasswordLockInput(
    title: String,
    correctPassword: String?,
    onUnlock: () -> Unit,
    onInputComplete: ((String) -> Unit)? = null,
    passwordLength: Int = 4,
    modifier: Modifier = Modifier
) {
    val len = passwordLength.coerceIn(4, 8)
    val scope = rememberCoroutineScope()
    val digits = remember { mutableStateListOf<Int>() }
    var isError by remember { mutableStateOf(false) }
    val shakeOffset = remember { Animatable(0f) }

    val animateError = LocalMotionPolicy.current.expressive
    fun triggerShake() {
        if (!animateError) return
        scope.launch {
            shakeOffset.animateTo(0f)
            val values = listOf(-10f, 10f, -8f, 8f, -5f, 5f, 0f)
            for (v in values) {
                shakeOffset.snapTo(v)
                kotlinx.coroutines.delay(40)
            }
        }
    }

    fun pushDigit(d: Int) {
        if (isError) {
            isError = false
            digits.clear()
        }
        if (digits.size >= len) return
        digits.add(d)
        if (digits.size == len) {
            val pwd = digits.joinToString("")
            if (onInputComplete != null) {
                onInputComplete(pwd)
                digits.clear()
            } else if (pwd == correctPassword) {
                onUnlock()
            } else {
                isError = true
                triggerShake()
            }
        }
    }

    fun deleteDigit() {
        if (isError) {
            isError = false
            digits.clear()
            return
        }
        if (digits.isNotEmpty()) digits.removeAt(digits.size - 1)
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        if (title.isNotEmpty()) {
            Text(
                text = if (isError) "输入有误，请重试" else title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(24.dp))
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (len > 6) 12.dp else 18.dp),
            modifier = Modifier.graphicsLayer { translationX = shakeOffset.value.dp.toPx() }
        ) {
            repeat(len) { index ->
                val filled = index < digits.size
                val scale by animateFloatAsState(
                    if (filled) 1.18f else .78f, animationSpec = spring(.62f, 650f), label = "digit"
                )
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(CircleShape)
                        .background(
                            if (isError) MaterialTheme.colorScheme.error
                            else if (filled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outlineVariant
                        )
                )
            }
        }
        Spacer(modifier = Modifier.height(40.dp))
        NumericKeypad(
            onDigit = ::pushDigit,
            onDelete = ::deleteDigit
        )
    }
}

@Composable
private fun NumericKeypad(
    onDigit: (Int) -> Unit,
    onDelete: () -> Unit
) {
    val keyColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val contentColor = MaterialTheme.colorScheme.onSurface

    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            KeyButton(1, keyColor, contentColor, onDigit)
            KeyButton(2, keyColor, contentColor, onDigit)
            KeyButton(3, keyColor, contentColor, onDigit)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            KeyButton(4, keyColor, contentColor, onDigit)
            KeyButton(5, keyColor, contentColor, onDigit)
            KeyButton(6, keyColor, contentColor, onDigit)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            KeyButton(7, keyColor, contentColor, onDigit)
            KeyButton(8, keyColor, contentColor, onDigit)
            KeyButton(9, keyColor, contentColor, onDigit)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Spacer(modifier = Modifier.size(58.dp))
            KeyButton(0, keyColor, contentColor, onDigit)
            DeleteButton(keyColor, contentColor, onDelete)
        }
    }
}

@Composable
private fun KeyButton(
    digit: Int,
    bgColor: Color,
    contentColor: Color,
    onDigit: (Int) -> Unit
) {
    Box(
        modifier = Modifier
            .size(58.dp)
            .jellyPress()
            .clip(CircleShape)
            .background(bgColor)
            .clickable { onDigit(digit) },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = digit.toString(),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Medium,
            color = contentColor
        )
    }
}

@Composable
private fun DeleteButton(
    bgColor: Color,
    contentColor: Color,
    onDelete: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(58.dp)
            .jellyPress()
            .clip(CircleShape)
            .background(bgColor)
            .clickable { onDelete() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.Backspace,
            contentDescription = "删除",
            tint = contentColor,
            modifier = Modifier.size(26.dp)
        )
    }
}

/**
 * 图案锁输入：3x3 九宫格手势锁。
 * 图案为点序号(0-8)按连接顺序拼接的字符串，例如 "01246"。
 */
@Composable
fun PatternLockInput(
    title: String,
    correctPassword: String?,
    onUnlock: () -> Unit,
    onInputComplete: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val selectedDots = remember { mutableStateListOf<Int>() }
    var currentTouch by remember { mutableStateOf<Offset?>(null) }
    var isError by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val hitRadiusPx = with(density) { 28.dp.toPx() }
    // 对话框、横屏可用宽度可能不足 280dp，触摸点和绘制点必须来自同一实际尺寸。
    var gridSize by remember { mutableStateOf(Size.Zero) }
    val centers = remember(gridSize) { computeDotCenters(gridSize) }
    val scope = rememberCoroutineScope()
    val shakeOffset = remember { Animatable(0f) }

    val animateError = LocalMotionPolicy.current.expressive
    fun triggerShake() {
        if (!animateError) return
        scope.launch {
            shakeOffset.animateTo(0f)
            val values = listOf(-10f, 10f, -8f, 8f, -5f, 5f, 0f)
            for (v in values) {
                shakeOffset.snapTo(v)
                kotlinx.coroutines.delay(40)
            }
        }
    }

    fun tryAddDot(position: Offset) {
        if (gridSize == Size.Zero) return
        for (index in 0 until 9) {
            if (index in selectedDots) continue
            val center = centers[index]
            if (hypot(position.x - center.x, position.y - center.y) <= hitRadiusPx) {
                selectedDots.add(index)
                break
            }
        }
    }

    fun complete() {
        val pattern = selectedDots.joinToString("")
        currentTouch = null
        if (pattern.isBlank()) return
        if (onInputComplete != null) {
            onInputComplete(pattern)
            selectedDots.clear()
        } else if (pattern == correctPassword) {
            onUnlock()
        } else {
            isError = true
            triggerShake()
        }
    }
    // 图案的配色取自主题，不要写死：主题换成中性色板后写死的紫色会格外突兀
    val patternAccent = MaterialTheme.colorScheme.primary
    val patternError = MaterialTheme.colorScheme.error
    val patternDotEmpty = MaterialTheme.colorScheme.outline

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        if (title.isNotEmpty()) {
            Text(
                text = if (isError) "输入有误，请重试" else title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(24.dp))
        }
        Box(
            modifier = Modifier
                .widthIn(max = 280.dp).fillMaxWidth().aspectRatio(1f)
                .onSizeChanged { gridSize = Size(it.width.toFloat(), it.height.toFloat()) }
                .graphicsLayer { translationX = shakeOffset.value.dp.toPx() }
                .pointerInput(gridSize, title) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            isError = false
                            selectedDots.clear()
                            currentTouch = offset
                            tryAddDot(offset)
                        },
                        onDrag = { change, _ ->
                            currentTouch = change.position
                            tryAddDot(change.position)
                            change.consume()
                        },
                        onDragEnd = { complete() },
                        onDragCancel = {
                            currentTouch = null
                            selectedDots.clear()
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawPattern(
                    centers = centers,
                    selectedDots = selectedDots,
                    currentTouch = currentTouch,
                    isError = isError,
                    accent = patternAccent,
                    errorColor = patternError,
                    dotEmptyColor = patternDotEmpty
                )
            }
        }
    }
}

private fun computeDotCenters(size: androidx.compose.ui.geometry.Size): List<Offset> {
    val w = size.width
    val h = size.height
    val xs = listOf(w * 0.2f, w * 0.5f, w * 0.8f)
    val ys = listOf(h * 0.2f, h * 0.5f, h * 0.8f)
    val centers = ArrayList<Offset>(9)
    for (row in 0..2) {
        for (col in 0..2) {
            centers.add(Offset(xs[col], ys[row]))
        }
    }
    return centers
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPattern(
    centers: List<Offset>,
    selectedDots: List<Int>,
    currentTouch: Offset?,
    isError: Boolean,
    accent: Color,
    errorColor: Color,
    dotEmptyColor: Color
) {
    if (size == Size.Zero || centers.last() == Offset.Zero) return
    val lineColor = if (isError) errorColor else accent
    val dotFillColor = if (isError) errorColor else accent

    if (selectedDots.isNotEmpty()) {
        for (i in 0 until selectedDots.size - 1) {
            val start = centers[selectedDots[i]]
            val end = centers[selectedDots[i + 1]]
            drawLine(
                color = lineColor,
                start = start,
                end = end,
                cap = StrokeCap.Round,
                strokeWidth = 3.5.dp.toPx()
            )
        }
        // 从最后一个点到当前触摸位置的引导线
        currentTouch?.let { touch ->
            val last = centers[selectedDots.last()]
            drawLine(
                color = lineColor.copy(alpha = 0.5f),
                start = last,
                end = touch,
                cap = StrokeCap.Round,
                strokeWidth = 3.5.dp.toPx()
            )
        }
    }

    for (index in 0..8) {
        val center = centers[index]
        val selected = index in selectedDots
        if (selected) {
            drawCircle(
                color = dotFillColor,
                radius = 8.dp.toPx(),
                center = center
            )
            drawCircle(
                color = dotFillColor.copy(alpha = .3f),
                radius = 15.dp.toPx(),
                center = center,
                style = Stroke(width = 1.5.dp.toPx())
            )
        } else {
            drawCircle(
                color = dotEmptyColor,
                radius = 4.dp.toPx(),
                center = center
            )
        }
    }
}

/**
 * 设置应用锁密码弹窗：要求用户输入两次相同密码/图案后确认。
 * 密码长度通过 [passwordLength] 指定（仅对密码类型生效）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetAppLockPasswordDialog(
    lockType: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    passwordLength: Int = 4
) {
    var firstInput by remember { mutableStateOf<String?>(null) }
    var secondInput by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val title = if (firstInput == null) {
        "请设置${if (lockType == APP_LOCK_TYPE_PATTERN) "图案" else "密码"}"
    } else {
        "请再次输入以确认"
    }

    BasicAlertDialog(onDismissRequest = onDismiss) {
        Box(Modifier.widthIn(max = 400.dp).liquidGlass(26.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                error?.let {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                if (lockType == APP_LOCK_TYPE_PATTERN) {
                    PatternLockInput(
                        title = "",
                        correctPassword = null,
                        onUnlock = {},
                        onInputComplete = { pattern ->
                            if (firstInput == null) {
                                firstInput = pattern
                                error = null
                            } else {
                                secondInput = pattern
                                if (secondInput == firstInput) {
                                    onConfirm(pattern)
                                } else {
                                    error = "两次输入不一致，请重新设置"
                                    firstInput = null
                                    secondInput = null
                                }
                            }
                        }
                    )
                } else {
                    PasswordLockInput(
                        title = "",
                        correctPassword = null,
                        onUnlock = {},
                        passwordLength = passwordLength,
                        onInputComplete = { pwd ->
                            if (firstInput == null) {
                                firstInput = pwd
                                error = null
                            } else {
                                secondInput = pwd
                                if (secondInput == firstInput) {
                                    onConfirm(pwd)
                                } else {
                                    error = "两次输入不一致，请重新设置"
                                    firstInput = null
                                    secondInput = null
                                }
                            }
                        }
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                TextButton(onClick = onDismiss) {
                    Text("取消")
                }
            }
        }
    }
}
