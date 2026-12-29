package com.par9uet.jm.ui.feature.user

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.model.SignInData
import com.par9uet.jm.core.model.SignMonth
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.UserRepository
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.CommonScaffold
import kotlinx.coroutines.delay
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignInScreen(
    userViewModel: UserViewModel = koinActivityViewModel(),
    userManager: UserManager = getKoin().get(),
) {
    val account by userManager.userState.collectAsStateWithLifecycle()
    val uid = account.data?.id ?: 0
    val model by userViewModel.signDataState.collectAsStateWithLifecycle()
    val result by userViewModel.signInState.collectAsStateWithLifecycle()
    val nav = LocalMainNavController.current
    var today by remember { mutableStateOf(LocalDate.now()) }
    var history by rememberSaveable { mutableStateOf(false) }
    var submitted by remember(uid, today) { mutableStateOf(false) }
    var burst by remember { mutableIntStateOf(0) }
    val data = model.data?.takeIf { it.owner == uid && it.asOf == today.toString() }
    val signed = data?.signedToday == true

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { today = LocalDate.now() }
    LaunchedEffect(uid, today) {
        if (uid <= 0) return@LaunchedEffect
        userViewModel.getSignInData()
        val midnight = today.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        delay((midnight - System.currentTimeMillis()).coerceAtLeast(1L))
        today = LocalDate.now()
    }
    // Only animate a local submission. Rust projects the confirmed day into the calendar.
    LaunchedEffect(result) {
        if (submitted && !result.isLoading) {
            submitted = false
            if (!result.isError && result.data?.startsWith("签到成功") == true) burst++
        }
    }

    CommonScaffold(
        title = "每日签到",
        titleContent = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("每日签到", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (uid > 0) TextButton(onClick = { history = true }, modifier = Modifier.jellyPress()) {
                    Icon(Icons.Rounded.History, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("往期")
                }
            }
        }
    ) {
        if (uid <= 0) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Button(onClick = { nav.navigate("login") }) { Text("登录后签到") }
            }
            return@CommonScaffold
        }
        PullToRefreshBox(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
            isRefreshing = model.isLoading && data != null && !result.isLoading,
            onRefresh = { if (!model.isLoading && !result.isLoading) userViewModel.getSignInData() }
        ) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 550.dp).fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (model.isError) {
                    item { ListMessage(Icons.Rounded.CalendarMonth, model.errorMsg ?: "日历加载失败", userViewModel::getSignInData) }
                }
                if (data == null && model.isLoading) {
                    item { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                }
                if (data != null) {
                    item { CurrentCalendar(today, data, signed, burst) }
                    item {
                        Button(
                            onClick = {
                                if (result.isError) userViewModel.getSignInData()
                                else {
                                    submitted = true
                                    userViewModel.signIn()
                                }
                            },
                            enabled = !signed && !submitted && !model.isLoading && !result.isLoading && !model.isError,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).jellyPress()
                                .particleBurst(burst).lightSweep(result.isLoading, 27.dp),
                            colors = if (signed) ButtonDefaults.buttonColors(
                                disabledContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                disabledContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ) else ButtonDefaults.buttonColors(),
                        ) {
                            AnimatedContent(
                                targetState = when {
                                    result.isLoading -> "正在签到…"
                                    signed -> data.receipt ?: "今日已签到"
                                    result.isError -> "刷新签到状态"
                                    else -> "签到"
                                }, label = "checkIn"
                            ) { label -> Text(label, style = MaterialTheme.typography.titleMedium) }
                        }
                        if (result.isError && !signed) Text(
                            result.errorMsg ?: "签到失败，请刷新记录后重试。",
                            Modifier.padding(start = 8.dp, top = 8.dp),
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    item {
                        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
                            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Reward(3, data.threeDaysCoin, data.threeDaysExp)
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Reward(7, data.sevenDaysCoin, data.sevenDaysExp)
                            }
                        }
                    }
                }
            }
        }
        if (history) SignHistory(uid) { history = false }
    }
}

@Composable
private fun Reward(days: Int, coins: Int, exp: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Rounded.Star, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.tertiary)
        Text("连续 $days 天", style = MaterialTheme.typography.bodyMedium)
        Text(
            "+$coins 币  ·  +$exp 经验", Modifier.weight(1f), textAlign = TextAlign.End,
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun CurrentCalendar(today: LocalDate, data: SignInData, signed: Boolean, burst: Int) {
    val first = today.withDayOfMonth(1).dayOfWeek.value - 1
    val count = today.lengthOfMonth()
    val streak = data.monthlyStreak
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surface) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${today.year} 年 ${today.monthValue} 月", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
                )
                Text("本月连续 $streak 天", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            }
            if (data.eventName.isNotBlank()) {
                Text(data.eventName, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            Row {
                "一二三四五六日".forEach {
                    Text(
                        it.toString(), Modifier.weight(1f), textAlign = TextAlign.Center,
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat((first + count + 6) / 7) { week ->
                    Row {
                        repeat(7) { col ->
                            val day = week * 7 + col + 1 - first
                            val current = day == today.dayOfMonth
                            val checked = if (current) signed else data.dateMap[day]?.isSign == true
                            val extra = data.dateMap[day]?.hasExtraBonus == true
                            Box(Modifier.weight(1f).padding(2.dp), contentAlignment = Alignment.Center) {
                                if (day in 1..count) {
                                    val bg by animateColorAsState(
                                        when {
                                            current && checked -> colors.primary
                                            checked -> colors.primaryContainer
                                            else -> Color.Transparent
                                        }, label = "markedDay"
                                    )
                                    val fg = when {
                                        current && checked -> colors.onPrimary
                                        checked -> colors.onPrimaryContainer
                                        current -> colors.primary
                                        else -> colors.onSurface
                                    }
                                    Box(
                                        modifier = Modifier.widthIn(max = 52.dp).aspectRatio(1f)
                                            .then(if (current) Modifier.particleBurst(burst) else Modifier)
                                            .background(bg, CircleShape)
                                            .then(if (current && !checked) Modifier.border(1.5.dp, colors.primary, CircleShape) else Modifier)
                                            .clearAndSetSemantics {
                                                contentDescription = "${day} 日" + (if (current) "，今天" else "") +
                                                    (if (checked) "，已签到" else "") + (if (extra) "，有额外奖励" else "")
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(day.toString(), style = MaterialTheme.typography.labelLarge, color = fg)
                                        if (checked) Icon(Icons.Rounded.Check, null, Modifier.align(Alignment.TopEnd).size(11.dp), tint = if (current) colors.primary else fg)
                                        if (extra) Icon(Icons.Rounded.Star, null, Modifier.align(Alignment.BottomEnd).size(12.dp), tint = colors.tertiary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SignHistory(uid: Int, onDismiss: () -> Unit) {
    val repository = getKoin().get<UserRepository>()
    var years by remember(uid) { mutableStateOf<List<String>>(emptyList()) }
    var selected by remember(uid) { mutableStateOf<String?>(null) }
    var months by remember(uid) { mutableStateOf<List<SignMonth>>(emptyList()) }
    var failure by remember(uid) { mutableStateOf<String?>(null) }
    var loading by remember(uid) { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(uid, selected, retry) {
        loading = true
        failure = null
        months = emptyList()
        val year = selected
        if (year == null) {
            when (val options = repository.signYears(uid)) {
                is NetWorkResult.Error -> failure = options.message
                is NetWorkResult.Success -> {
                    years = options.data.distinct()
                    selected = years.firstOrNull()
                }
            }
        } else {
            when (val records = repository.signMonths(year)) {
                is NetWorkResult.Error -> failure = records.message
                is NetWorkResult.Success -> months = records.data
            }
        }
        loading = false
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text("往期签到", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            LazyRow(contentPadding = PaddingValues(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(years, key = { it }) { year ->
                    FilterChip(selected == year, onClick = { selected = year }, label = { Text(year) })
                }
            }
            LazyColumn(Modifier.heightIn(max = 420.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                when {
                    loading -> item {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                    failure != null -> item { ListMessage(Icons.Rounded.History, failure.orEmpty()) { retry++ } }
                    months.isEmpty() -> item { ListMessage(Icons.Rounded.History, "没有往期签到记录") }
                    else -> items(months, key = { "${it.year}:${it.month}:${it.id}" }) { record ->
                        ListItem(
                            headlineContent = { Text("${record.year} 年 ${record.month} 月") },
                            leadingContent = {
                                val cover = record.image
                                if (cover.isNullOrBlank()) {
                                    Icon(Icons.Rounded.CalendarMonth, null, tint = MaterialTheme.colorScheme.primary)
                                } else {
                                    AsyncImage(
                                        cover, null, imageLoader = getKoin().get<ImageLoader>(),
                                        contentScale = ContentScale.Crop, modifier = Modifier.size(44.dp)
                                    )
                                }
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                        )
                    }
                }
            }
        }
    }
}
