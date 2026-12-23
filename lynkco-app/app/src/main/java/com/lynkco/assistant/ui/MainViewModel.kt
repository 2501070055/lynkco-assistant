package com.lynkco.assistant.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lynkco.assistant.BuildConfig
import com.lynkco.assistant.data.AppReleaseInfo
import com.lynkco.assistant.data.CouponCenterItem
import com.lynkco.assistant.data.DashboardData
import com.lynkco.assistant.data.GeetestConfig
import com.lynkco.assistant.data.GeetestResult
import com.lynkco.assistant.data.GitHubConfigDraft
import com.lynkco.assistant.data.LynkCoSession
import com.lynkco.assistant.data.SessionStore
import com.lynkco.assistant.data.SignAttemptLog
import com.lynkco.assistant.network.ApiException
import com.lynkco.assistant.network.AppUpdateClient
import com.lynkco.assistant.network.GitHubSecretsClient
import com.lynkco.assistant.network.LynkCoApiClient
import com.lynkco.assistant.network.UaaSessionExpiredException
import com.lynkco.assistant.util.ApkInstaller
import com.lynkco.assistant.util.Notifier
import com.lynkco.assistant.worker.AutoSignWorker
import com.lynkco.assistant.worker.GitHubRunMonitorWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class LoginMode {
    PASSWORD,
    SMS,
    TOKEN,
    JSON,
}

enum class GeetestPurpose {
    SEND_SMS,
    PASSWORD_LOGIN,
    PARTNER_CLOCKIN,
}

data class MainUiState(
    val isLoggedIn: Boolean = false,
    val isLoading: Boolean = false,
    val isSigning: Boolean = false,
    val isTaskRunning: Boolean = false,
    val isCouponRunning: Boolean = false,
    val isGitHubSyncing: Boolean = false,
    val githubSyncBanner: String? = null,
    val centerCoupons: List<CouponCenterItem> = emptyList(),
    val pendingClockInHbId: String = "",
    val pendingClockInContent: String = "",
    val pendingClockInEventLinkId: String = "",
    val loginMode: LoginMode = LoginMode.PASSWORD,
    val mobileInput: String = "",
    val passwordInput: String = "",
    val smsCodeInput: String = "",
    val smsCountdownSec: Int = 0,
    val activeGeetestConfig: GeetestConfig? = null,
    val geetestPurpose: GeetestPurpose = GeetestPurpose.SEND_SMS,
    val dashboard: DashboardData? = null,
    val session: LynkCoSession = LynkCoSession(),
    val statusBanner: String? = null,
    val errorMessage: String? = null,
    val signLogs: List<SignAttemptLog> = emptyList(),
    val isCheckingUpdate: Boolean = false,
    val isDownloadingUpdate: Boolean = false,
    val updateDownloadedBytes: Long = 0L,
    val updateTotalBytes: Long = 0L,
    val availableUpdate: AppReleaseInfo? = null,
    val latestReleaseChecked: AppReleaseInfo? = null,
    val showUpdateSheet: Boolean = false,
    val updateStatusBanner: String? = null,
    val updateErrorMessage: String? = null,
    val downloadedApkPath: String? = null,
    val awaitingInstallPermission: Boolean = false,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SessionStore(application)
    private val api = LynkCoApiClient(store)
    private val githubClient = GitHubSecretsClient(store)
    private val updateClient = AppUpdateClient()
    private var updateDownloadJob: Job? = null

    private val _ui = MutableStateFlow(MainUiState())
    val ui: StateFlow<MainUiState> = _ui.asStateFlow()

    init {
        val session = store.load()
        val loggedIn = session.uaaToken.isNotBlank()
        _ui.update {
            it.copy(
                isLoggedIn = loggedIn,
                session = session,
                signLogs = session.signLogs,
            )
        }
        if (loggedIn) {
            refreshDashboardAndAutoSign()
        }
        if (session.githubPollEnabled && session.githubRepo.isNotBlank() && session.githubPat.isNotBlank()) {
            GitHubRunMonitorWorker.schedule(application, true)
        }
        if (session.autoCheckUpdate && System.currentTimeMillis() - session.lastUpdateCheckMs >= AUTO_UPDATE_INTERVAL_MS) {
            checkAppUpdate(manual = false)
        }
    }

    fun updateLoginMode(mode: LoginMode) {
        _ui.update { it.copy(loginMode = mode, errorMessage = null, statusBanner = null) }
    }

    fun updateMobile(v: String) {
        _ui.update { it.copy(mobileInput = v.filter { ch -> ch.isDigit() }.take(11), errorMessage = null) }
    }

    fun updatePassword(v: String) {
        _ui.update { it.copy(passwordInput = v, errorMessage = null) }
    }

    fun updateSmsCode(v: String) {
        _ui.update { it.copy(smsCodeInput = v.filter { ch -> ch.isDigit() }.take(8), errorMessage = null) }
    }

    fun clearMessages() {
        _ui.update { it.copy(errorMessage = null, statusBanner = null) }
    }

    fun clearError() {
        _ui.update { it.copy(errorMessage = null) }
    }

    fun clearStatusBanner() {
        _ui.update { it.copy(statusBanner = null) }
    }

    fun startGeetestForSms() {
        val mobile = _ui.value.mobileInput.trim()
        if (mobile.length < 11) {
            _ui.update { it.copy(errorMessage = "请输入 11 位手机号码") }
            return
        }
        launchGeetest(GeetestPurpose.SEND_SMS)
    }

    fun startGeetestForPasswordLogin() {
        val mobile = _ui.value.mobileInput.trim()
        val pwd = _ui.value.passwordInput
        if (mobile.length < 11) {
            _ui.update { it.copy(errorMessage = "请输入 11 位手机号码") }
            return
        }
        if (pwd.isBlank()) {
            _ui.update { it.copy(errorMessage = "请输入登录密码") }
            return
        }
        launchGeetest(GeetestPurpose.PASSWORD_LOGIN)
    }

    private fun launchGeetest(purpose: GeetestPurpose) {
        viewModelScope.launch {
            _ui.update { it.copy(isLoading = true, errorMessage = null, geetestPurpose = purpose) }
            try {
                val cfg = api.getGeetestConfig()
                _ui.update { it.copy(isLoading = false, activeGeetestConfig = cfg) }
            } catch (t: Throwable) {
                _ui.update { it.copy(isLoading = false, errorMessage = t.message ?: "获取极验配置失败") }
            }
        }
    }

    fun dismissGeetest() {
        _ui.update { it.copy(activeGeetestConfig = null) }
    }

    fun onGeetestError(msg: String) {
        _ui.update { it.copy(activeGeetestConfig = null, errorMessage = "极验滑块异常: $msg") }
    }

    fun onGeetestSuccess(result: GeetestResult) {
        val mobile = _ui.value.mobileInput.trim()
        val purpose = _ui.value.geetestPurpose
        val password = _ui.value.passwordInput
        _ui.update { it.copy(activeGeetestConfig = null, isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            when (purpose) {
                GeetestPurpose.SEND_SMS -> {
                    try {
                        api.validateGeetestAndSendSms(mobile, result)
                        _ui.update {
                            it.copy(
                                isLoading = false,
                                statusBanner = "短信验证码已发送至 $mobile",
                            )
                        }
                        startCountdown()
                    } catch (t: Throwable) {
                        _ui.update { it.copy(isLoading = false, errorMessage = t.message ?: "发送短信失败") }
                    }
                }
                GeetestPurpose.PASSWORD_LOGIN -> {
                    try {
                        val sess = api.loginWithPassword(mobile, password, result)
                        AutoSignWorker.schedule(getApplication(), sess.autoSignEnabled, sess.autoSignHour, sess.autoSignMinute)
                        _ui.update {
                            it.copy(
                                isLoggedIn = true,
                                isLoading = false,
                                session = sess,
                                statusBanner = "密码登录成功，正在同步个人、签到与车况数据...",
                            )
                        }
                        refreshDashboardAndAutoSign()
                        maybeAutoSyncGitHubAfterLogin()
                    } catch (e: ApiException) {
                        if (e.apiCode == "untrusted.device") {
                            _ui.update {
                                it.copy(
                                    isLoading = false,
                                    loginMode = LoginMode.SMS,
                                    statusBanner = "新设备首次登录需短信验证（${e.message}），已自动切换至验证码登录",
                                    errorMessage = null,
                                )
                            }
                        } else {
                            _ui.update { it.copy(isLoading = false, errorMessage = e.message ?: "密码登录失败") }
                        }
                        } catch (t: Throwable) {
                        _ui.update { it.copy(isLoading = false, errorMessage = t.message ?: "密码登录失败") }
                    }
                }
                GeetestPurpose.PARTNER_CLOCKIN -> {
                    val cur = _ui.value
                    _ui.update { it.copy(isLoading = false, isTaskRunning = true) }
                    try {
                        val certifyId = api.validateGeetestOnly(result)
                        val res = api.performPartnerClockIn(
                            targetHbId = cur.pendingClockInHbId.ifBlank { null },
                            content = cur.pendingClockInContent,
                            geetestChallenge = result.lotNumber,
                            geetestCertifyId = certifyId,
                            eventLinkId = cur.pendingClockInEventLinkId.ifBlank { null },
                        )
                        val data = api.collectDashboard()
                        val latestSess = store.load()
                        _ui.update {
                            it.copy(
                                isTaskRunning = false,
                                dashboard = data,
                                session = latestSess,
                                signLogs = latestSess.signLogs,
                                statusBanner = if (res.success) res.message else null,
                                errorMessage = if (res.success) null else res.message,
                            )
                        }
                    } catch (t: Throwable) {
                        if (handleUaaSessionExpired(t)) return@launch
                        val latestSess = store.load()
                        _ui.update {
                            it.copy(
                                isTaskRunning = false,
                                signLogs = latestSess.signLogs,
                                errorMessage = t.message ?: "领地伙伴打卡校验失败",
                            )
                        }
                    }
                }
            }
        }
    }

    private fun startCountdown() {
        viewModelScope.launch {
            for (sec in 60 downTo 0) {
                _ui.update { it.copy(smsCountdownSec = sec) }
                if (sec > 0) delay(1000L)
            }
        }
    }

    fun loginWithSms() {
        val mobile = _ui.value.mobileInput.trim()
        val code = _ui.value.smsCodeInput.trim()
        if (mobile.length < 11 || code.length < 4) {
            _ui.update { it.copy(errorMessage = "请输入完整的手机号与短信验证码") }
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val sess = api.loginWithSms(mobile, code)
                AutoSignWorker.schedule(getApplication(), sess.autoSignEnabled, sess.autoSignHour, sess.autoSignMinute)
                _ui.update {
                    it.copy(
                        isLoggedIn = true,
                        isLoading = false,
                        session = sess,
                        statusBanner = "登录成功，正在同步个人、签到与车况数据...",
                    )
                }
                refreshDashboardAndAutoSign()
                maybeAutoSyncGitHubAfterLogin()
            } catch (t: Throwable) {
                _ui.update { it.copy(isLoading = false, errorMessage = t.message ?: "登录失败") }
            }
        }
    }

    fun importManualTokens(token: String, refreshToken: String) {
        if (token.isBlank()) {
            _ui.update { it.copy(errorMessage = "UAA token 不能为空") }
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val sess = api.importManualTokens(token, refreshToken)
                AutoSignWorker.schedule(getApplication(), sess.autoSignEnabled, sess.autoSignHour, sess.autoSignMinute)
                _ui.update {
                    it.copy(
                        isLoggedIn = true,
                        isLoading = false,
                        session = sess,
                        statusBanner = "Token 导入验证成功",
                    )
                }
                refreshDashboardAndAutoSign()
                maybeAutoSyncGitHubAfterLogin()
            } catch (t: Throwable) {
                if (t is UaaSessionExpiredException) {
                    store.clearAuthTokens()
                    val cleared = store.load()
                    _ui.update {
                        it.copy(
                            isLoading = false,
                            session = cleared,
                            signLogs = cleared.signLogs,
                            errorMessage = t.message ?: "Token 校验失败",
                        )
                    }
                } else {
                    _ui.update { it.copy(isLoading = false, errorMessage = t.message ?: "Token 校验失败") }
                }
            }
        }
    }

    fun importSessionJson(rawJson: String) {
        viewModelScope.launch {
            _ui.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val sess = api.importSessionJson(rawJson)
                AutoSignWorker.schedule(getApplication(), sess.autoSignEnabled, sess.autoSignHour, sess.autoSignMinute)
                _ui.update {
                    it.copy(
                        isLoggedIn = true,
                        isLoading = false,
                        session = sess,
                        statusBanner = "JSON 导入登录成功，正在同步个人、签到与车况数据...",
                    )
                }
                refreshDashboardAndAutoSign()
                maybeAutoSyncGitHubAfterLogin()
            } catch (t: Throwable) {
                if (t is UaaSessionExpiredException) {
                    store.clearAuthTokens()
                    val cleared = store.load()
                    _ui.update {
                        it.copy(
                            isLoading = false,
                            session = cleared,
                            signLogs = cleared.signLogs,
                            errorMessage = t.message ?: "JSON 导入失败",
                        )
                    }
                } else {
                    _ui.update { it.copy(isLoading = false, errorMessage = t.message ?: "JSON 导入失败") }
                }
            }
        }
    }

    fun refreshDashboardAndAutoSign() {
        viewModelScope.launch {
            _ui.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                var banner: String? = null
                val session = store.load()
                if (session.autoSignEnabled) {
                    val signRes = api.performAutoSignIn("启动检查")
                    if (signRes.signedNow) {
                        banner = "${signRes.message} ${signRes.rewardSummary}".trim()
                        Notifier.notifySignEvent(getApplication(), "领克自动签到成功", banner)
                    } else if (!signRes.alreadySigned) {
                        banner = signRes.message
                    }
                }
                val data = api.collectDashboard()
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isLoading = false,
                        dashboard = data,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        statusBanner = banner ?: it.statusBanner,
                    )
                }
            } catch (t: Throwable) {
                if (handleUaaSessionExpired(t)) return@launch
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isLoading = false,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        errorMessage = t.message ?: "数据刷新失败",
                    )
                }
            }
        }
    }

    fun triggerSignNow() {
        viewModelScope.launch {
            _ui.update { it.copy(isSigning = true, errorMessage = null) }
            try {
                val res = api.performAutoSignIn("手动触发")
                val data = api.collectDashboard()
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isSigning = false,
                        dashboard = data,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        statusBanner = "${res.message} ${res.rewardSummary}".trim(),
                    )
                }
            } catch (t: Throwable) {
                if (handleUaaSessionExpired(t)) return@launch
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isSigning = false,
                        signLogs = latestSess.signLogs,
                        errorMessage = t.message ?: "签到异常",
                    )
                }
            }
        }
    }

    fun supplementSign(dateStr: String) {
        viewModelScope.launch {
            _ui.update { it.copy(isSigning = true, errorMessage = null) }
            try {
                val res = api.supplementSign(dateStr)
                val data = api.collectDashboard()
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isSigning = false,
                        dashboard = data,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        statusBanner = res.message,
                    )
                }
            } catch (t: Throwable) {
                if (handleUaaSessionExpired(t)) return@launch
                _ui.update { it.copy(isSigning = false, errorMessage = t.message ?: "补签失败") }
            }
        }
    }

    fun updateAutoSignSettings(enabled: Boolean, hour: Int, minute: Int) {
        val updated = store.load().copy(
            autoSignEnabled = enabled,
            autoSignHour = hour.coerceIn(0, 23),
            autoSignMinute = minute.coerceIn(0, 59),
        )
        store.save(updated)
        AutoSignWorker.schedule(getApplication(), updated.autoSignEnabled, updated.autoSignHour, updated.autoSignMinute)
        _ui.update {
            it.copy(
                session = updated,
                statusBanner = if (enabled) {
                    "已开启每日 %02d:%02d 自动签到".format(updated.autoSignHour, updated.autoSignMinute)
                } else {
                    "已关闭每日自动签到"
                },
            )
        }
    }

    fun testBackgroundWorkerNow() {
        AutoSignWorker.runImmediateOnce(getApplication())
        _ui.update { it.copy(statusBanner = "已提交一次 WorkManager 后台签到任务，完成后将更新日志与通知") }
    }

    fun triggerAutoShare(articleId: String? = null) {
        viewModelScope.launch {
            _ui.update { it.copy(isTaskRunning = true, errorMessage = null) }
            try {
                val res = api.performAutoShare(articleId)
                val data = api.collectDashboard()
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isTaskRunning = false,
                        dashboard = data,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        statusBanner = res.message,
                    )
                }
            } catch (t: Throwable) {
                if (handleUaaSessionExpired(t)) return@launch
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isTaskRunning = false,
                        signLogs = latestSess.signLogs,
                        errorMessage = t.message ?: "自动分享失败",
                    )
                }
            }
        }
    }

    fun triggerAutoComment(commentText: String, articleId: String? = null) {
        viewModelScope.launch {
            _ui.update { it.copy(isTaskRunning = true, errorMessage = null) }
            try {
                val res = api.performAutoComment(commentText, articleId)
                val data = api.collectDashboard()
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isTaskRunning = false,
                        dashboard = data,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        statusBanner = res.message,
                    )
                }
            } catch (t: Throwable) {
                if (handleUaaSessionExpired(t)) return@launch
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isTaskRunning = false,
                        signLogs = latestSess.signLogs,
                        errorMessage = t.message ?: "自动评论失败",
                    )
                }
            }
        }
    }

    fun triggerPartnerClockIn(hbId: String? = null, content: String = "环境不错，领克车主到店打卡体验很好！") {
        viewModelScope.launch {
            _ui.update { it.copy(isTaskRunning = true, errorMessage = null) }
            try {
                val res = api.performPartnerClockIn(targetHbId = hbId, content = content)
                if (res.needGeetest) {
                    val cfg = api.getGeetestConfig()
                    _ui.update {
                        it.copy(
                            isTaskRunning = false,
                            geetestPurpose = GeetestPurpose.PARTNER_CLOCKIN,
                            activeGeetestConfig = cfg,
                            pendingClockInHbId = res.resolvedTargetId,
                            pendingClockInContent = content,
                            pendingClockInEventLinkId = res.eventLinkId,
                            statusBanner = res.message,
                        )
                    }
                    return@launch
                }
                val data = api.collectDashboard()
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isTaskRunning = false,
                        dashboard = data,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        statusBanner = if (res.success) res.message else null,
                        errorMessage = if (res.success) null else res.message,
                    )
                }
            } catch (t: Throwable) {
                if (handleUaaSessionExpired(t)) return@launch
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isTaskRunning = false,
                        signLogs = latestSess.signLogs,
                        errorMessage = t.message ?: "领地伙伴打卡失败",
                    )
                }
            }
        }
    }

    fun scanCenterCoupons() {
        viewModelScope.launch {
            _ui.update { it.copy(isCouponRunning = true, errorMessage = null) }
            try {
                val items = api.fetchAllCenterCoupons()
                val freeCount = items.count { it.couponGetType == 1 && it.isFreeClaimable }
                val paidCount = items.count { it.isPaidPoints }
                _ui.update {
                    it.copy(
                        isCouponRunning = false,
                        centerCoupons = items,
                        statusBanner = "已扫描 ${items.size} 张在架优惠券：免费可领 $freeCount 张，积分兑换 $paidCount 张",
                    )
                }
            } catch (t: Throwable) {
                if (handleUaaSessionExpired(t)) return@launch
                _ui.update {
                    it.copy(
                        isCouponRunning = false,
                        errorMessage = t.message ?: "扫描领券中心失败",
                    )
                }
            }
        }
    }

    fun pullAllFreeCoupons() {
        viewModelScope.launch {
            _ui.update { it.copy(isCouponRunning = true, errorMessage = null) }
            try {
                val summary = api.pullAllFreeCoupons()
                val refreshedItems = api.fetchAllCenterCoupons()
                val data = api.collectDashboard()
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isCouponRunning = false,
                        centerCoupons = refreshedItems,
                        dashboard = data,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        statusBanner = if (summary.failedCount == 0 || summary.claimedCount > 0) summary.message else null,
                        errorMessage = if (summary.failedCount > 0 && summary.claimedCount == 0) summary.message else null,
                    )
                }
            } catch (t: Throwable) {
                if (handleUaaSessionExpired(t)) return@launch
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isCouponRunning = false,
                        signLogs = latestSess.signLogs,
                        errorMessage = t.message ?: "一键拉取优惠券失败",
                    )
                }
            }
        }
    }

    fun saveCloudConfig(
        repo: String,
        pat: String,
        secretName: String,
        workflowFile: String,
        apiBaseUrl: String,
        syncPat: Boolean,
        autoSyncOnLogin: Boolean,
        pollEnabled: Boolean,
    ) {
        val updated = store.load().copy(
            githubRepo = GitHubSecretsClient.normalizeRepo(repo),
            githubPat = pat.trim(),
            githubSecretName = secretName.trim().ifBlank { "LYNKCO_SESSION" },
            githubWorkflowFile = workflowFile.trim().ifBlank { "daily_checkin.yml" },
            githubApiBaseUrl = apiBaseUrl.trim().ifBlank { "https://api.github.com" },
            githubSyncPat = syncPat,
            githubAutoSyncOnLogin = autoSyncOnLogin,
            githubPollEnabled = pollEnabled,
        )
        store.save(updated)
        GitHubRunMonitorWorker.schedule(
            getApplication(),
            updated.githubPollEnabled && updated.githubRepo.isNotBlank() && updated.githubPat.isNotBlank(),
        )
        _ui.update {
            it.copy(
                session = updated,
                githubSyncBanner = "云端配置已加密保存",
                errorMessage = null,
            )
        }
    }

    fun saveTimerStrategy(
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
    ) {
        val updated = store.load().copy(
            autoSignEnabled = localEnabled,
            autoSignHour = localHour.coerceIn(0, 23),
            autoSignMinute = localMinute.coerceIn(0, 59),
            githubPrimaryHour = cloudPrimaryHour.coerceIn(0, 23),
            githubPrimaryMinute = cloudPrimaryMinute.coerceIn(0, 59),
            githubBackupEnabled = cloudBackupEnabled,
            githubBackupHour = cloudBackupHour.coerceIn(0, 23),
            githubBackupMinute = cloudBackupMinute.coerceIn(0, 59),
            autoCommentEnabled = autoCommentEnabled,
            autoCommentLines = autoCommentLines.trim(),
        )
        store.save(updated)
        AutoSignWorker.schedule(getApplication(), updated.autoSignEnabled, updated.autoSignHour, updated.autoSignMinute)
        _ui.update {
            it.copy(
                session = updated,
                statusBanner = "定时策略已保存",
                errorMessage = null,
            )
        }
    }

    fun savePushConfig(
        notifyChannel: String,
        notifyTarget: String,
        notifyExtra: String,
    ) {
        val updated = store.load().copy(
            notifyChannel = notifyChannel.trim().ifBlank { "NONE" },
            notifyTarget = notifyTarget.trim(),
            notifyExtra = notifyExtra.trim(),
        )
        store.save(updated)
        _ui.update {
            it.copy(
                session = updated,
                statusBanner = "结果推送配置已保存",
                errorMessage = null,
            )
        }
    }

    fun saveGitHubConfig(draft: GitHubConfigDraft) {
        val updated = store.load().copy(
            githubRepo = GitHubSecretsClient.normalizeRepo(draft.repo),
            githubPat = draft.pat.trim(),
            githubSecretName = draft.secretName.trim().ifBlank { "LYNKCO_SESSION" },
            githubSyncPat = draft.syncPat,
            githubAutoSyncOnLogin = draft.autoSyncOnLogin,
            githubApiBaseUrl = draft.apiBaseUrl.trim().ifBlank { "https://api.github.com" },
            githubWorkflowFile = draft.workflowFile.trim().ifBlank { "daily_checkin.yml" },
            notifyChannel = draft.notifyChannel.trim().ifBlank { "NONE" },
            notifyTarget = draft.notifyTarget.trim(),
            notifyExtra = draft.notifyExtra.trim(),
            githubPollEnabled = draft.pollEnabled,
            githubPrimaryHour = draft.primaryHour.coerceIn(0, 23),
            githubPrimaryMinute = draft.primaryMinute.coerceIn(0, 59),
            githubBackupEnabled = draft.backupEnabled,
            githubBackupHour = draft.backupHour.coerceIn(0, 23),
            githubBackupMinute = draft.backupMinute.coerceIn(0, 59),
        )
        store.save(updated)
        GitHubRunMonitorWorker.schedule(
            getApplication(),
            updated.githubPollEnabled && updated.githubRepo.isNotBlank() && updated.githubPat.isNotBlank(),
        )
        _ui.update {
            it.copy(
                session = updated,
                githubSyncBanner = "GitHub 同步与推送配置已加密保存",
                errorMessage = null,
            )
        }
    }

    fun deployGitHubTemplate() {
        viewModelScope.launch {
            _ui.update { it.copy(isGitHubSyncing = true, githubSyncBanner = "正在将云端签到脚本与 Workflow 一键部署到仓库...", errorMessage = null) }
            try {
                val sess = store.load()
                val res = githubClient.deployTemplateFiles(getApplication(), sess)
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isGitHubSyncing = false,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        githubSyncBanner = res.message,
                        statusBanner = if (res.success) res.message else it.statusBanner,
                        errorMessage = if (res.success) null else res.message,
                    )
                }
            } catch (t: Throwable) {
                val latestSess = store.load()
                val msg = t.message ?: "部署云端脚本失败"
                _ui.update {
                    it.copy(
                        isGitHubSyncing = false,
                        signLogs = latestSess.signLogs,
                        githubSyncBanner = "部署失败：$msg",
                        errorMessage = msg,
                    )
                }
            }
        }
    }

    fun checkLatestGitHubRun() {
        viewModelScope.launch {
            _ui.update { it.copy(isGitHubSyncing = true, githubSyncBanner = "正在检查 GitHub Actions 最新运行状态...", errorMessage = null) }
            try {
                val summary = GitHubRunMonitorWorker.checkAndNotify(
                    context = getApplication(),
                    store = store,
                    forceNotify = true,
                )
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isGitHubSyncing = false,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        githubSyncBanner = summary,
                        errorMessage = null,
                    )
                }
            } catch (t: Throwable) {
                val msg = t.message ?: "查询云端状态失败"
                _ui.update {
                    it.copy(
                        isGitHubSyncing = false,
                        githubSyncBanner = "查询失败：$msg",
                        errorMessage = msg,
                    )
                }
            }
        }
    }

    fun syncSessionToGitHub() {
        viewModelScope.launch {
            _ui.update { it.copy(isGitHubSyncing = true, githubSyncBanner = "正在加密上传会话至 GitHub Secrets...", errorMessage = null) }
            try {
                val sess = store.load()
                val res = githubClient.syncSessionToGitHub(sess)
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isGitHubSyncing = false,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        githubSyncBanner = res.message,
                        statusBanner = if (res.success) res.message else it.statusBanner,
                        errorMessage = if (res.success) null else res.message,
                    )
                }
            } catch (t: Throwable) {
                val latestSess = store.load()
                val msg = t.message ?: "同步到 GitHub 失败"
                _ui.update {
                    it.copy(
                        isGitHubSyncing = false,
                        signLogs = latestSess.signLogs,
                        githubSyncBanner = "同步失败：$msg",
                        errorMessage = msg,
                    )
                }
            }
        }
    }

    fun triggerGitHubWorkflow() {
        viewModelScope.launch {
            _ui.update { it.copy(isGitHubSyncing = true, githubSyncBanner = "正在远程触发 GitHub Actions...", errorMessage = null) }
            try {
                val sess = store.load()
                val res = githubClient.triggerWorkflowDispatch(sess)
                val latestSess = store.load()
                _ui.update {
                    it.copy(
                        isGitHubSyncing = false,
                        session = latestSess,
                        signLogs = latestSess.signLogs,
                        githubSyncBanner = res.message,
                        statusBanner = if (res.success) res.message else it.statusBanner,
                        errorMessage = if (res.success) null else res.message,
                    )
                }
            } catch (t: Throwable) {
                val latestSess = store.load()
                val msg = t.message ?: "触发 GitHub Action 失败"
                _ui.update {
                    it.copy(
                        isGitHubSyncing = false,
                        signLogs = latestSess.signLogs,
                        githubSyncBanner = "触发失败：$msg",
                        errorMessage = msg,
                    )
                }
            }
        }
    }

    private fun maybeAutoSyncGitHubAfterLogin() {
        val sess = store.load()
        if (sess.githubAutoSyncOnLogin && sess.githubRepo.isNotBlank() && sess.githubPat.isNotBlank()) {
            syncSessionToGitHub()
        }
    }

    fun checkAppUpdate(manual: Boolean) {
        if (_ui.value.isCheckingUpdate) return
        viewModelScope.launch {
            _ui.update {
                it.copy(
                    isCheckingUpdate = true,
                    updateErrorMessage = null,
                    updateStatusBanner = if (manual) "正在获取最新 GitHub Release..." else it.updateStatusBanner,
                )
            }
            try {
                val sess = store.load()
                val res = updateClient.checkLatestRelease(
                    repo = BuildConfig.UPDATE_REPO,
                    currentVersionName = BuildConfig.VERSION_NAME,
                    mirrorPrefix = sess.updateMirrorPrefix,
                )
                val updatedSess = store.load().copy(lastUpdateCheckMs = System.currentTimeMillis())
                store.save(updatedSess)

                val release = res.latestRelease
                if (res.hasUpdate && release != null) {
                    val shouldPop = manual || !release.tagName.equals(updatedSess.ignoredUpdateTag, ignoreCase = true)
                    _ui.update {
                        it.copy(
                            isCheckingUpdate = false,
                            session = updatedSess,
                            availableUpdate = release,
                            latestReleaseChecked = release,
                            showUpdateSheet = shouldPop,
                            updateStatusBanner = res.message,
                            updateErrorMessage = null,
                        )
                    }
                } else {
                    _ui.update {
                        it.copy(
                            isCheckingUpdate = false,
                            session = updatedSess,
                            availableUpdate = null,
                            latestReleaseChecked = release,
                            updateStatusBanner = if (manual) res.message else it.updateStatusBanner,
                            updateErrorMessage = null,
                        )
                    }
                }
            } catch (t: Throwable) {
                _ui.update {
                    it.copy(
                        isCheckingUpdate = false,
                        updateStatusBanner = if (manual) null else it.updateStatusBanner,
                        updateErrorMessage = if (manual) "检查更新失败：${t.message ?: "网络连接异常"}" else it.updateErrorMessage,
                    )
                }
            }
        }
    }

    fun openUpdateSheet() {
        if (_ui.value.availableUpdate != null) {
            _ui.update { it.copy(showUpdateSheet = true, updateErrorMessage = null) }
        }
    }

    fun dismissUpdateSheet() {
        _ui.update { it.copy(showUpdateSheet = false) }
    }

    fun ignoreCurrentUpdate() {
        val tag = _ui.value.availableUpdate?.tagName ?: return
        val updated = store.load().copy(ignoredUpdateTag = tag)
        store.save(updated)
        _ui.update {
            it.copy(
                session = updated,
                showUpdateSheet = false,
                updateStatusBanner = "已忽略 $tag（仍可在设置 → 关于中手动升级）",
            )
        }
    }

    fun startDownloadAndInstallUpdate() {
        val release = _ui.value.availableUpdate ?: return
        if (_ui.value.isDownloadingUpdate) return

        val existingPath = _ui.value.downloadedApkPath
        if (!existingPath.isNullOrBlank()) {
            val existingFile = File(existingPath)
            if (existingFile.isFile && existingFile.length() > 0L) {
                val expectedSha = release.expectedSha256
                val hashOk = expectedSha.isBlank() ||
                    runCatching { AppUpdateClient.sha256File(existingFile).equals(expectedSha, ignoreCase = true) }
                        .getOrDefault(false)
                if (hashOk) {
                    installOrRequestPermission(existingFile)
                    return
                } else {
                    existingFile.delete()
                }
            }
        }

        updateDownloadJob?.cancel()
        updateDownloadJob = viewModelScope.launch {
            _ui.update {
                it.copy(
                    isDownloadingUpdate = true,
                    updateDownloadedBytes = 0L,
                    updateTotalBytes = release.apkSizeBytes,
                    updateErrorMessage = null,
                    updateStatusBanner = "正在下载 ${release.apkName}...",
                    downloadedApkPath = null,
                    awaitingInstallPermission = false,
                )
            }
            try {
                val sess = store.load()
                val apkFile = updateClient.downloadApk(
                    context = getApplication(),
                    release = release,
                    mirrorPrefix = sess.updateMirrorPrefix,
                ) { downloaded, total ->
                    _ui.update {
                        it.copy(
                            updateDownloadedBytes = downloaded,
                            updateTotalBytes = total,
                        )
                    }
                }
                _ui.update {
                    it.copy(
                        isDownloadingUpdate = false,
                        downloadedApkPath = apkFile.absolutePath,
                        updateStatusBanner = "下载完成并通过完整性校验，正在拉起安装...",
                        updateErrorMessage = null,
                    )
                }
                installOrRequestPermission(apkFile)
            } catch (_: CancellationException) {
                _ui.update {
                    it.copy(
                        isDownloadingUpdate = false,
                        updateDownloadedBytes = 0L,
                        updateStatusBanner = "已取消下载",
                    )
                }
            } catch (t: Throwable) {
                _ui.update {
                    it.copy(
                        isDownloadingUpdate = false,
                        updateErrorMessage = t.message ?: "下载安装包失败，请重试或改用浏览器下载",
                    )
                }
            }
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
    }

    fun onHostActivityResumed() {
        // 后台任务检测到 UAA 失效时会清除本地凭据，回到前台时同步退到登录界面
        if (_ui.value.isLoggedIn && store.load().uaaToken.isBlank()) {
            resetToLogin("UAA 登录配置已失效，请重新登录")
        }
        if (!_ui.value.awaitingInstallPermission) return
        val path = _ui.value.downloadedApkPath ?: return
        val file = File(path)
        if (file.isFile && ApkInstaller.canRequestPackageInstalls(getApplication())) {
            installOrRequestPermission(file)
        }
    }

    fun openReleasePageInBrowser() {
        val url = _ui.value.availableUpdate?.htmlUrl?.ifBlank { null }
            ?: _ui.value.latestReleaseChecked?.htmlUrl?.ifBlank { null }
            ?: "https://github.com/${BuildConfig.UPDATE_REPO}/releases/latest"
        ApkInstaller.openReleasePageInBrowser(getApplication(), url).onFailure { err ->
            _ui.update { it.copy(updateErrorMessage = "无法打开浏览器：${err.message}") }
        }
    }

    fun saveUpdateSettings(autoCheck: Boolean, mirrorPrefix: String) {
        val updated = store.load().copy(
            autoCheckUpdate = autoCheck,
            updateMirrorPrefix = mirrorPrefix.trim(),
        )
        store.save(updated)
        _ui.update {
            it.copy(
                session = updated,
                updateStatusBanner = "更新设置已保存",
                updateErrorMessage = null,
            )
        }
    }

    private fun installOrRequestPermission(apkFile: File) {
        val app = getApplication<Application>()
        if (!ApkInstaller.canRequestPackageInstalls(app)) {
            _ui.update {
                it.copy(
                    awaitingInstallPermission = true,
                    updateStatusBanner = "请先授予“允许安装未知应用”权限，返回后将自动继续安装",
                    updateErrorMessage = null,
                )
            }
            ApkInstaller.openUnknownAppSourcesSettings(app).onFailure { err ->
                _ui.update { it.copy(updateErrorMessage = "无法跳转系统授权页：${err.message}") }
            }
            return
        }

        _ui.update { it.copy(awaitingInstallPermission = false) }
        ApkInstaller.launchInstallApk(app, apkFile).fold(
            onSuccess = {
                _ui.update {
                    it.copy(
                        updateStatusBanner = "已调起系统安装器，请按提示完成升级",
                        updateErrorMessage = null,
                    )
                }
            },
            onFailure = { err ->
                _ui.update {
                    it.copy(updateErrorMessage = "调起系统安装器失败：${err.message}")
                }
            },
        )
    }

    private fun handleUaaSessionExpired(t: Throwable): Boolean {
        if (t !is UaaSessionExpiredException) return false
        resetToLogin(t.message ?: "UAA 登录配置已失效，请重新登录")
        return true
    }

    private fun resetToLogin(message: String?) {
        store.clearAuthTokens()
        AutoSignWorker.schedule(getApplication(), false, 8, 30)
        val cleared = store.load()
        _ui.update {
            MainUiState(
                isLoggedIn = false,
                session = cleared,
                signLogs = cleared.signLogs,
                availableUpdate = it.availableUpdate,
                latestReleaseChecked = it.latestReleaseChecked,
                downloadedApkPath = it.downloadedApkPath,
                errorMessage = message,
            )
        }
    }

    fun logout() {
        resetToLogin(null)
    }

    companion object {
        private const val AUTO_UPDATE_INTERVAL_MS = 6L * 60L * 60L * 1000L
    }
}
