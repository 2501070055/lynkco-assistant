package com.lynkco.assistant.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynkco.assistant.data.AccountTaskItem
import com.lynkco.assistant.data.CouponCenterItem
import com.lynkco.assistant.data.DashboardData
import com.lynkco.assistant.data.GeetestResult
import com.lynkco.assistant.data.LynkCoSession
import com.lynkco.assistant.data.SignAttemptLog
import com.lynkco.assistant.data.VehicleInfo
import com.lynkco.assistant.data.VehicleStatus
import com.lynkco.assistant.ui.components.ButtonVariant
import com.lynkco.assistant.ui.components.GalleryBottomSheet
import com.lynkco.assistant.ui.components.GalleryButton
import com.lynkco.assistant.ui.components.GalleryHairline
import com.lynkco.assistant.ui.components.GalleryIconButton
import com.lynkco.assistant.ui.components.GalleryInlineAlert
import com.lynkco.assistant.ui.components.GalleryPill
import com.lynkco.assistant.ui.components.GallerySectionHeader
import com.lynkco.assistant.ui.components.GallerySurface
import com.lynkco.assistant.ui.components.GalleryTextField
import com.lynkco.assistant.ui.components.GalleryToastHost
import com.lynkco.assistant.ui.components.PillTone
import com.lynkco.assistant.ui.components.UserAvatar
import com.lynkco.assistant.ui.theme.GalleryColors
import com.lynkco.assistant.ui.theme.GalleryHorizontalPadding
import com.lynkco.assistant.ui.theme.RamsEasing
import com.lynkco.assistant.ui.theme.tnum
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class DashboardTab(val label: String, val icon: ImageVector) {
    TODAY("今日", Icons.Rounded.CheckCircleOutline),
    VEHICLE("车况", Icons.Rounded.DirectionsCar),
    ASSETS("权益", Icons.Rounded.CreditCard),
    RECORDS("记录", Icons.Rounded.History),
}

@Composable
fun DashboardScreen(
    state: MainUiState,
    onRefresh: () -> Unit,
    onSignNow: () -> Unit,
    onSupplementSign: (String) -> Unit,
    onShareTask: () -> Unit,
    onCommentTask: (String, String?) -> Unit,
    onPartnerClockIn: (String?, String) -> Unit,
    onScanCoupons: () -> Unit,
    onPullCoupons: () -> Unit,
    onGeetestSuccess: (GeetestResult) -> Unit,
    onGeetestError: (String) -> Unit,
    onDismissGeetest: () -> Unit,
    onDismissError: () -> Unit,
    onClearStatusBanner: () -> Unit,
    onOpenSettings: (SettingsSubpage?) -> Unit,
) {
    var selectedTab by rememberSaveable { mutableStateOf(DashboardTab.TODAY) }
    var showCommentSheet by remember { mutableStateOf(false) }
    var showPartnerSheet by remember { mutableStateOf(false) }
    var pendingSupplementDate by remember { mutableStateOf<String?>(null) }

    val todayScroll = rememberScrollState()
    val vehicleScroll = rememberScrollState()
    val assetsScroll = rememberScrollState()
    val recordsScroll = rememberScrollState()

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.statusBanner) {
        val msg = state.statusBanner
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            onClearStatusBanner()
        }
    }

    state.activeGeetestConfig?.let { cfg ->
        GeetestWebViewDialog(
            config = cfg,
            onSuccess = onGeetestSuccess,
            onError = onGeetestError,
            onDismiss = onDismissGeetest,
        )
    }

    if (showCommentSheet) {
        AutoCommentBottomSheet(
            customCommentLines = state.session.autoCommentLines,
            onSubmit = { text, artId ->
                showCommentSheet = false
                onCommentTask(text, artId.ifBlank { null })
            },
            onDismiss = { showCommentSheet = false },
        )
    }

    if (showPartnerSheet) {
        PartnerClockInBottomSheet(
            onSubmit = { hbId, text ->
                showPartnerSheet = false
                onPartnerClockIn(hbId.ifBlank { null }, text)
            },
            onDismiss = { showPartnerSheet = false },
        )
    }

    pendingSupplementDate?.let { dateStr ->
        val cards = state.dashboard?.continueInfo?.signCardNumber ?: 0
        val parsed = runCatching { LocalDate.parse(dateStr) }.getOrNull()
        val titleDate = if (parsed != null) "${parsed.monthValue} 月 ${parsed.dayOfMonth} 日" else dateStr
        GalleryBottomSheet(
            title = "补签 $titleDate",
            onDismiss = { pendingSupplementDate = null },
            confirmText = if (cards > 0) "确认补签" else "补签卡不足",
            confirmEnabled = cards > 0 && !state.isSigning,
            cancelText = if (cards > 0) "取消" else "知道了",
            onConfirm = {
                val target = dateStr
                pendingSupplementDate = null
                onSupplementSign(target)
            },
        ) {
            Text(
                text = if (cards > 0) {
                    "补签将消耗 1 张补签卡，当前可用 $cards 张。"
                } else {
                    "补签将消耗 1 张补签卡，当前可用 0 张，暂无法补签。"
                },
                style = MaterialTheme.typography.bodyMedium.tnum(),
                color = GalleryColors.InkSecondary,
            )
        }
    }

    val activeScroll = when (selectedTab) {
        DashboardTab.TODAY -> todayScroll
        DashboardTab.VEHICLE -> vehicleScroll
        DashboardTab.ASSETS -> assetsScroll
        DashboardTab.RECORDS -> recordsScroll
    }
    val topBarElevated = activeScroll.value > 4

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GalleryColors.Background),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Unified minimal topbar
            DashboardTopBar(
                state = state,
                showHairline = topBarElevated,
                onRefresh = onRefresh,
                onOpenSettings = { onOpenSettings(null) },
            )

            // Dismissible inline error alert
            state.errorMessage?.let { err ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = GalleryHorizontalPadding, vertical = 8.dp),
                ) {
                    GalleryInlineAlert(message = err, onDismiss = onDismissError)
                }
            }

            // Tab content area
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                if (state.isLoading && state.dashboard == null && selectedTab != DashboardTab.RECORDS) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = GalleryColors.Accent,
                                modifier = Modifier.size(26.dp),
                            )
                            Text(
                                text = "正在同步账号与车况",
                                style = MaterialTheme.typography.bodySmall,
                                color = GalleryColors.InkSecondary,
                            )
                        }
                    }
                } else {
                    AnimatedContent(
                        targetState = selectedTab,
                        transitionSpec = {
                            fadeIn(tween(220, easing = RamsEasing)) togetherWith
                                fadeOut(tween(150, easing = RamsEasing))
                        },
                        label = "dashboardTab",
                    ) { tab ->
                        when (tab) {
                            DashboardTab.TODAY -> TodayTabContent(
                                state = state,
                                scrollState = todayScroll,
                                onSignNow = onSignNow,
                                onShareTask = onShareTask,
                                onOpenCommentSheet = { showCommentSheet = true },
                                onOpenPartnerSheet = { showPartnerSheet = true },
                                onOpenTimerSettings = { onOpenSettings(SettingsSubpage.TIMER) },
                            )

                            DashboardTab.VEHICLE -> VehicleTabContent(
                                state = state,
                                scrollState = vehicleScroll,
                            )

                            DashboardTab.ASSETS -> AssetsTabContent(
                                state = state,
                                scrollState = assetsScroll,
                                onMissedDateClick = { pendingSupplementDate = it },
                                onScanCoupons = onScanCoupons,
                                onPullCoupons = onPullCoupons,
                            )

                            DashboardTab.RECORDS -> RecordsTabContent(
                                state = state,
                                scrollState = recordsScroll,
                                onOpenTimerSettings = { onOpenSettings(SettingsSubpage.TIMER) },
                                onOpenCloudSettings = { onOpenSettings(SettingsSubpage.CLOUD) },
                            )
                        }
                    }
                }
            }

            // Floating bottom dock resting on clean white safe floor
            DashboardBottomDock(
                selected = selectedTab,
                onSelect = { selectedTab = it },
            )
        }

        GalleryToastHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 92.dp),
        )
    }
}

@Composable
private fun DashboardTopBar(
    state: MainUiState,
    showHairline: Boolean,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val profile = state.dashboard?.profile
    val displayName = profile?.displayName?.ifBlank { "领克签到助手" } ?: "领克签到助手"
    val meta = if (profile != null) {
        listOfNotNull(
            profile.levelName.takeIf { it.isNotBlank() },
            "能量体 ${profile.growth}",
        ).joinToString(" · ")
    } else {
        "领克签到助手"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(GalleryColors.Background)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(start = GalleryHorizontalPadding, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp),
                modifier = Modifier.weight(1f),
            ) {
                UserAvatar(
                    avatarUrl = profile?.avatarUrl.orEmpty(),
                    displayName = displayName,
                    size = 36.dp,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.5.sp),
                        color = GalleryColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelMedium.tnum(),
                        color = GalleryColors.InkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (state.isLoading) {
                    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = GalleryColors.Accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                } else {
                    GalleryIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "刷新数据",
                        onClick = onRefresh,
                    )
                }
                GalleryIconButton(
                    icon = Icons.Rounded.Tune,
                    contentDescription = "设置与凭据",
                    onClick = onOpenSettings,
                )
            }
        }
        if (showHairline) {
            GalleryHairline()
        }
    }
}

@Composable
private fun DashboardBottomDock(
    selected: DashboardTab,
    onSelect: (DashboardTab) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xF5FFFFFF)),
    ) {
        GalleryHairline()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = GalleryHorizontalPadding, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .clip(CircleShape)
                    .background(GalleryColors.Surface)
                    .border(1.dp, GalleryColors.Border, CircleShape)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                DashboardTab.entries.forEach { tab ->
                    val isSelected = tab == selected
                    val interactionSource = remember { MutableInteractionSource() }
                    val pressed by interactionSource.collectIsPressedAsState()
                    val scale by animateFloatAsState(
                        targetValue = if (pressed) 0.94f else 1f,
                        animationSpec = tween(160, easing = RamsEasing),
                        label = "dockScale",
                    )
                    val bg by animateColorAsState(
                        targetValue = if (isSelected) GalleryColors.Background else Color.Transparent,
                        animationSpec = tween(220, easing = RamsEasing),
                        label = "dockBg",
                    )
                    val contentColor by animateColorAsState(
                        targetValue = if (isSelected) GalleryColors.Accent else GalleryColors.InkSecondary,
                        animationSpec = tween(220, easing = RamsEasing),
                        label = "dockColor",
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .scale(scale)
                            .clip(CircleShape)
                            .background(bg)
                            .then(
                                if (isSelected) Modifier.border(1.dp, GalleryColors.Border, CircleShape)
                                else Modifier,
                            )
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                            ) { onSelect(tab) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = contentColor,
                            modifier = Modifier.size(19.dp),
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = contentColor,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/* ==================== TAB 1: TODAY ==================== */

@Composable
private fun TodayTabContent(
    state: MainUiState,
    scrollState: androidx.compose.foundation.ScrollState,
    onSignNow: () -> Unit,
    onShareTask: () -> Unit,
    onOpenCommentSheet: () -> Unit,
    onOpenPartnerSheet: () -> Unit,
    onOpenTimerSettings: () -> Unit,
) {
    val dash = state.dashboard
    val today = remember { LocalDate.now() }
    val dateLabel = remember(today) {
        "${today.monthValue} 月 ${today.dayOfMonth} 日 · 周${weekdayZh(today.dayOfWeek)}"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = GalleryHorizontalPadding)
            .padding(top = 18.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        if (dash != null) {
            val signed = dash.signToday.isSigned
            val monthSignedCount = remember(dash.monthCalendar, signed) {
                val base = dash.monthCalendar.values.count { it == 1 }
                if (signed && dash.monthCalendar[today.toString()] != 1) base + 1 else base
            }

            // Sculptural Focal Point — open directly on pure white
            Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = dateLabel,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        ).tnum(),
                        color = GalleryColors.InkSecondary,
                    )
                    GalleryPill(
                        text = if (signed) "今日已签到" else "今日未签到",
                        tone = if (signed) PillTone.OK else PillTone.ACCENT,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                text = dash.continueInfo.continueDays.toString(),
                                style = MaterialTheme.typography.displayLarge,
                                color = GalleryColors.Ink,
                            )
                            Text(
                                text = "天",
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                                color = GalleryColors.InkSecondary,
                                modifier = Modifier.padding(start = 5.dp, bottom = 7.dp),
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "连续签到 · 补签卡 ${dash.continueInfo.signCardNumber} 张",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp).tnum(),
                            color = GalleryColors.InkSecondary,
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier.padding(bottom = 3.dp),
                    ) {
                        Text(
                            text = "$monthSignedCount 天",
                            style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp).tnum(),
                            color = GalleryColors.Ink,
                        )
                        Text(
                            text = "本月已签",
                            style = MaterialTheme.typography.bodySmall,
                            color = GalleryColors.InkSecondary,
                        )
                    }
                }

                // 7-day rolling strip framed with crisp top & bottom hairlines
                WeekRollingStrip(
                    today = today,
                    monthCalendar = dash.monthCalendar,
                    signedToday = signed,
                )

                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    GalleryButton(
                        text = if (signed) "重新校验签到状态" else "立即签到",
                        onClick = onSignNow,
                        variant = if (signed) ButtonVariant.SURFACE else ButtonVariant.ACCENT,
                        loading = state.isSigning,
                        enabled = !state.isSigning,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val timerText = if (state.session.autoSignEnabled) {
                        "本地定时 %02d:%02d 已开启 ›".format(state.session.autoSignHour, state.session.autoSignMinute)
                    } else {
                        "本地定时已关闭 ›"
                    }
                    Text(
                        text = timerText,
                        style = MaterialTheme.typography.bodySmall.tnum(),
                        color = GalleryColors.InkSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onOpenTimerSettings,
                            )
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            // Core Interactive Zone: 今日代办
            TodayTasksSection(
                dash = dash,
                session = state.session,
                isSigning = state.isSigning,
                isTaskRunning = state.isTaskRunning,
                onSignNow = onSignNow,
                onShareTask = onShareTask,
                onOpenCommentSheet = onOpenCommentSheet,
                onOpenPartnerSheet = onOpenPartnerSheet,
            )
        } else {
            GallerySurface {
                Column(modifier = Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("暂无签到数据", style = MaterialTheme.typography.titleSmall, color = GalleryColors.Ink)
                    Text("点击右上角刷新按钮重新同步账号信息。", style = MaterialTheme.typography.bodySmall, color = GalleryColors.InkSecondary)
                }
            }
        }
    }
}

@Composable
private fun WeekRollingStrip(
    today: LocalDate,
    monthCalendar: Map<String, Int>,
    signedToday: Boolean,
) {
    val days = remember(today) { (6L downTo 0L).map { today.minusDays(it) } }
    Column(modifier = Modifier.fillMaxWidth()) {
        GalleryHairline()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            days.forEach { d ->
                val isToday = d == today
                val signed = if (isToday) signedToday else (monthCalendar[d.toString()] == 1)
                val missed = !signed && !isToday && d.month == today.month
                val dotColor = when {
                    signed -> GalleryColors.Ok
                    isToday -> GalleryColors.Accent
                    missed -> GalleryColors.Danger
                    else -> Color(0x24111113)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isToday) GalleryColors.Surface else Color.Transparent)
                        .padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = weekdayZh(d.dayOfWeek),
                        style = MaterialTheme.typography.labelSmall,
                        color = GalleryColors.InkSecondary,
                    )
                    Text(
                        text = d.dayOfMonth.toString(),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.sp,
                            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                        ).tnum(),
                        color = if (isToday && !signed) GalleryColors.Accent else GalleryColors.Ink,
                    )
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                }
            }
        }
        GalleryHairline()
    }
}

@Composable
private fun TodayTasksSection(
    dash: DashboardData,
    session: com.lynkco.assistant.data.LynkCoSession,
    isSigning: Boolean,
    isTaskRunning: Boolean,
    onSignNow: () -> Unit,
    onShareTask: () -> Unit,
    onOpenCommentSheet: () -> Unit,
    onOpenPartnerSheet: () -> Unit,
) {
    val dailyTasks = remember(dash.accountTasks) {
        dash.accountTasks.filter { it.catalogueName == "日常任务" }
    }
    val signTask = remember(dailyTasks) { dailyTasks.firstOrNull { it.taskName == "签到" } }
    val shareTask = remember(dailyTasks) { dailyTasks.firstOrNull { it.taskName.contains("分享") } }
    val commentTask = remember(dailyTasks) { dailyTasks.firstOrNull { it.taskName.contains("评论") } }
    val partnerTask = remember(dailyTasks) { dailyTasks.firstOrNull { it.taskName.contains("打卡领地") } }

    val coreIds = remember(signTask, shareTask, commentTask, partnerTask) {
        listOfNotNull(signTask?.taskId, shareTask?.taskId, commentTask?.taskId, partnerTask?.taskId).toSet()
    }
    val extraDailyTasks = remember(dailyTasks, coreIds) {
        dailyTasks.filter { it.taskId !in coreIds }
    }

    val todayStr = remember { LocalDate.now().toString() }
    val signDone = dash.signToday.isSigned || (signTask?.isDone == true)
    val shareDone = shareTask?.isDone == true
    val commentFeaturedDone = commentTask?.isDone == true
    val commentDone = commentFeaturedDone || session.lastAutoCommentDate == todayStr
    val partnerDone = partnerTask?.isDone == true
    val trackedStatuses = if (session.autoCommentEnabled) {
        listOf(signDone, shareDone, commentDone, partnerDone)
    } else {
        listOf(signDone, shareDone, partnerDone)
    }
    val pendingCount = trackedStatuses.count { !it }
    var expandExtras by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        GallerySectionHeader(
            title = "今日代办",
            trailing = if (pendingCount > 0) "$pendingCount 项待完成" else "今日已全部完成",
        )
        GallerySurface {
            TaskActionRow(
                title = "每日签到",
                meta = buildString {
                    append("连续 ${dash.continueInfo.continueDays} 天 · ")
                    append(if (signDone) "今日已完成" else "今日未完成")
                    signTask?.rewardText?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                },
                done = signDone,
                actionLabel = "签到",
                busy = isSigning,
                onAction = onSignNow,
            )
            GalleryHairline()
            TaskActionRow(
                title = "自动分享热爱",
                meta = listOfNotNull(
                    "浏览结算",
                    shareTask?.rewardText?.takeIf { it.isNotBlank() },
                ).joinToString(" · "),
                done = shareDone,
                actionLabel = "执行",
                busy = isTaskRunning,
                onAction = onShareTask,
            )
            GalleryHairline()
            TaskActionRow(
                title = "自动发表评论",
                meta = when {
                    commentFeaturedDone -> "评论已加精 · ${commentTask?.rewardText.orEmpty()}".trimEnd(' ', '·')
                    commentDone -> "今日已发评 · 官奖需被加精"
                    session.autoCommentEnabled -> "随机文章评论 · 自动已开启"
                    else -> "随机文章评论 · 手动触发（可在定时策略开启）"
                },
                done = commentDone,
                actionLabel = "发表",
                busy = isTaskRunning,
                onAction = onOpenCommentSheet,
            )
            GalleryHairline()
            TaskActionRow(
                title = "领地伙伴打卡",
                meta = listOfNotNull(
                    "到店评价打卡",
                    partnerTask?.rewardText?.takeIf { it.isNotBlank() } ?: "+2 能量体",
                ).joinToString(" · "),
                done = partnerDone,
                actionLabel = "打卡",
                busy = isTaskRunning,
                onAction = onOpenPartnerSheet,
            )
        }

        if (extraDailyTasks.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { expandExtras = !expandExtras }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "其余日常任务（${extraDailyTasks.size}）",
                    style = MaterialTheme.typography.bodySmall.tnum(),
                    color = GalleryColors.InkSecondary,
                )
                Icon(
                    imageVector = if (expandExtras) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = GalleryColors.InkSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
            if (expandExtras) {
                Spacer(modifier = Modifier.height(6.dp))
                GallerySurface {
                    extraDailyTasks.forEachIndexed { idx, task ->
                        if (idx > 0) GalleryHairline()
                        ExtraTaskRow(task)
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskActionRow(
    title: String,
    meta: String,
    done: Boolean,
    actionLabel: String,
    busy: Boolean,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = if (done) GalleryColors.InkSecondary else GalleryColors.Ink,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall.tnum(),
                color = GalleryColors.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (done) {
            Text(
                text = "已完成",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                color = GalleryColors.InkSecondary,
            )
        } else {
            val interactionSource = remember { MutableInteractionSource() }
            val pressed by interactionSource.collectIsPressedAsState()
            val scale by animateFloatAsState(
                targetValue = if (pressed && !busy) 0.95f else 1f,
                animationSpec = tween(150, easing = RamsEasing),
                label = "rowActScale",
            )
            Box(
                modifier = Modifier
                    .scale(scale)
                    .clip(CircleShape)
                    .background(if (pressed) GalleryColors.SurfacePressed else GalleryColors.Background)
                    .border(1.dp, GalleryColors.Border, CircleShape)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        enabled = !busy,
                        onClick = onAction,
                    )
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text(
                    text = if (busy) "处理中" else actionLabel,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                    color = if (busy) GalleryColors.InkSecondary else GalleryColors.Ink,
                )
            }
        }
    }
}

@Composable
private fun ExtraTaskRow(task: AccountTaskItem) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = task.taskName,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = if (task.isDone) GalleryColors.InkSecondary else GalleryColors.Ink,
            )
            val detail = listOfNotNull(
                task.taskExplain.takeIf { it.isNotBlank() },
                task.rewardText.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (detail.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = GalleryColors.InkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = if (task.isDone) "已完成" else "待完成",
            style = MaterialTheme.typography.labelMedium,
            color = if (task.isDone) GalleryColors.InkSecondary else GalleryColors.Accent,
        )
    }
}

/* ==================== TAB 2: VEHICLE ==================== */

@Composable
private fun VehicleTabContent(
    state: MainUiState,
    scrollState: androidx.compose.foundation.ScrollState,
) {
    val dash = state.dashboard
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = GalleryHorizontalPadding)
            .padding(top = 18.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        if (dash != null && dash.vehicles.isNotEmpty()) {
            dash.vehicles.forEach { (veh, st) ->
                VehicleGalleryUnit(veh = veh, st = st, session = state.session)
            }
        } else if (!dash?.gricError.isNullOrBlank()) {
            GallerySurface {
                Column(modifier = Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("车况采集提示", style = MaterialTheme.typography.titleMedium, color = GalleryColors.Ink)
                    Text(
                        text = dash?.gricError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = GalleryColors.InkSecondary,
                    )
                }
            }
        } else {
            GallerySurface {
                Column(modifier = Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("暂无绑定车辆", style = MaterialTheme.typography.titleSmall, color = GalleryColors.Ink)
                    Text(
                        text = "登录认证车主账号并刷新后，将在此展示实时车况与遥测数据。",
                        style = MaterialTheme.typography.bodySmall,
                        color = GalleryColors.InkSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun VehicleGalleryUnit(
    veh: VehicleInfo,
    st: VehicleStatus?,
    session: LynkCoSession,
) {
    val title = veh.nickName.ifBlank { veh.modelName.ifBlank { veh.seriesName } }
    val subtitle = listOfNotNull(
        veh.seriesName.takeIf { it.isNotBlank() },
        veh.plateNo.takeIf { it.isNotBlank() },
    ).joinToString(" · ")

    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        // Sculptural pure-white gallery Vehicle Hero Surface
        GallerySurface {
            Column(
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLarge,
                            color = GalleryColors.Ink,
                        )
                        if (subtitle.isNotBlank()) {
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                color = GalleryColors.InkSecondary,
                            )
                        }
                    }
                    if (st != null) {
                        GalleryPill(
                            text = if (st.doorLockAllClosed) "全车已落锁" else "存在未锁车门",
                            tone = if (st.doorLockAllClosed) PillTone.OK else PillTone.ACCENT,
                        )
                    }
                }

                if (st != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Column {
                            Text(
                                text = "剩余续航",
                                style = MaterialTheme.typography.labelMedium,
                                color = GalleryColors.InkSecondary,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    text = st.distanceToEmptyKm.ifBlank { "--" },
                                    style = MaterialTheme.typography.displayMedium,
                                    color = GalleryColors.Ink,
                                )
                                Text(
                                    text = "km",
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                    color = GalleryColors.InkSecondary,
                                    modifier = Modifier.padding(start = 4.dp, bottom = 7.dp),
                                )
                            }
                        }
                        Column(
                            horizontalAlignment = Alignment.End,
                            modifier = Modifier.padding(bottom = 5.dp),
                        ) {
                            Text(
                                text = "平均油耗",
                                style = MaterialTheme.typography.labelMedium,
                                color = GalleryColors.InkSecondary,
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    text = st.aveFuelConsumption.ifBlank { "--" },
                                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 23.sp).tnum(),
                                    color = GalleryColors.Ink,
                                )
                                Text(
                                    text = "L",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = GalleryColors.InkSecondary,
                                    modifier = Modifier.padding(start = 3.dp, bottom = 2.dp),
                                )
                            }
                        }
                    }

                    // Linear fuel bar
                    val fuelInt = st.fuelLevelPct.toDoubleOrNull()?.toInt()?.coerceIn(0, 100)
                    val lowFuel = fuelInt != null && fuelInt <= 20
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("燃油液位", style = MaterialTheme.typography.bodySmall, color = GalleryColors.InkSecondary)
                            Text(
                                text = if (fuelInt != null) "$fuelInt%" else "${st.fuelLevelPct}%",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tnum(),
                                color = GalleryColors.Ink,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(CircleShape)
                                .background(Color(0x17111113)),
                        ) {
                            val ratio = ((fuelInt ?: 0) / 100f).coerceIn(0f, 1f)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(ratio)
                                    .height(5.dp)
                                    .clip(CircleShape)
                                    .background(if (lowFuel) GalleryColors.Accent else GalleryColors.Ink),
                            )
                        }
                        if (lowFuel) {
                            Text(
                                text = "油量偏低，建议顺路补能",
                                style = MaterialTheme.typography.labelMedium,
                                color = GalleryColors.Accent,
                            )
                        }
                    }

                    GalleryHairline()

                    // 2x2 hairline key-value specs (no nested cards)
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            SpecCell(
                                label = "车门",
                                value = if (st.doorLockAllClosed) "全车已锁" else "未完全落锁",
                                modifier = Modifier.weight(1f),
                            )
                            SpecCell(
                                label = "电子手刹",
                                value = if (st.parkBrakeOn) "已拉起" else "已松开",
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            SpecCell(
                                label = "采集时间",
                                value = formatShortTime(st.updateTimeMs),
                                modifier = Modifier.weight(1f),
                            )
                            SpecCell(
                                label = "车架号",
                                value = veh.vin,
                                monospace = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                } else {
                    Text(
                        text = "VIN ${veh.vin} · 暂未获取到实时车况数据",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = GalleryColors.InkSecondary,
                    )
                }
            }
        }

        // Dedicated flat Telemetry card underneath (no nested boxes!)
        if (st != null) {
            Column {
                GallerySectionHeader(
                    title = "车辆遥测",
                    trailing = "未读消息 ${st.totalUnread} · 告警 ${st.alarmsUnread}",
                )
                GallerySurface {
                    Column(
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            TelemetryBigMetric(
                                label = "总里程",
                                value = st.odometerKm.ifBlank { "--" },
                                unit = "km",
                                modifier = Modifier.weight(1f),
                            )
                            TelemetryBigMetric(
                                label = "电瓶电压",
                                value = st.batteryVoltage.ifBlank { "--" },
                                unit = "V",
                                modifier = Modifier.weight(1f),
                            )
                        }

                        GalleryHairline()

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "四轮胎压（kPa）",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = GalleryColors.Ink,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(20.dp),
                            ) {
                                TpmsItem("左前", st.tyreDriver, Modifier.weight(1f))
                                TpmsItem("右前", st.tyrePassenger, Modifier.weight(1f))
                            }
                            GalleryHairline()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(20.dp),
                            ) {
                                TpmsItem("左后", st.tyreDriverRear, Modifier.weight(1f))
                                TpmsItem("右后", st.tyrePassengerRear, Modifier.weight(1f))
                            }
                        }

                        val hasCoord = st.latitude != null && st.longitude != null
                        val hasExpire = session.gricExpireAt > 0L
                        if (hasCoord || hasExpire) {
                            GalleryHairline()
                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                if (hasCoord) {
                                    Text(
                                        text = "车辆定位：%.4f, %.4f".format(st.latitude, st.longitude),
                                        style = MaterialTheme.typography.bodySmall.tnum(),
                                        color = GalleryColors.InkSecondary,
                                    )
                                }
                                if (hasExpire) {
                                    Text(
                                        text = "车联网令牌有效期至 ${formatFullDateTime(session.gricExpireAt)}",
                                        style = MaterialTheme.typography.bodySmall.tnum(),
                                        color = GalleryColors.InkSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpecCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    monospace: Boolean = false,
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = GalleryColors.InkSecondary,
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = value.ifBlank { "--" },
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.Medium,
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.SansSerif,
                fontSize = if (monospace) 12.sp else 14.sp,
            ).tnum(),
            color = GalleryColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TelemetryBigMetric(
    label: String,
    value: String,
    unit: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = GalleryColors.InkSecondary)
        Spacer(modifier = Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp).tnum(),
                color = GalleryColors.Ink,
            )
            Text(
                text = unit,
                style = MaterialTheme.typography.bodySmall,
                color = GalleryColors.InkSecondary,
                modifier = Modifier.padding(start = 3.dp, bottom = 2.dp),
            )
        }
    }
}

@Composable
private fun TpmsItem(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = GalleryColors.InkSecondary)
        Text(
            text = value.ifBlank { "--" },
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold).tnum(),
            color = GalleryColors.Ink,
        )
    }
}

/* ==================== TAB 3: ASSETS ==================== */

@Composable
private fun AssetsTabContent(
    state: MainUiState,
    scrollState: androidx.compose.foundation.ScrollState,
    onMissedDateClick: (String) -> Unit,
    onScanCoupons: () -> Unit,
    onPullCoupons: () -> Unit,
) {
    val dash = state.dashboard
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = GalleryHorizontalPadding)
            .padding(top = 18.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        if (dash != null) {
            // 1. 资产总览
            val p = dash.profile
            Column {
                GallerySectionHeader(
                    title = "资产总览",
                    trailing = if (p.isCarOwner) "认证车主" else p.levelName,
                )
                GallerySurface {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            AssetMetric(p.pointBalance, "Co 积分", Modifier.weight(1f))
                            AssetMetric(p.growth.toString(), "能量体", Modifier.weight(1f))
                            AssetMetric(p.medalCount.toString(), "勋章", Modifier.weight(1f))
                            AssetMetric(p.couponCount, "卡券", Modifier.weight(1f))
                        }
                        GalleryHairline()
                        val foot = buildString {
                            append("累计 Co 积分 ${p.pointIncome}")
                            if (p.expireDate.isNotBlank()) {
                                append(" · 最近过期 Co 积分 ${p.expirePoint}（${p.expireDate}）")
                            }
                        }
                        Text(
                            text = foot,
                            style = MaterialTheme.typography.bodySmall.tnum(),
                            color = GalleryColors.InkSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // 2. 签到日历 (Monday-aligned real calendar)
            MonthCalendarSection(
                calendarMap = dash.monthCalendar,
                signedToday = dash.signToday.isSigned,
                onMissedDateClick = onMissedDateClick,
            )

            // 3. 连续签到任务
            Column {
                GallerySectionHeader(
                    title = "连续签到任务",
                    trailing = "${dash.tasks.size} 项",
                )
                GallerySurface {
                    if (dash.tasks.isEmpty()) {
                        Text(
                            text = "暂无连续签到任务数据",
                            style = MaterialTheme.typography.bodySmall,
                            color = GalleryColors.InkSecondary,
                            modifier = Modifier.padding(18.dp),
                        )
                    } else {
                        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                            dash.tasks.forEachIndexed { idx, task ->
                                if (idx > 0) GalleryHairline()
                                val targetNum = Regex("(\\d+)").find(task.taskName)
                                    ?.groupValues?.getOrNull(1)?.toFloatOrNull() ?: 100f
                                val progNum = task.taskProcess.toFloatOrNull() ?: 0f
                                val ratio = (progNum / targetNum.coerceAtLeast(1f)).coerceIn(0f, 1f)
                                Column(
                                    modifier = Modifier.padding(vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = task.taskName,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = GalleryColors.Ink,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = "${task.taskProcess} / ${targetNum.toInt()}",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tnum(),
                                            color = GalleryColors.Ink,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(CircleShape)
                                            .background(Color(0x14111113)),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(ratio)
                                                .height(4.dp)
                                                .clip(CircleShape)
                                                .background(GalleryColors.Ink),
                                        )
                                    }
                                    if (task.rewardContent.isNotEmpty()) {
                                        Text(
                                            text = "奖励 ${task.rewardContent.joinToString(" + ")}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = GalleryColors.InkSecondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. 领券中心
            CouponCenterSection(
                coupons = state.centerCoupons,
                heldCount = dash.profile.couponCount,
                isRunning = state.isCouponRunning,
                onScanCoupons = onScanCoupons,
                onPullCoupons = onPullCoupons,
            )
        } else {
            GallerySurface {
                Text(
                    text = "暂无权益数据，请点击右上角刷新。",
                    style = MaterialTheme.typography.bodySmall,
                    color = GalleryColors.InkSecondary,
                    modifier = Modifier.padding(22.dp),
                )
            }
        }
    }
}

@Composable
private fun AssetMetric(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value.ifBlank { "0" },
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 23.sp, fontWeight = FontWeight.Bold).tnum(),
            color = GalleryColors.Ink,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
            color = GalleryColors.InkSecondary,
        )
    }
}

@Composable
private fun MonthCalendarSection(
    calendarMap: Map<String, Int>,
    signedToday: Boolean,
    onMissedDateClick: (String) -> Unit,
) {
    val ym = remember { YearMonth.now() }
    val today = remember { LocalDate.now() }
    val daysInMonth = ym.lengthOfMonth()
    // Monday = 0 ... Sunday = 6
    val leadingBlanks = ym.atDay(1).dayOfWeek.value - 1

    val signedCount = remember(calendarMap, signedToday, ym) {
        (1..daysInMonth).count { d ->
            val date = ym.atDay(d)
            if (date == today) signedToday else (calendarMap[date.toString()] == 1)
        }
    }
    val missedCount = remember(calendarMap, ym, today) {
        (1..daysInMonth).count { d ->
            val date = ym.atDay(d)
            date.isBefore(today) && (calendarMap[date.toString()] != 1)
        }
    }

    val cells = remember(ym, leadingBlanks, daysInMonth) {
        val list = mutableListOf<Int?>()
        repeat(leadingBlanks) { list.add(null) }
        for (d in 1..daysInMonth) list.add(d)
        while (list.size % 7 != 0) list.add(null)
        list.chunked(7)
    }

    Column {
        GallerySectionHeader(
            title = "${ym.monthValue} 月签到日历",
            trailing = "已签 $signedCount · 漏签 $missedCount",
        )
        GallerySurface {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("一", "二", "三", "四", "五", "六", "日").forEach { w ->
                        Text(
                            text = w,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                            color = GalleryColors.InkSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                cells.forEach { week ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        week.forEach { day ->
                            if (day == null) {
                                Spacer(modifier = Modifier.weight(1f).aspectRatio(1f))
                            } else {
                                val date = ym.atDay(day)
                                val dateStr = date.toString()
                                val isToday = date == today
                                val signed = if (isToday) signedToday else (calendarMap[dateStr] == 1)
                                val missed = !signed && date.isBefore(today)
                                val future = date.isAfter(today)

                                val cellBg = if (isToday) GalleryColors.Accent else Color.Transparent
                                val numColor = when {
                                    isToday -> Color.White
                                    missed -> GalleryColors.Danger
                                    future -> GalleryColors.InkTertiary
                                    else -> GalleryColors.Ink
                                }
                                val dotColor = when {
                                    isToday -> Color.White
                                    signed -> GalleryColors.Ok
                                    missed -> GalleryColors.Danger
                                    else -> Color.Transparent
                                }

                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(cellBg)
                                        .clickable(enabled = missed) { onMissedDateClick(dateStr) },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Text(
                                        text = day.toString(),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontSize = 13.sp,
                                            fontWeight = if (isToday || signed) FontWeight.Bold else FontWeight.Medium,
                                        ).tnum(),
                                        color = numColor,
                                    )
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(4.dp)
                                            .clip(CircleShape)
                                            .background(dotColor),
                                    )
                                }
                            }
                        }
                    }
                }

                GalleryHairline()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CalendarLegendItem(GalleryColors.Ok, "已签到")
                    CalendarLegendItem(GalleryColors.Danger, "漏签可补")
                    CalendarLegendItem(GalleryColors.Accent, "今日")
                }
            }
        }
    }
}

@Composable
private fun CalendarLegendItem(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(color))
        Text(text = label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp), color = GalleryColors.InkSecondary)
    }
}

@Composable
private fun CouponCenterSection(
    coupons: List<CouponCenterItem>,
    heldCount: String,
    isRunning: Boolean,
    onScanCoupons: () -> Unit,
    onPullCoupons: () -> Unit,
) {
    val freeCount = coupons.count { it.couponGetType == 1 && it.isFreeClaimable }
    val trailing = if (coupons.isNotEmpty()) {
        "在架 ${coupons.size} · 可领 $freeCount"
    } else {
        "已持有 ${heldCount.ifBlank { "0" }} 张"
    }

    Column {
        GallerySectionHeader(title = "领券中心", trailing = trailing)
        GallerySurface {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "自动扫描在架券，仅领取免费优惠券；需消耗 Co 积分兑换的券自动跳过。",
                    style = MaterialTheme.typography.bodySmall,
                    color = GalleryColors.InkSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GalleryButton(
                        text = if (isRunning) "处理中…" else "扫描在架券",
                        onClick = onScanCoupons,
                        variant = ButtonVariant.SURFACE,
                        enabled = !isRunning,
                        compact = true,
                        modifier = Modifier.weight(1f),
                    )
                    GalleryButton(
                        text = if (isRunning) "拉取中…" else "一键拉取免费券",
                        onClick = onPullCoupons,
                        variant = ButtonVariant.INK,
                        enabled = !isRunning,
                        compact = true,
                        modifier = Modifier.weight(1f),
                    )
                }

                if (coupons.isNotEmpty()) {
                    val sorted = remember(coupons) {
                        coupons.sortedWith(
                            compareByDescending<CouponCenterItem> { it.couponGetType == 1 && it.isFreeClaimable }
                                .thenBy { it.alreadyGot }
                                .thenBy { it.isPaidPoints },
                        )
                    }
                    Column {
                        sorted.take(15).forEach { item ->
                            GalleryHairline()
                            val isFree = item.couponGetType == 1 && item.isFreeClaimable
                            val statusText = when {
                                item.isPaidPoints -> "需 ${item.integralNumber} 积分"
                                item.alreadyGot -> "已领取"
                                isFree -> "免费可领"
                                item.buttonText.isNotBlank() -> item.buttonText
                                else -> "暂不可领"
                            }
                            val meta = listOfNotNull(
                                item.typeName.takeIf { it.isNotBlank() },
                                item.interestsDesc.takeIf { it.isNotBlank() },
                                "剩余 ${item.remainCount}".takeIf { item.remainCount > 0 },
                            ).joinToString(" · ")
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = GalleryColors.Ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (meta.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = meta,
                                            style = MaterialTheme.typography.bodySmall.tnum(),
                                            color = GalleryColors.InkSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold).tnum(),
                                    color = if (isFree) GalleryColors.Accent else GalleryColors.InkSecondary,
                                )
                            }
                        }
                        if (coupons.size > 15) {
                            GalleryHairline()
                            Text(
                                text = "其余 ${coupons.size - 15} 张已在扫描结果中统计",
                                style = MaterialTheme.typography.bodySmall.tnum(),
                                color = GalleryColors.InkSecondary,
                                modifier = Modifier.padding(top = 10.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/* ==================== TAB 4: RECORDS ==================== */

@Composable
private fun RecordsTabContent(
    state: MainUiState,
    scrollState: androidx.compose.foundation.ScrollState,
    onOpenTimerSettings: () -> Unit,
    onOpenCloudSettings: () -> Unit,
) {
    val s = state.session
    val cloudConfigured = s.githubRepo.isNotBlank() && s.githubPat.isNotBlank()
    val cloudTime = if (s.githubBackupEnabled) {
        "%02d:%02d + %02d:%02d".format(s.githubPrimaryHour, s.githubPrimaryMinute, s.githubBackupHour, s.githubBackupMinute)
    } else {
        "%02d:%02d".format(s.githubPrimaryHour, s.githubPrimaryMinute)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = GalleryHorizontalPadding)
            .padding(top = 18.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        Column {
            GallerySectionHeader(title = "执行链路", trailing = "双通道")
            GallerySurface {
                ChannelRow(
                    title = "本地定时签到",
                    meta = if (s.autoSignEnabled) {
                        "每天 %02d:%02d · 后台定时执行".format(s.autoSignHour, s.autoSignMinute)
                    } else {
                        "已暂停后台定时"
                    },
                    pillText = if (s.autoSignEnabled) "已开启" else "已关闭",
                    pillTone = if (s.autoSignEnabled) PillTone.OK else PillTone.NEUTRAL,
                    onClick = onOpenTimerSettings,
                )
                GalleryHairline()
                ChannelRow(
                    title = "云端兜底签到",
                    meta = if (cloudConfigured) {
                        "${s.githubRepo} · $cloudTime"
                    } else {
                        "GitHub Actions · 未配置仓库"
                    },
                    pillText = if (cloudConfigured) "已配置" else "去配置",
                    pillTone = if (cloudConfigured) PillTone.OK else PillTone.NEUTRAL,
                    onClick = onOpenCloudSettings,
                )
            }
        }

        Column {
            GallerySectionHeader(title = "签到与风控日志", trailing = "${state.signLogs.size} 条")
            GallerySurface {
                if (state.signLogs.isEmpty()) {
                    Text(
                        text = "暂无记录。执行签到、任务或云端同步后，将在此记录每次请求结果与降级链路。",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
                        color = GalleryColors.InkSecondary,
                        modifier = Modifier.padding(20.dp),
                    )
                } else {
                    Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                        state.signLogs.take(20).forEachIndexed { idx, log ->
                            if (idx > 0) GalleryHairline()
                            LogRow(log)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelRow(
    title: String,
    meta: String,
    pillText: String,
    pillTone: PillTone,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = GalleryColors.Ink,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall.tnum(),
                color = GalleryColors.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        GalleryPill(text = pillText, tone = pillTone)
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = GalleryColors.InkTertiary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun LogRow(log: SignAttemptLog) {
    Column(
        modifier = Modifier.padding(vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (log.success) GalleryColors.Ok else GalleryColors.Danger),
                )
                Text(
                    text = log.action,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = GalleryColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = log.timestamp,
                style = MaterialTheme.typography.labelMedium.tnum(),
                color = GalleryColors.InkSecondary,
            )
        }
        Text(
            text = "${log.endpoint} → ${log.message}",
            style = MaterialTheme.typography.bodySmall,
            color = GalleryColors.InkSecondary,
        )
    }
}

/* ==================== BOTTOM SHEETS ==================== */

@Composable
private fun AutoCommentBottomSheet(
    customCommentLines: String,
    onSubmit: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val pool = remember(customCommentLines) {
        com.lynkco.assistant.network.LynkCoApiClient.resolveCommentPool(customCommentLines)
    }
    var poolIdx by remember(pool) { mutableStateOf((pool.indices).random()) }
    var content by remember(pool) { mutableStateOf(pool[poolIdx]) }
    var articleId by remember { mutableStateOf("") }

    GalleryBottomSheet(
        title = "自动发表评论",
        onDismiss = onDismiss,
        confirmText = if (articleId.isBlank()) "随机选文并发布" else "发布评论",
        confirmEnabled = content.isNotBlank(),
        onConfirm = { onSubmit(content.trim(), articleId.trim()) },
    ) {
        GalleryTextField(
            label = "评论正文",
            value = content,
            onValueChange = { content = it },
            singleLine = false,
            minLines = 3,
            maxLines = 4,
            trailing = {
                Text(
                    text = "换一句",
                    style = MaterialTheme.typography.labelMedium,
                    color = GalleryColors.Accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            poolIdx = (poolIdx + 1) % pool.size
                            content = pool[poolIdx]
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            },
        )
        GalleryTextField(
            label = "文章 ID（留空则拉取文章列表随机选择）",
            value = articleId,
            onValueChange = { articleId = it.filter(Char::isDigit) },
            placeholder = "留空随机选择文章",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
}

@Composable
private fun PartnerClockInBottomSheet(
    onSubmit: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var hbId by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("环境不错，领克车主到店打卡体验很好！") }

    GalleryBottomSheet(
        title = "领地伙伴打卡",
        onDismiss = onDismiss,
        confirmText = "立即打卡",
        confirmEnabled = content.isNotBlank(),
        onConfirm = { onSubmit(hbId.trim(), content.trim()) },
    ) {
        GalleryTextField(
            label = "门店 ID（留空自动筛选可用门店）",
            value = hbId,
            onValueChange = { hbId = it.filter(Char::isDigit) },
            placeholder = "留空自动选择",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        GalleryTextField(
            label = "打卡评价（默认 5 星）",
            value = content,
            onValueChange = { content = it },
            singleLine = false,
            minLines = 3,
            maxLines = 4,
        )
    }
}

/* ==================== HELPERS ==================== */

private fun weekdayZh(dayOfWeek: DayOfWeek): String = when (dayOfWeek) {
    DayOfWeek.MONDAY -> "一"
    DayOfWeek.TUESDAY -> "二"
    DayOfWeek.WEDNESDAY -> "三"
    DayOfWeek.THURSDAY -> "四"
    DayOfWeek.FRIDAY -> "五"
    DayOfWeek.SATURDAY -> "六"
    DayOfWeek.SUNDAY -> "日"
}

private fun formatShortTime(ms: Long): String {
    if (ms <= 0L) return "--"
    return runCatching {
        Instant.ofEpochMilli(ms)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    }.getOrDefault("--")
}

private fun formatFullDateTime(ms: Long): String {
    if (ms <= 0L) return "--"
    return runCatching {
        Instant.ofEpochMilli(ms)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    }.getOrDefault("--")
}
