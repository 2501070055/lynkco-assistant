package com.lynkco.assistant.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynkco.assistant.BuildConfig
import com.lynkco.assistant.crypto.LynkCoCrypto
import com.lynkco.assistant.data.LynkCoSession
import com.lynkco.assistant.data.NotifyChannelType
import com.lynkco.assistant.network.GitHubSecretsClient
import com.lynkco.assistant.ui.components.BrandMark
import com.lynkco.assistant.ui.components.ButtonVariant
import com.lynkco.assistant.ui.components.GalleryBottomSheet
import com.lynkco.assistant.ui.components.GalleryButton
import com.lynkco.assistant.ui.components.GalleryHairline
import com.lynkco.assistant.ui.components.GalleryIconButton
import com.lynkco.assistant.ui.components.GalleryInlineAlert
import com.lynkco.assistant.ui.components.GallerySurface
import com.lynkco.assistant.ui.components.GallerySwitch
import com.lynkco.assistant.ui.components.GalleryTextField
import com.lynkco.assistant.ui.components.GalleryToastHost
import com.lynkco.assistant.ui.theme.GalleryColors
import com.lynkco.assistant.ui.theme.GalleryHorizontalPadding
import com.lynkco.assistant.ui.theme.RamsEasing
import com.lynkco.assistant.ui.theme.tnum
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class SettingsSubpage(val title: String, val editable: Boolean) {
    CLOUD("云端自动签到", true),
    TIMER("定时策略", true),
    PUSH("结果推送", true),
    ACCOUNT("账号与车辆", false),
    CREDENTIALS("会话凭据", false),
    EXPORT("导出与维护", false),
    ABOUT("关于", true),
}

@Composable
fun SettingsScreen(
    state: MainUiState,
    initialSubpage: SettingsSubpage? = null,
    onBack: () -> Unit,
    onSaveCloudConfig: (
        repo: String,
        pat: String,
        secretName: String,
        workflowFile: String,
        apiBaseUrl: String,
        syncPat: Boolean,
        autoSyncOnLogin: Boolean,
        pollEnabled: Boolean,
    ) -> Unit,
    onSaveTimerStrategy: (
        localEnabled: Boolean,
        localHour: Int,
        localMinute: Int,
        cloudPrimaryHour: Int,
        cloudPrimaryMinute: Int,
        cloudBackupEnabled: Boolean,
        cloudBackupHour: Int,
        cloudBackupMinute: Int,
        autoCommentEnabled: Boolean,
        autoCommentLines: String,
    ) -> Unit,
    onSavePushConfig: (channel: String, target: String, extra: String) -> Unit,
    onSaveUpdateSettings: (autoCheck: Boolean, mirrorPrefix: String) -> Unit,
    onCheckAppUpdate: () -> Unit,
    onOpenUpdateSheet: () -> Unit,
    onOpenReleaseBrowser: () -> Unit,
    onRunWorkerNow: () -> Unit,
    onDeployGitHubTemplate: () -> Unit,
    onSyncToGitHub: () -> Unit,
    onTriggerGitHubAction: () -> Unit,
    onCheckLatestGitHubRun: () -> Unit,
    onLogout: () -> Unit,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var currentSub by remember(initialSubpage) { mutableStateOf(initialSubpage) }
    var showSecrets by remember { mutableStateOf(false) }
    var showLogoutSheet by remember { mutableStateOf(false) }

    val session = state.session

    // Draft states per editable subpage (reset cleanly whenever entering a subpage or backing out without save)
    var repo by remember { mutableStateOf(session.githubRepo) }
    var pat by remember { mutableStateOf(session.githubPat) }
    var secretName by remember { mutableStateOf(session.githubSecretName.ifBlank { "LYNKCO_SESSION" }) }
    var workflowFile by remember { mutableStateOf(session.githubWorkflowFile.ifBlank { "daily_checkin.yml" }) }
    var apiBase by remember { mutableStateOf(session.githubApiBaseUrl.ifBlank { "https://api.github.com" }) }
    var syncPat by remember { mutableStateOf(session.githubSyncPat) }
    var autoSyncOnLogin by remember { mutableStateOf(session.githubAutoSyncOnLogin) }
    var pollEnabled by remember { mutableStateOf(session.githubPollEnabled) }

    var localEnabled by remember { mutableStateOf(session.autoSignEnabled) }
    var localH by remember { mutableStateOf("%02d".format(session.autoSignHour)) }
    var localM by remember { mutableStateOf("%02d".format(session.autoSignMinute)) }
    var cloudH by remember { mutableStateOf("%02d".format(session.githubPrimaryHour)) }
    var cloudM by remember { mutableStateOf("%02d".format(session.githubPrimaryMinute)) }
    var backupEnabled by remember { mutableStateOf(session.githubBackupEnabled) }
    var backupH by remember { mutableStateOf("%02d".format(session.githubBackupHour)) }
    var backupM by remember { mutableStateOf("%02d".format(session.githubBackupMinute)) }
    var autoCommentEnabled by remember { mutableStateOf(session.autoCommentEnabled) }
    var autoCommentLines by remember { mutableStateOf(session.autoCommentLines) }

    var pushChannel by remember { mutableStateOf(NotifyChannelType.fromCode(session.notifyChannel)) }
    var pushTarget by remember { mutableStateOf(session.notifyTarget) }
    var pushExtra by remember { mutableStateOf(session.notifyExtra) }

    var autoCheckUpdate by remember { mutableStateOf(session.autoCheckUpdate) }
    var updateMirrorPrefix by remember { mutableStateOf(session.updateMirrorPrefix) }

    fun hydrateDraftsFromSession() {
        repo = session.githubRepo
        pat = session.githubPat
        secretName = session.githubSecretName.ifBlank { "LYNKCO_SESSION" }
        workflowFile = session.githubWorkflowFile.ifBlank { "daily_checkin.yml" }
        apiBase = session.githubApiBaseUrl.ifBlank { "https://api.github.com" }
        syncPat = session.githubSyncPat
        autoSyncOnLogin = session.githubAutoSyncOnLogin
        pollEnabled = session.githubPollEnabled

        localEnabled = session.autoSignEnabled
        localH = "%02d".format(session.autoSignHour)
        localM = "%02d".format(session.autoSignMinute)
        cloudH = "%02d".format(session.githubPrimaryHour)
        cloudM = "%02d".format(session.githubPrimaryMinute)
        backupEnabled = session.githubBackupEnabled
        backupH = "%02d".format(session.githubBackupHour)
        backupM = "%02d".format(session.githubBackupMinute)
        autoCommentEnabled = session.autoCommentEnabled
        autoCommentLines = session.autoCommentLines

        pushChannel = NotifyChannelType.fromCode(session.notifyChannel)
        pushTarget = session.notifyTarget
        pushExtra = session.notifyExtra

        autoCheckUpdate = session.autoCheckUpdate
        updateMirrorPrefix = session.updateMirrorPrefix
    }

    LaunchedEffect(currentSub, session) {
        hydrateDraftsFromSession()
    }

    fun showToast(msg: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    fun copyValue(label: String, value: String) {
        if (value.isBlank()) {
            showToast("$label 为空，无需复制")
            return
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        showToast("已复制 $label")
    }

    fun saveCurrentCloudPage() {
        onSaveCloudConfig(
            repo,
            pat,
            secretName,
            workflowFile,
            apiBase,
            syncPat,
            autoSyncOnLogin,
            pollEnabled,
        )
    }

    fun handleSaveAndClose() {
        when (currentSub) {
            SettingsSubpage.CLOUD -> {
                saveCurrentCloudPage()
                showToast("云端配置已保存")
                currentSub = null
            }

            SettingsSubpage.TIMER -> {
                onSaveTimerStrategy(
                    localEnabled,
                    localH.toIntOrNull() ?: 8,
                    localM.toIntOrNull() ?: 30,
                    cloudH.toIntOrNull() ?: LynkCoSession.DEFAULT_CLOUD_PRIMARY_HOUR,
                    cloudM.toIntOrNull() ?: LynkCoSession.DEFAULT_CLOUD_PRIMARY_MINUTE,
                    backupEnabled,
                    backupH.toIntOrNull() ?: LynkCoSession.DEFAULT_CLOUD_BACKUP_HOUR,
                    backupM.toIntOrNull() ?: LynkCoSession.DEFAULT_CLOUD_BACKUP_MINUTE,
                    autoCommentEnabled,
                    autoCommentLines,
                )
                showToast("定时策略已保存")
                currentSub = null
            }

            SettingsSubpage.PUSH -> {
                onSavePushConfig(pushChannel.code, pushTarget, pushExtra)
                showToast("结果推送配置已保存")
                currentSub = null
            }

            SettingsSubpage.ABOUT -> {
                onSaveUpdateSettings(autoCheckUpdate, updateMirrorPrefix)
                showToast("更新设置已保存")
                currentSub = null
            }

            else -> Unit
        }
    }

    fun handleBack() {
        if (currentSub != null) {
            hydrateDraftsFromSession()
            currentSub = null
        } else {
            onBack()
        }
    }

    BackHandler(onBack = ::handleBack)

    if (showLogoutSheet) {
        GalleryBottomSheet(
            title = "退出领克账号？",
            onDismiss = { showLogoutSheet = false },
            confirmText = "退出登录",
            confirmDanger = true,
            onConfirm = {
                showLogoutSheet = false
                onLogout()
            },
        ) {
            Text(
                text = "退出后本机将清除登录令牌并停止本地定时签到；GitHub 云端配置会保留。",
                style = MaterialTheme.typography.bodyMedium,
                color = GalleryColors.InkSecondary,
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GalleryColors.Background)
            .imePadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Sticky pure-white settings topbar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(GalleryColors.Background)
                    .statusBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(start = 12.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    GalleryIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = if (currentSub != null) "返回设置目录" else "返回工作台",
                        onClick = ::handleBack,
                    )
                    Text(
                        text = currentSub?.title ?: "设置与凭据",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                        color = GalleryColors.Ink,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (currentSub == SettingsSubpage.CREDENTIALS) {
                        GalleryIconButton(
                            icon = if (showSecrets) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showSecrets) "隐藏明文" else "显示明文",
                            onClick = {
                                showSecrets = !showSecrets
                                showToast(if (showSecrets) "已显示敏感明文" else "已切换为脱敏展示")
                            },
                        )
                    } else if (currentSub?.editable == true) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = ::handleSaveAndClose,
                                )
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "保存",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp),
                                color = GalleryColors.Accent,
                            )
                        }
                    }
                }
                GalleryHairline()
            }

            AnimatedContent(
                targetState = currentSub,
                transitionSpec = {
                    fadeIn(tween(220, easing = RamsEasing)) togetherWith
                        fadeOut(tween(150, easing = RamsEasing))
                },
                modifier = Modifier.weight(1f),
                label = "settingsLevel",
            ) { sub ->
                if (sub == null) {
                    SettingsDirectory(
                        state = state,
                        onOpenSub = { target ->
                            hydrateDraftsFromSession()
                            currentSub = target
                        },
                        onCheckAppUpdate = onCheckAppUpdate,
                        onOpenUpdateSheet = onOpenUpdateSheet,
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .navigationBarsPadding()
                            .padding(horizontal = GalleryHorizontalPadding)
                            .padding(top = 20.dp, bottom = 44.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        when (sub) {
                            SettingsSubpage.CLOUD -> CloudSubpage(
                                session = session,
                                isSyncing = state.isGitHubSyncing,
                                banner = state.githubSyncBanner,
                                repo = repo,
                                onRepoChange = { repo = it },
                                pat = pat,
                                onPatChange = { pat = it },
                                secretName = secretName,
                                onSecretNameChange = { secretName = it },
                                workflowFile = workflowFile,
                                onWorkflowFileChange = { workflowFile = it },
                                apiBase = apiBase,
                                onApiBaseChange = { apiBase = it },
                                syncPat = syncPat,
                                onSyncPatChange = { syncPat = it },
                                autoSync = autoSyncOnLogin,
                                onAutoSyncChange = { autoSyncOnLogin = it },
                                pollEnabled = pollEnabled,
                                onPollEnabledChange = { pollEnabled = it },
                                onDeploy = {
                                    saveCurrentCloudPage()
                                    onDeployGitHubTemplate()
                                },
                                onSyncNow = {
                                    saveCurrentCloudPage()
                                    onSyncToGitHub()
                                },
                                onTrigger = {
                                    saveCurrentCloudPage()
                                    onTriggerGitHubAction()
                                },
                                onCheckLatest = {
                                    saveCurrentCloudPage()
                                    onCheckLatestGitHubRun()
                                },
                            )

                            SettingsSubpage.TIMER -> TimerSubpage(
                                lastAutoSignDate = session.lastAutoSignDate,
                                lastAutoCommentDate = session.lastAutoCommentDate,
                                localEnabled = localEnabled,
                                onLocalEnabledChange = { localEnabled = it },
                                localH = localH,
                                onLocalHChange = { localH = it.filter(Char::isDigit).take(2) },
                                localM = localM,
                                onLocalMChange = { localM = it.filter(Char::isDigit).take(2) },
                                cloudH = cloudH,
                                onCloudHChange = { cloudH = it.filter(Char::isDigit).take(2) },
                                cloudM = cloudM,
                                onCloudMChange = { cloudM = it.filter(Char::isDigit).take(2) },
                                backupEnabled = backupEnabled,
                                onBackupEnabledChange = { backupEnabled = it },
                                backupH = backupH,
                                onBackupHChange = { backupH = it.filter(Char::isDigit).take(2) },
                                backupM = backupM,
                                onBackupMChange = { backupM = it.filter(Char::isDigit).take(2) },
                                autoCommentEnabled = autoCommentEnabled,
                                onAutoCommentEnabledChange = { autoCommentEnabled = it },
                                autoCommentLines = autoCommentLines,
                                onAutoCommentLinesChange = { autoCommentLines = it },
                                onRunWorkerNow = {
                                    onRunWorkerNow()
                                    showToast("已开始在后台执行本地签到")
                                },
                            )

                            SettingsSubpage.PUSH -> PushSubpage(
                                selected = pushChannel,
                                onSelect = { pushChannel = it },
                                target = pushTarget,
                                onTargetChange = { pushTarget = it },
                                extra = pushExtra,
                                onExtraChange = { pushExtra = it },
                            )

                            SettingsSubpage.ACCOUNT -> AccountVehicleSubpage(
                                state = state,
                                onCopy = ::copyValue,
                            )

                            SettingsSubpage.CREDENTIALS -> CredentialsSubpage(
                                session = session,
                                showPlaintext = showSecrets,
                                onCopy = ::copyValue,
                            )

                            SettingsSubpage.EXPORT -> ExportMaintenanceSubpage(
                                onCopyJson = { copyValue("会话 JSON", buildSessionJson(session)) },
                                onCopySummary = { copyValue("账号与车辆摘要", buildSummaryText(state)) },
                                onLogoutClick = { showLogoutSheet = true },
                            )

                            SettingsSubpage.ABOUT -> AboutSubpage(
                                state = state,
                                autoCheckUpdate = autoCheckUpdate,
                                onAutoCheckUpdateChange = { autoCheckUpdate = it },
                                mirrorPrefix = updateMirrorPrefix,
                                onMirrorPrefixChange = { updateMirrorPrefix = it },
                                onCheckNow = {
                                    onSaveUpdateSettings(autoCheckUpdate, updateMirrorPrefix)
                                    onCheckAppUpdate()
                                },
                                onInstallAvailable = onOpenUpdateSheet,
                                onOpenBrowser = onOpenReleaseBrowser,
                            )
                        }
                    }
                }
            }
        }

        GalleryToastHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 28.dp),
        )
    }
}

/* ==================== LEVEL 1: DIRECTORY ==================== */

@Composable
private fun SettingsDirectory(
    state: MainUiState,
    onOpenSub: (SettingsSubpage) -> Unit,
    onCheckAppUpdate: () -> Unit,
    onOpenUpdateSheet: () -> Unit,
) {
    val s = state.session
    val cloudSummary = if (s.githubRepo.isNotBlank() && s.githubPat.isNotBlank()) "已配置" else "未配置"
    val timerSummary = if (s.autoSignEnabled) "%02d:%02d".format(s.autoSignHour, s.autoSignMinute) else "已关闭"
    val pushSummary = NotifyChannelType.fromCode(s.notifyChannel).label.substringBefore(" (")
    val plateSummary = state.dashboard?.vehicles?.firstOrNull()?.first?.plateNo?.ifBlank { "" }.orEmpty()
    val avail = state.availableUpdate

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = GalleryHorizontalPadding)
            .padding(top = 22.dp, bottom = 44.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "签到与通知",
                style = MaterialTheme.typography.bodySmall,
                color = GalleryColors.InkSecondary,
                modifier = Modifier.padding(start = 4.dp),
            )
            GallerySurface {
                DirectoryRow("云端自动签到", cloudSummary) { onOpenSub(SettingsSubpage.CLOUD) }
                GalleryHairline()
                DirectoryRow("定时策略", timerSummary) { onOpenSub(SettingsSubpage.TIMER) }
                GalleryHairline()
                DirectoryRow("结果推送", pushSummary) { onOpenSub(SettingsSubpage.PUSH) }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "账号与数据",
                style = MaterialTheme.typography.bodySmall,
                color = GalleryColors.InkSecondary,
                modifier = Modifier.padding(start = 4.dp),
            )
            GallerySurface {
                DirectoryRow("账号与车辆", plateSummary) { onOpenSub(SettingsSubpage.ACCOUNT) }
                GalleryHairline()
                DirectoryRow("会话凭据", "已脱敏") { onOpenSub(SettingsSubpage.CREDENTIALS) }
                GalleryHairline()
                DirectoryRow("导出与维护", "") { onOpenSub(SettingsSubpage.EXPORT) }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "关于",
                style = MaterialTheme.typography.bodySmall,
                color = GalleryColors.InkSecondary,
                modifier = Modifier.padding(start = 4.dp),
            )
            GallerySurface {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BrandMark(size = 36.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "领克签到助手",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            color = GalleryColors.Ink,
                            maxLines = 1,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "版本 v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                            style = MaterialTheme.typography.bodySmall.tnum(),
                            color = GalleryColors.InkSecondary,
                            maxLines = 1,
                        )
                    }
                    GalleryButton(
                        text = when {
                            avail != null -> "更新 ${avail.tagName}"
                            state.isCheckingUpdate -> "检查中"
                            else -> "检查更新"
                        },
                        onClick = {
                            if (avail != null) onOpenUpdateSheet() else onCheckAppUpdate()
                        },
                        loading = state.isCheckingUpdate,
                        variant = if (avail != null) ButtonVariant.ACCENT else ButtonVariant.INK,
                        compact = true,
                    )
                }
                GalleryHairline()
                DirectoryRow(
                    title = "关于本软件",
                    value = avail?.let { "发现新版本 ${it.tagName}" } ?: "版本详情与更新设置",
                    valueColor = if (avail != null) GalleryColors.Accent else GalleryColors.InkSecondary,
                ) { onOpenSub(SettingsSubpage.ABOUT) }
            }
            if (!state.updateErrorMessage.isNullOrBlank()) {
                GalleryInlineAlert(message = state.updateErrorMessage)
            } else if (!state.updateStatusBanner.isNullOrBlank()) {
                Text(
                    text = state.updateStatusBanner,
                    style = MaterialTheme.typography.bodySmall,
                    color = GalleryColors.InkSecondary,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun DirectoryRow(
    title: String,
    value: String,
    valueColor: Color = GalleryColors.InkSecondary,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = GalleryColors.Ink,
            modifier = Modifier.weight(1f),
        )
        if (value.isNotBlank()) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp).tnum(),
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = GalleryColors.InkTertiary,
            modifier = Modifier.size(18.dp),
        )
    }
}

/* ==================== SUBPAGE 1: CLOUD ==================== */

@Composable
private fun CloudSubpage(
    session: LynkCoSession,
    isSyncing: Boolean,
    banner: String?,
    repo: String,
    onRepoChange: (String) -> Unit,
    pat: String,
    onPatChange: (String) -> Unit,
    secretName: String,
    onSecretNameChange: (String) -> Unit,
    workflowFile: String,
    onWorkflowFileChange: (String) -> Unit,
    apiBase: String,
    onApiBaseChange: (String) -> Unit,
    syncPat: Boolean,
    onSyncPatChange: (Boolean) -> Unit,
    autoSync: Boolean,
    onAutoSyncChange: (Boolean) -> Unit,
    pollEnabled: Boolean,
    onPollEnabledChange: (Boolean) -> Unit,
    onDeploy: () -> Unit,
    onSyncNow: () -> Unit,
    onTrigger: () -> Unit,
    onCheckLatest: () -> Unit,
) {
    var patVisible by remember { mutableStateOf(false) }
    var showGuide by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }

    val cloudPlan = if (session.githubBackupEnabled) {
        "%02d:%02d + %02d:%02d".format(
            session.githubPrimaryHour,
            session.githubPrimaryMinute,
            session.githubBackupHour,
            session.githubBackupMinute,
        )
    } else {
        "%02d:%02d".format(session.githubPrimaryHour, session.githubPrimaryMinute)
    }
    val commentLabel = if (session.autoCommentEnabled) "已开启" else "已关闭"
    val pushLabel = NotifyChannelType.fromCode(session.notifyChannel).label.substringBefore(" (")
    val lastSync = session.lastGitHubSyncTime.takeIf { it.isNotBlank() }?.let { " · 上次上传 ${it.takeLast(8)}" }.orEmpty()

    Text(
        text = "已保存计划：云端 $cloudPlan · 自动评论 $commentLabel · 推送 $pushLabel$lastSync",
        style = MaterialTheme.typography.bodySmall.tnum(),
        color = GalleryColors.InkSecondary,
    )

    if (!banner.isNullOrBlank()) {
        val isErr = banner.contains("失败") || banner.contains("异常")
        if (isErr) {
            GalleryInlineAlert(message = banner)
        } else {
            GallerySurface(shape = RoundedCornerShape(12.dp)) {
                Text(
                    text = banner,
                    style = MaterialTheme.typography.bodySmall,
                    color = GalleryColors.Ink,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            }
        }
    }

    GallerySurface {
        CloudStepRow(
            number = "1",
            title = "上传签到脚本",
            meta = "同步 runner 与定时工作流到仓库",
            busy = isSyncing,
            onRun = onDeploy,
        )
        GalleryHairline()
        CloudStepRow(
            number = "2",
            title = "上传登录态与推送配置",
            meta = "加密写入仓库 Secret",
            busy = isSyncing,
            onRun = onSyncNow,
        )
        GalleryHairline()
        CloudStepRow(
            number = "3",
            title = "云端试跑一次",
            meta = "远程触发工作流验证",
            busy = isSyncing,
            onRun = onTrigger,
        )
    }

    GalleryButton(
        text = if (isSyncing) "处理中…" else "查看最近一次云端结果",
        onClick = onCheckLatest,
        variant = ButtonVariant.SURFACE,
        enabled = !isSyncing,
        modifier = Modifier.fillMaxWidth(),
    )

    GalleryTextField(
        label = "GitHub 仓库",
        value = repo,
        onValueChange = onRepoChange,
        placeholder = "用户名/仓库名 或完整链接",
    )

    GalleryTextField(
        label = "访问令牌（PAT）",
        value = pat,
        onValueChange = onPatChange,
        placeholder = "ghp_... 或 github_pat_...",
        visualTransformation = if (patVisible) VisualTransformation.None else PasswordVisualTransformation(),
        monospace = true,
        trailing = {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { patVisible = !patVisible }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text(
                    text = if (patVisible) "隐藏" else "显示",
                    style = MaterialTheme.typography.labelMedium,
                    color = GalleryColors.InkSecondary,
                )
            }
        },
    )

    GallerySurface {
        ToggleRow(
            title = "云端自动续期登录态",
            meta = "自动回写刷新后的新令牌，防止断签",
            checked = syncPat,
            onCheckedChange = onSyncPatChange,
        )
        GalleryHairline()
        ToggleRow(
            title = "重登后自动更新到云端",
            meta = "重新登录领克后自动上传，免手动操作",
            checked = autoSync,
            onCheckedChange = onAutoSyncChange,
        )
        GalleryHairline()
        ToggleRow(
            title = "手机自动弹出云端通知",
            meta = "每 30 分钟后台轮询结果并弹通知",
            checked = pollEnabled,
            onCheckedChange = onPollEnabledChange,
        )
    }

    CollapsibleSection(
        title = "令牌最小权限说明",
        expanded = showGuide,
        onToggle = { showGuide = !showGuide },
    ) {
        Text(
            text = "Fine-grained 令牌：仅选本仓库，开启 Secrets、Actions、Contents、Workflows 四项读写（部署完成后日常仅需 Secrets 与 Actions）。\nClassic 令牌：仅勾选 repo 与 workflow。",
            style = MaterialTheme.typography.bodySmall,
            color = GalleryColors.InkSecondary,
        )
    }

    CollapsibleSection(
        title = "高级设置",
        expanded = showAdvanced,
        onToggle = { showAdvanced = !showAdvanced },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            GalleryTextField(
                label = "会话 Secret 名称",
                value = secretName,
                onValueChange = onSecretNameChange,
                monospace = true,
            )
            GalleryTextField(
                label = "工作流文件名",
                value = workflowFile,
                onValueChange = onWorkflowFileChange,
                monospace = true,
            )
            GalleryTextField(
                label = "GitHub API 地址",
                value = apiBase,
                onValueChange = onApiBaseChange,
                monospace = true,
            )
        }
    }
}

@Composable
private fun CloudStepRow(
    number: String,
    title: String,
    meta: String,
    busy: Boolean,
    onRun: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(GalleryColors.Background)
                .border(1.dp, GalleryColors.BorderStrong, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold).tnum(),
                color = GalleryColors.Ink,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = GalleryColors.Ink)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = meta, style = MaterialTheme.typography.bodySmall, color = GalleryColors.InkSecondary)
        }
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(GalleryColors.Background)
                .border(1.dp, GalleryColors.Border, CircleShape)
                .clickable(enabled = !busy, onClick = onRun)
                .padding(horizontal = 14.dp, vertical = 7.dp),
        ) {
            Text(
                text = if (busy) "执行中" else "执行",
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                color = if (busy) GalleryColors.InkSecondary else GalleryColors.Ink,
            )
        }
    }
}

/* ==================== SUBPAGE 2: TIMER ==================== */

@Composable
private fun TimerSubpage(
    lastAutoSignDate: String,
    lastAutoCommentDate: String,
    localEnabled: Boolean,
    onLocalEnabledChange: (Boolean) -> Unit,
    localH: String,
    onLocalHChange: (String) -> Unit,
    localM: String,
    onLocalMChange: (String) -> Unit,
    cloudH: String,
    onCloudHChange: (String) -> Unit,
    cloudM: String,
    onCloudMChange: (String) -> Unit,
    backupEnabled: Boolean,
    onBackupEnabledChange: (Boolean) -> Unit,
    backupH: String,
    onBackupHChange: (String) -> Unit,
    backupM: String,
    onBackupMChange: (String) -> Unit,
    autoCommentEnabled: Boolean,
    onAutoCommentEnabledChange: (Boolean) -> Unit,
    autoCommentLines: String,
    onAutoCommentLinesChange: (String) -> Unit,
    onRunWorkerNow: () -> Unit,
) {
    GallerySurface {
        ToggleRow(
            title = "本地每日定时",
            meta = "后台自动执行，无需保持前台",
            checked = localEnabled,
            onCheckedChange = onLocalEnabledChange,
        )
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        GalleryTextField(
            label = "本地 · 时（0–23）",
            value = localH,
            onValueChange = onLocalHChange,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            monospace = true,
            modifier = Modifier.weight(1f),
        )
        GalleryTextField(
            label = "本地 · 分（0–59）",
            value = localM,
            onValueChange = onLocalMChange,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            monospace = true,
            modifier = Modifier.weight(1f),
        )
    }

    Text(
        text = "最近自动签到日期：${lastAutoSignDate.ifBlank { "暂无" }}",
        style = MaterialTheme.typography.bodySmall.tnum(),
        color = GalleryColors.InkSecondary,
    )

    GalleryButton(
        text = "立即在后台跑一次",
        onClick = onRunWorkerNow,
        variant = ButtonVariant.SURFACE,
        modifier = Modifier.fillMaxWidth(),
    )

    GalleryHairline()

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        GalleryTextField(
            label = "云端主签到 · 时",
            value = cloudH,
            onValueChange = onCloudHChange,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            monospace = true,
            modifier = Modifier.weight(1f),
        )
        GalleryTextField(
            label = "云端主签到 · 分",
            value = cloudM,
            onValueChange = onCloudMChange,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            monospace = true,
            modifier = Modifier.weight(1f),
        )
    }

    GallerySurface {
        ToggleRow(
            title = "云端第 2 次补漏",
            meta = "已完成任务自动跳过，防止网络波动漏签",
            checked = backupEnabled,
            onCheckedChange = onBackupEnabledChange,
        )
    }

    if (backupEnabled) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GalleryTextField(
                label = "云端补漏 · 时",
                value = backupH,
                onValueChange = onBackupHChange,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                monospace = true,
                modifier = Modifier.weight(1f),
            )
            GalleryTextField(
                label = "云端补漏 · 分",
                value = backupM,
                onValueChange = onBackupMChange,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                monospace = true,
                modifier = Modifier.weight(1f),
            )
        }
    }

    val lh = (localH.toIntOrNull() ?: 8).coerceIn(0, 23)
    val lm = (localM.toIntOrNull() ?: 30).coerceIn(0, 59)
    val ch = (cloudH.toIntOrNull() ?: LynkCoSession.DEFAULT_CLOUD_PRIMARY_HOUR).coerceIn(0, 23)
    val cm = (cloudM.toIntOrNull() ?: LynkCoSession.DEFAULT_CLOUD_PRIMARY_MINUTE).coerceIn(0, 59)
    val bh = (backupH.toIntOrNull() ?: LynkCoSession.DEFAULT_CLOUD_BACKUP_HOUR).coerceIn(0, 23)
    val bm = (backupM.toIntOrNull() ?: LynkCoSession.DEFAULT_CLOUD_BACKUP_MINUTE).coerceIn(0, 59)

    val summary = if (backupEnabled) {
        "当前计划：本地 %02d:%02d，云端 %02d:%02d + %02d:%02d（北京时间，云端修改后需在云端页执行第 1 步生效）。".format(
            lh, lm, ch, cm, bh, bm,
        )
    } else {
        "当前计划：本地 %02d:%02d，云端 %02d:%02d（北京时间，云端修改后需在云端页执行第 1 步生效）。".format(
            lh, lm, ch, cm,
        )
    }
    Text(text = summary, style = MaterialTheme.typography.bodySmall.tnum(), color = GalleryColors.InkSecondary)

    val hitsPeak = GitHubSecretsClient.isGitHubSchedulePeak(ch, cm) ||
        (backupEnabled && GitHubSecretsClient.isGitHubSchedulePeak(bh, bm))
    Text(
        text = if (hitsPeak) {
            "高峰提醒：当前云端时间落在 GitHub Actions 高峰时段（08:xx / 20:xx）或整 5 分钟刻度，可能延迟 5–30 分钟甚至漏触发；推荐 09:17 / 21:23 等错峰分钟，且修改后至少提前 15–30 分钟生效。"
        } else {
            "错峰状态：已避开 GitHub Actions 高峰（08:xx / 20:xx）及整 5 分钟刻度；修改定时后请至少提前 15–30 分钟部署生效。"
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (hitsPeak) GalleryColors.Accent else GalleryColors.InkSecondary,
    )

    GalleryHairline()

    GallerySurface {
        ToggleRow(
            title = "自动发表评论",
            meta = "开启后云端主定时与本机定时均会随机选文发评（官奖需被加精）",
            checked = autoCommentEnabled,
            onCheckedChange = onAutoCommentEnabledChange,
        )
    }

    if (autoCommentEnabled) {
        GalleryTextField(
            label = "自定义评论文案（可选，每行一条随机抽取）",
            value = autoCommentLines,
            onValueChange = onAutoCommentLinesChange,
            placeholder = "留空则从内置车主文案池随机挑选",
            singleLine = false,
            minLines = 3,
            maxLines = 5,
        )
        Text(
            text = "最近自动评论日期：${lastAutoCommentDate.ifBlank { "暂无" }}；云端仅在主定时执行一次，避免早晚重复刷评。保存后请在「云端自动签到」执行第 1 步同步到仓库。",
            style = MaterialTheme.typography.bodySmall.tnum(),
            color = GalleryColors.InkSecondary,
        )
    }
}

/* ==================== SUBPAGE 3: PUSH ==================== */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PushSubpage(
    selected: NotifyChannelType,
    onSelect: (NotifyChannelType) -> Unit,
    target: String,
    onTargetChange: (String) -> Unit,
    extra: String,
    onExtraChange: (String) -> Unit,
) {
    var targetVisible by remember { mutableStateOf(false) }

    Text(
        text = "签到完成后将结果推送到即时通讯工具，保存后在云端自动签到第 2 步一并上传。",
        style = MaterialTheme.typography.bodySmall,
        color = GalleryColors.InkSecondary,
    )

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NotifyChannelType.entries.forEach { ch ->
            val on = ch == selected
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (on) GalleryColors.Ink else GalleryColors.Surface)
                    .border(1.dp, if (on) GalleryColors.Ink else GalleryColors.Border, CircleShape)
                    .clickable { onSelect(ch) }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Text(
                    text = ch.label.substringBefore(" ("),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (on) Color.White else GalleryColors.InkSecondary,
                )
            }
        }
    }

    if (selected != NotifyChannelType.NONE) {
        GalleryTextField(
            label = selected.targetLabel,
            value = target,
            onValueChange = onTargetChange,
            placeholder = selected.targetHint,
            visualTransformation = if (targetVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailing = {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { targetVisible = !targetVisible }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = if (targetVisible) "隐藏" else "显示",
                        style = MaterialTheme.typography.labelMedium,
                        color = GalleryColors.InkSecondary,
                    )
                }
            },
        )
        val extraLabel = selected.extraLabel
        if (extraLabel != null) {
            GalleryTextField(
                label = extraLabel,
                value = extra,
                onValueChange = onExtraChange,
                placeholder = selected.extraHint.orEmpty(),
            )
        }
    }
}

/* ==================== SUBPAGE 4: ACCOUNT & VEHICLE ==================== */

@Composable
private fun AccountVehicleSubpage(
    state: MainUiState,
    onCopy: (String, String) -> Unit,
) {
    val dash = state.dashboard
    if (dash == null) {
        GallerySurface {
            Text(
                text = "暂无账号与车辆详情，请返回工作台刷新后查看。",
                style = MaterialTheme.typography.bodySmall,
                color = GalleryColors.InkSecondary,
                modifier = Modifier.padding(20.dp),
            )
        }
        return
    }

    val p = dash.profile
    GallerySurface {
        CopyRow("昵称", p.displayName, monospace = false) { onCopy("昵称", p.displayName) }
        GalleryHairline()
        CopyRow("绑定手机号", p.mobile, monospace = true) { onCopy("手机号", p.mobile) }
        GalleryHairline()
        CopyRow("User ID", p.id, monospace = true) { onCopy("User ID", p.id) }
    }

    dash.vehicles.forEachIndexed { idx, (v, _) ->
        val encVin = remember(v.vin) { runCatching { LynkCoCrypto.encryptVin(v.vin) }.getOrDefault("") }
        val vehLabel = if (dash.vehicles.size > 1) "车辆 ${idx + 1}" else "车辆与车牌"
        GallerySurface {
            CopyRow(
                label = vehLabel,
                value = "${v.nickName.ifBlank { v.modelName }} · ${v.plateNo}",
                monospace = false,
            ) { onCopy("车牌号", v.plateNo) }
            GalleryHairline()
            CopyRow("VIN 车架号", v.vin, monospace = true) { onCopy("VIN", v.vin) }
            GalleryHairline()
            CopyRow("加密 VIN", encVin, monospace = true) { onCopy("加密 VIN", encVin) }
            GalleryHairline()
            CopyRow("SeriesCode / TSP Platform", "${v.seriesCode} / ${v.tspPlatform}", monospace = true) {
                onCopy("SeriesCode", v.seriesCode)
            }
            GalleryHairline()
            CopyRow("TSP Host", v.tspHost, monospace = true) { onCopy("TSP Host", v.tspHost) }
            if (v.tboxId.isNotBlank()) {
                GalleryHairline()
                CopyRow("T-Box ID", v.tboxId, monospace = true) { onCopy("T-Box ID", v.tboxId) }
            }
            if (v.iccid.isNotBlank()) {
                GalleryHairline()
                CopyRow("SIM ICCID", v.iccid, monospace = true) { onCopy("ICCID", v.iccid) }
            }
        }
    }
}

/* ==================== SUBPAGE 5: CREDENTIALS ==================== */

@Composable
private fun CredentialsSubpage(
    session: LynkCoSession,
    showPlaintext: Boolean,
    onCopy: (String, String) -> Unit,
) {
    Text(
        text = if (showPlaintext) "当前已显示敏感明文，请勿向他人截图泄露。" else "默认脱敏展示，点右上角眼睛图标可切换显示明文。",
        style = MaterialTheme.typography.bodySmall,
        color = GalleryColors.InkSecondary,
    )

    GallerySurface {
        CopyRow(
            label = "UAA Token",
            value = displaySecret(session.uaaToken, showPlaintext),
            monospace = true,
            enabled = session.uaaToken.isNotBlank(),
        ) { onCopy("UAA Token", session.uaaToken) }
        GalleryHairline()
        CopyRow(
            label = "UAA Refresh Token",
            value = displaySecret(session.uaaRefreshToken, showPlaintext),
            monospace = true,
            enabled = session.uaaRefreshToken.isNotBlank(),
        ) { onCopy("UAA Refresh Token", session.uaaRefreshToken) }
        GalleryHairline()
        CopyRow("UAA Token 过期时间", formatExpireMs(session.uaaExpireAt), monospace = true) {
            onCopy("UAA Token 过期时间", formatExpireMs(session.uaaExpireAt))
        }
        GalleryHairline()
        CopyRow("UAA Refresh 过期时间", formatExpireMs(session.uaaRefreshExpireAt), monospace = true) {
            onCopy("UAA Refresh 过期时间", formatExpireMs(session.uaaRefreshExpireAt))
        }
        GalleryHairline()
        CopyRow("UAA Device ID", session.uaaDeviceId.ifBlank { "未获取" }, monospace = true, enabled = session.uaaDeviceId.isNotBlank()) {
            onCopy("UAA Device ID", session.uaaDeviceId)
        }
        GalleryHairline()
        CopyRow("Account ID", session.accountId.ifBlank { "未获取" }, monospace = true, enabled = session.accountId.isNotBlank()) {
            onCopy("Account ID", session.accountId)
        }
    }

    GallerySurface {
        CopyRow(
            label = "GRIC Access Token",
            value = displaySecret(session.gricAccessToken, showPlaintext),
            monospace = true,
            enabled = session.gricAccessToken.isNotBlank(),
        ) { onCopy("GRIC Access Token", session.gricAccessToken) }
        GalleryHairline()
        CopyRow(
            label = "GRIC Refresh Token",
            value = displaySecret(session.gricRefreshToken, showPlaintext),
            monospace = true,
            enabled = session.gricRefreshToken.isNotBlank(),
        ) { onCopy("GRIC Refresh Token", session.gricRefreshToken) }
        GalleryHairline()
        CopyRow("GRIC 过期时间", formatExpireMs(session.gricExpireAt), monospace = true) {
            onCopy("GRIC 过期时间", formatExpireMs(session.gricExpireAt))
        }
        GalleryHairline()
        CopyRow("GRIC Device ID", session.gricDeviceId.ifBlank { "未获取" }, monospace = true, enabled = session.gricDeviceId.isNotBlank()) {
            onCopy("GRIC Device ID", session.gricDeviceId)
        }
        GalleryHairline()
        CopyRow("GRIC User ID", session.gricUserId.ifBlank { "未获取" }, monospace = true, enabled = session.gricUserId.isNotBlank()) {
            onCopy("GRIC User ID", session.gricUserId)
        }
    }
}

/* ==================== SUBPAGE 6: EXPORT ==================== */

@Composable
private fun ExportMaintenanceSubpage(
    onCopyJson: () -> Unit,
    onCopySummary: () -> Unit,
    onLogoutClick: () -> Unit,
) {
    Text(
        text = "导出格式兼容本地 Python 采集脚本，可直接粘贴至 .lynkco_session.json。",
        style = MaterialTheme.typography.bodySmall,
        color = GalleryColors.InkSecondary,
    )
    GalleryButton(
        text = "复制完整会话 JSON",
        onClick = onCopyJson,
        variant = ButtonVariant.SURFACE,
        modifier = Modifier.fillMaxWidth(),
    )
    GalleryButton(
        text = "复制账号与车辆摘要",
        onClick = onCopySummary,
        variant = ButtonVariant.SURFACE,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(modifier = Modifier.height(6.dp))
    GalleryButton(
        text = "退出领克账号",
        onClick = onLogoutClick,
        variant = ButtonVariant.DANGER,
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        text = "退出后本地定时任务将暂停，GitHub 云端配置会保留。",
        style = MaterialTheme.typography.bodySmall,
        color = GalleryColors.InkSecondary,
    )
}

/* ==================== SUBPAGE 7: ABOUT & UPDATE ==================== */

@Composable
private fun AboutSubpage(
    state: MainUiState,
    autoCheckUpdate: Boolean,
    onAutoCheckUpdateChange: (Boolean) -> Unit,
    mirrorPrefix: String,
    onMirrorPrefixChange: (String) -> Unit,
    onCheckNow: () -> Unit,
    onInstallAvailable: () -> Unit,
    onOpenBrowser: () -> Unit,
) {
    var showMirror by remember { mutableStateOf(mirrorPrefix.isNotBlank()) }
    val avail = state.availableUpdate

    GallerySurface {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BrandMark(size = 44.dp)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "领克签到助手 (LynkCo Assistant)",
                    style = MaterialTheme.typography.titleSmall,
                    color = GalleryColors.Ink,
                )
                Text(
                    text = "版本 v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.bodySmall.tnum(),
                    color = GalleryColors.InkSecondary,
                )
                Text(
                    text = "领克车主每日签到、任务领券与云端托管工具",
                    style = MaterialTheme.typography.bodySmall,
                    color = GalleryColors.InkTertiary,
                )
            }
        }
    }

    GallerySurface {
        InfoRow("当前版本", "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
        GalleryHairline()
        InfoRow("应用包名", BuildConfig.APPLICATION_ID)
        GalleryHairline()
        InfoRow("开源仓库", BuildConfig.UPDATE_REPO)
        GalleryHairline()
        InfoRow(
            "更新通道",
            if (mirrorPrefix.isNotBlank()) "自定义加速 + 国内节点兜底" else "国内加速优先（自动切换）",
        )
        GalleryHairline()
        InfoRow(
            "上次检查",
            if (state.session.lastUpdateCheckMs > 0L) formatExpireMs(state.session.lastUpdateCheckMs) else "尚未检查",
        )
    }

    if (avail != null) {
        GallerySurface {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "发现新版本 ${avail.tagName}",
                    style = MaterialTheme.typography.titleSmall,
                    color = GalleryColors.Accent,
                )
                Text(
                    text = "${avail.apkName}（${formatBytes(avail.apkSizeBytes)}）",
                    style = MaterialTheme.typography.bodySmall.tnum(),
                    color = GalleryColors.InkSecondary,
                )
                GalleryButton(
                    text = if (state.isDownloadingUpdate) "正在下载更新..." else "下载并安装 ${avail.tagName}",
                    onClick = onInstallAvailable,
                    variant = ButtonVariant.ACCENT,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    if (!state.updateErrorMessage.isNullOrBlank()) {
        GalleryInlineAlert(message = state.updateErrorMessage)
    } else if (!state.updateStatusBanner.isNullOrBlank()) {
        Text(
            text = state.updateStatusBanner,
            style = MaterialTheme.typography.bodySmall,
            color = GalleryColors.InkSecondary,
        )
    }

    GalleryButton(
        text = if (state.isCheckingUpdate) "正在检查..." else "检查更新",
        onClick = onCheckNow,
        loading = state.isCheckingUpdate,
        variant = if (avail == null) ButtonVariant.INK else ButtonVariant.SURFACE,
        modifier = Modifier.fillMaxWidth(),
    )

    GalleryButton(
        text = "在浏览器打开 Releases 页面",
        onClick = onOpenBrowser,
        variant = ButtonVariant.SURFACE,
        modifier = Modifier.fillMaxWidth(),
    )

    GallerySurface {
        ToggleRow(
            title = "启动时自动检查更新",
            meta = "每隔 6 小时静默检测 GitHub 最新正式包并弹窗提醒",
            checked = autoCheckUpdate,
            onCheckedChange = onAutoCheckUpdateChange,
        )
    }

    CollapsibleSection(
        title = "自定义加速节点（可选）",
        expanded = showMirror,
        onToggle = { showMirror = !showMirror },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GalleryTextField(
                label = "优先使用的加速代理前缀",
                value = mirrorPrefix,
                onValueChange = onMirrorPrefixChange,
                placeholder = "留空即默认使用内置国内多节点加速",
                monospace = true,
            )
            Text(
                text = "默认已内置国内多节点加速（edgeone / cdn / hk.gh-proxy.org、gh-proxy.com、ghfast.top）自动故障切换并支持 GitHub 直连兜底，且强制校验 APK 格式与 SHA-256 完整性。",
                style = MaterialTheme.typography.bodySmall,
                color = GalleryColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun InfoRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = GalleryColors.InkSecondary)
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium).tnum(),
            color = GalleryColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/* ==================== SHARED SETTINGS PIECES ==================== */

@Composable
private fun ToggleRow(
    title: String,
    meta: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onCheckedChange(!checked) }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = GalleryColors.Ink)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = meta, style = MaterialTheme.typography.bodySmall, color = GalleryColors.InkSecondary)
        }
        GallerySwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun CopyRow(
    label: String,
    value: String,
    monospace: Boolean,
    enabled: Boolean = value.isNotBlank(),
    onCopy: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.labelMedium, color = GalleryColors.InkSecondary)
            Spacer(modifier = Modifier.height(3.dp))
            SelectionContainer {
                Text(
                    text = value.ifBlank { "未获取" },
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        fontFamily = if (monospace) FontFamily.Monospace else FontFamily.SansSerif,
                    ).tnum(),
                    color = GalleryColors.Ink,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        GalleryIconButton(
            icon = Icons.Rounded.ContentCopy,
            contentDescription = "复制 $label",
            onClick = onCopy,
            enabled = enabled,
            tint = GalleryColors.InkSecondary,
            iconSize = 17.dp,
        )
    }
}

@Composable
private fun CollapsibleSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        GalleryHairline()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onToggle,
                )
                .padding(vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = GalleryColors.Ink)
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = GalleryColors.InkSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
        if (expanded) {
            Box(modifier = Modifier.padding(bottom = 8.dp)) {
                content()
            }
        }
    }
}

private fun displaySecret(raw: String, plaintext: Boolean): String {
    if (raw.isBlank()) return "未获取"
    if (plaintext) return raw
    if (raw.length <= 16) return "${raw.take(4)}****"
    return "${raw.take(10)}...${raw.takeLast(6)}（共 ${raw.length} 字符）"
}

private fun formatExpireMs(ms: Long): String {
    if (ms <= 0L) return "未知"
    return runCatching {
        Instant.ofEpochMilli(ms)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
    }.getOrDefault("未知")
}

internal fun buildSessionJson(session: LynkCoSession): String {
    return JSONObject().apply {
        put("uaa_token", session.uaaToken)
        put("uaa_refresh_token", session.uaaRefreshToken)
        put("uaa_expire_at", session.uaaExpireAt)
        put("uaa_refresh_expire_at", session.uaaRefreshExpireAt)
        put("uaa_device_id", session.uaaDeviceId)
        put("account_id", session.accountId)
        put("gric_access_token", session.gricAccessToken)
        put("gric_refresh_token", session.gricRefreshToken)
        put("gric_expire_at", session.gricExpireAt)
        put("gric_device_id", session.gricDeviceId)
        put("gric_user_id", session.gricUserId)
    }.toString(2)
}

private fun buildSummaryText(state: MainUiState): String {
    val s = state.session
    val d = state.dashboard
    return buildString {
        appendLine("=== UAA 凭据 ===")
        appendLine("uaa_token: ${s.uaaToken}")
        appendLine("uaa_refresh_token: ${s.uaaRefreshToken}")
        appendLine("uaa_expire_at: ${formatExpireMs(s.uaaExpireAt)}")
        appendLine("uaa_device_id: ${s.uaaDeviceId}")
        appendLine("account_id: ${s.accountId}")
        appendLine()
        appendLine("=== GRIC 凭据 ===")
        appendLine("gric_access_token: ${s.gricAccessToken}")
        appendLine("gric_refresh_token: ${s.gricRefreshToken}")
        appendLine("gric_expire_at: ${formatExpireMs(s.gricExpireAt)}")
        appendLine("gric_device_id: ${s.gricDeviceId}")
        appendLine("gric_user_id: ${s.gricUserId}")
        if (d != null) {
            appendLine()
            appendLine("=== 账号与车辆 ===")
            appendLine("昵称: ${d.profile.displayName} | 手机: ${d.profile.mobile} | UserID: ${d.profile.id}")
            d.vehicles.forEach { (v, _) ->
                val encVin = runCatching { LynkCoCrypto.encryptVin(v.vin) }.getOrDefault("")
                appendLine("车辆: ${v.nickName.ifBlank { v.modelName }} (${v.plateNo})")
                appendLine("  VIN: ${v.vin}")
                appendLine("  X-VEHICLE-IDENTIFIER: $encVin")
                appendLine("  seriesCode=${v.seriesCode} tspPlatform=${v.tspPlatform} tspHost=${v.tspHost}")
                if (v.tboxId.isNotBlank()) appendLine("  tboxId=${v.tboxId} iccid=${v.iccid}")
            }
        }
    }.trim()
}
