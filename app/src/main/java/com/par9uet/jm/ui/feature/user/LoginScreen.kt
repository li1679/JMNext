package com.par9uet.jm.ui.feature.user

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.par9uet.jm.R
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.designsystem.theme.AppShapes
import com.par9uet.jm.core.designsystem.theme.AppTypography
import com.par9uet.jm.core.designsystem.theme.MinimalLightColorScheme
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.navigation.LocalMainNavController
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

/** 页边只保留一层淡墨，颜色和明暗随主题变化。 */
@Composable
internal fun Modifier.accountLight(): Modifier {
    val ink = MaterialTheme.colorScheme.onBackground
    val paper = MaterialTheme.colorScheme.surface
    return drawWithCache {
        val wash = Brush.radialGradient(
            listOf(ink.copy(alpha = .055f), ink.copy(alpha = .016f), ink.copy(alpha = 0f)),
            Offset(size.width * 1.05f, size.height * .22f), size.minDimension.coerceAtLeast(1f)
        )
        val light = Brush.radialGradient(
            listOf(paper.copy(alpha = .65f), paper.copy(alpha = 0f)),
            Offset(size.width * .26f, size.height * .46f), size.minDimension.coerceAtLeast(1f)
        )
        onDrawBehind { drawRect(wash); drawRect(light) }
    }
}

@Composable
internal fun AccountFields(
    username: String,
    password: String,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    pending: Boolean,
    error: String?,
    submit: () -> Unit,
) {
    val focus = LocalFocusManager.current
    var reveal by remember { mutableStateOf(false) }
    val colors = TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
    )
    Column(Modifier.fillMaxWidth().liquidGlass(22.dp).padding(vertical = 4.dp)) {
        TextField(
            value = username,
            onValueChange = onUsernameChange,
            enabled = !pending,
            label = { Text("账号") },
            leadingIcon = { Icon(Icons.Rounded.PersonOutline, null) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }),
            colors = colors
        )
        HorizontalDivider(
            modifier = Modifier.padding(start = 52.dp, end = 18.dp),
            thickness = androidx.compose.ui.unit.Dp.Hairline,
            color = MaterialTheme.colorScheme.outlineVariant
        )
        TextField(
            value = password,
            onValueChange = onPasswordChange,
            enabled = !pending,
            label = { Text("密码") },
            leadingIcon = { Icon(Icons.Rounded.Lock, null) },
            trailingIcon = {
                IconButton(onClick = { reveal = !reveal }, enabled = !pending) {
                    Icon(
                        if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        if (reveal) "隐藏密码" else "显示密码"
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = if (reveal && !pending) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                if (!pending && username.isNotBlank() && password.isNotBlank()) submit()
            }),
            colors = colors
        )
    }
    if (!error.isNullOrBlank()) {
        Text(
            text = error,
            modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
internal fun LoginAction(
    enabled: Boolean,
    pending: Boolean,
    success: Boolean,
    submit: () -> Unit,
) {
    val compact = pending || success
    val width by animateFloatAsState(if (compact) .58f else 1f, tween(220), label = "loginWidth")
    Button(
        onClick = submit,
        enabled = enabled && !compact,
        modifier = Modifier.fillMaxWidth(width).heightIn(min = 54.dp).jellyPress().lightSweep(pending, 27.dp),
        shape = CircleShape,
        colors = if (compact) ButtonDefaults.buttonColors(
            disabledContainerColor = MaterialTheme.colorScheme.primary,
            disabledContentColor = MaterialTheme.colorScheme.onPrimary
        ) else ButtonDefaults.buttonColors(
            disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = .12f),
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    ) {
        AnimatedContent(
            targetState = when {
                success -> "登录成功"
                pending -> "登录中"
                else -> "登录"
            },
            label = "loginStatus"
        ) { title ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (title) {
                    "登录成功" -> Icon(Icons.Rounded.Check, null, Modifier.size(20.dp))
                    "登录中" -> CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary
                    )
                }
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
fun LoginScreen(
    userManager: UserManager = getKoin().get(),
    userViewModel: UserViewModel = koinActivityViewModel(),
) {
    val nav = LocalMainNavController.current
    val focus = LocalFocusManager.current
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }
    val isLogin by userManager.isLoginState.collectAsStateWithLifecycle()
    val login by userViewModel.loginState.collectAsStateWithLifecycle()
    // A locally present user can still receive LoginRequired. Returning to the
    // reader requires a new successful submission, not the previous login flag.
    val fromReader = rememberSaveable { nav.previousBackStackEntry?.destination?.route == "comicRead/{id}" }
    val startingRevision = rememberSaveable { NativeCore.sourceRevision.value }
    val revision by NativeCore.sourceRevision.collectAsStateWithLifecycle()
    val accepted = isLogin && (!fromReader || (revision != startingRevision && !login.isLoading && !login.isError))

    fun goBack() {
        if (!nav.popBackStack()) {
            nav.navigate("tab/home") {
                popUpTo(nav.graph.startDestinationId) { inclusive = false }
                launchSingleTop = true
            }
        }
    }

    fun submit() {
        if (login.isLoading || accepted || username.isBlank() || password.isBlank()) return
        submitted = true
        focus.clearFocus()
        userViewModel.login(username, password)
    }

    LaunchedEffect(accepted) {
        if (accepted) {
            password = ""
            if (submitted && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                kotlinx.coroutines.delay(180)
            }
            if (nav.currentDestination?.route == "login") {
                if (fromReader) goBack()
                else nav.navigate("tab/user") { popUpTo("login") { inclusive = true } }
            }
        }
    }
    LoginContent(
        username = username, password = password,
        onUsernameChange = { username = it.filter { char -> char.code in 32..126 }; submitted = false },
        onPasswordChange = { password = it.filter { char -> char.code in 32..126 }; submitted = false },
        pending = login.isLoading, success = accepted,
        error = login.errorMsg.takeIf { login.isError && submitted },
        submit = ::submit, goBack = ::goBack
    )
}

@Composable
internal fun LoginContent(
    username: String, password: String,
    onUsernameChange: (String) -> Unit, onPasswordChange: (String) -> Unit,
    pending: Boolean, success: Boolean, error: String?,
    submit: () -> Unit, goBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).accountLight()
        .safeDrawingPadding().imePadding()) {
        IconButton(
            onClick = goBack,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).jellyPress().liquidGlass()
        ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") }
        Column(
            modifier = Modifier.weight(1f).align(Alignment.CenterHorizontally).widthIn(max = 440.dp)
                .fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Image(
                painterResource(R.drawable.app_logo), null,
                Modifier.size(78.dp).clip(MaterialTheme.shapes.extraLarge)
            )
            Spacer(Modifier.height(18.dp))
            Text("JMNext", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(36.dp))
            AccountFields(
                username, password,
                onUsernameChange, onPasswordChange, pending || success, error, submit
            )
            Spacer(Modifier.height(24.dp))
            LoginAction(username.isNotBlank() && password.isNotBlank(), pending, success, submit)
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
fun LoginPreview() {
    MaterialTheme(colorScheme = MinimalLightColorScheme, typography = AppTypography, shapes = AppShapes) {
        LoginContent("", "", {}, {}, false, false, null, {}, {})
    }
}
