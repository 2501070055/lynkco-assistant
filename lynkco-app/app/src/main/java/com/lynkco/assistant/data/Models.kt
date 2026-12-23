package com.lynkco.assistant.data

data class LynkCoSession(
    val uaaToken: String = "",
    val uaaRefreshToken: String = "",
    val uaaExpireAt: Long = 0L,
    val uaaRefreshExpireAt: Long = 0L,
    val uaaDeviceId: String = "",
    val accountId: String = "",
    val gricAccessToken: String = "",
    val gricRefreshToken: String = "",
    val gricExpireAt: Long = 0L,
    val gricDeviceId: String = "",
    val gricUserId: String = "",
    val autoSignEnabled: Boolean = true,
    val autoSignHour: Int = 8,
    val autoSignMinute: Int = 30,
    val lastAutoSignDate: String = "",
    val signLogs: List<SignAttemptLog> = emptyList(),
    val githubRepo: String = "",
    val githubPat: String = "",
    val githubSecretName: String = "LYNKCO_SESSION",
    val githubSyncPat: Boolean = true,
    val githubAutoSyncOnLogin: Boolean = false,
    val githubApiBaseUrl: String = "https://api.github.com",
    val githubWorkflowFile: String = "daily_checkin.yml",
    val lastGitHubSyncTime: String = "",
    val notifyChannel: String = "NONE",
    val notifyTarget: String = "",
    val notifyExtra: String = "",
    val githubPollEnabled: Boolean = true,
    val lastNotifiedRunId: Long = 0L,
    val githubPrimaryHour: Int = DEFAULT_CLOUD_PRIMARY_HOUR,
    val githubPrimaryMinute: Int = DEFAULT_CLOUD_PRIMARY_MINUTE,
    val githubBackupEnabled: Boolean = true,
    val githubBackupHour: Int = DEFAULT_CLOUD_BACKUP_HOUR,
    val githubBackupMinute: Int = DEFAULT_CLOUD_BACKUP_MINUTE,
    val autoCheckUpdate: Boolean = true,
    val lastUpdateCheckMs: Long = 0L,
    val ignoredUpdateTag: String = "",
    val updateMirrorPrefix: String = "",
    val autoCommentEnabled: Boolean = false,
    val autoCommentLines: String = "",
    val lastAutoCommentDate: String = "",
) {
    companion object {
        // 默认避开 GitHub Actions 高峰时段（UTC 00:xx / 12:xx，即北京时间 08:xx / 20:xx）及整 5 分钟刻度
        const val DEFAULT_CLOUD_PRIMARY_HOUR = 9
        const val DEFAULT_CLOUD_PRIMARY_MINUTE = 17
        const val DEFAULT_CLOUD_BACKUP_HOUR = 21
        const val DEFAULT_CLOUD_BACKUP_MINUTE = 23
    }
}

enum class NotifyChannelType(
    val code: String,
    val label: String,
    val primarySecret: String,
    val extraSecret: String?,
    val targetLabel: String,
    val targetHint: String,
    val extraLabel: String? = null,
    val extraHint: String? = null,
) {
    NONE("NONE", "不启用", "", null, "", ""),
    PUSHPLUS(
        "PUSHPLUS",
        "PushPlus (微信)",
        "PUSHPLUS_TOKEN",
        null,
        "PushPlus Token",
        "在 pushplus.plus 微信扫码获取 Token",
    ),
    SERVERCHAN(
        "SERVERCHAN",
        "Server酱 (微信)",
        "SERVERCHAN_SENDKEY",
        null,
        "Server酱 SendKey",
        "SCT...",
    ),
    WECOM(
        "WECOM",
        "企业微信机器人",
        "WECOM_WEBHOOK",
        null,
        "企业微信 Webhook URL",
        "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=...",
    ),
    FEISHU(
        "FEISHU",
        "飞书机器人",
        "FEISHU_WEBHOOK",
        null,
        "飞书 Webhook URL",
        "https://open.feishu.cn/open-apis/bot/v2/hook/...",
    ),
    DINGTALK(
        "DINGTALK",
        "钉钉机器人",
        "DINGTALK_WEBHOOK",
        null,
        "钉钉 Webhook URL",
        "https://oapi.dingtalk.com/robot/send?access_token=...",
    ),
    NTFY(
        "NTFY",
        "ntfy (安卓/跨平台)",
        "NTFY_URL",
        "NTFY_TOKEN",
        "ntfy 订阅主题 URL",
        "https://ntfy.sh/你的随机主题名",
        extraLabel = "ntfy Token（公共免费主题可留空）",
        extraHint = "tk_...",
    ),
    TELEGRAM(
        "TELEGRAM",
        "Telegram Bot",
        "TG_BOT_TOKEN",
        "TG_CHAT_ID",
        "Telegram Bot Token",
        "123456:ABC-DEF...",
        extraLabel = "Telegram Chat ID",
        extraHint = "例如 123456789",
    ),
    BARK(
        "BARK",
        "Bark (iOS)",
        "BARK_URL",
        null,
        "Bark 推送地址",
        "https://api.day.app/你的Key",
    );

    companion object {
        fun fromCode(code: String): NotifyChannelType =
            entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) } ?: NONE
    }
}

data class GitHubSyncResult(
    val success: Boolean,
    val message: String,
    val syncedSecrets: List<String> = emptyList(),
)

data class GitHubWorkflowRunInfo(
    val runId: Long,
    val name: String,
    val status: String,
    val conclusion: String,
    val updatedAt: String,
    val htmlUrl: String,
)

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val publishedAt: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256AssetUrl: String = "",
    val expectedSha256: String = "",
)

data class GitHubConfigDraft(
    val repo: String,
    val pat: String,
    val secretName: String,
    val syncPat: Boolean,
    val autoSyncOnLogin: Boolean,
    val apiBaseUrl: String,
    val workflowFile: String,
    val notifyChannel: String,
    val notifyTarget: String,
    val notifyExtra: String,
    val pollEnabled: Boolean,
    val primaryHour: Int,
    val primaryMinute: Int,
    val backupEnabled: Boolean,
    val backupHour: Int,
    val backupMinute: Int,
)

data class GeetestConfig(
    val captchaId: String,
    val apiServer: String,
    val staticServer: String,
    val resourcePath: String,
)

data class GeetestResult(
    val lotNumber: String,
    val passToken: String,
    val genTime: String,
    val captchaOutput: String,
)

data class UserProfile(
    val id: String,
    val displayName: String,
    val mobile: String,
    val avatarUrl: String,
    val isCarOwner: Boolean,
    val levelName: String,
    // 官方「能量体」与「成长值」共用该字段（all/count.growth == energy/my/growth.accountLevelVo.growth）
    val growth: Int,
    val pointBalance: String,
    // Co 积分累计获得（/app/energy/myEnergy.incomePoint，注意该接口返回的是 Co 积分而非能量体）
    val pointIncome: String,
    val couponCount: String,
    val medalCount: Int,
    // 即将过期 Co 积分（/app/energy/expire）
    val expirePoint: String,
    val expireDate: String,
)

data class SignDayStatus(
    val date: String,
    val signStatus: Int,
) {
    val isSigned: Boolean get() = signStatus == 1
}

data class ContinueSignInfo(
    val continueDays: Int,
    val signCardNumber: Int,
)

data class SignTaskItem(
    val taskName: String,
    val taskProcess: String,
    val rewardContent: List<String>,
)

data class AccountTaskItem(
    val collectionType: String,
    val catalogueName: String,
    val taskId: Int,
    val taskName: String,
    val taskStatus: Int,
    val rewardText: String,
    val taskExplain: String,
) {
    val isDone: Boolean get() = taskStatus == 1
}

data class ExploreArticleItem(
    val id: String,
    val title: String,
    val author: String = "",
    val authorId: String = "",
    val coverImage: String = "",
)

data class TaskActionResult(
    val success: Boolean,
    val endpointUsed: String,
    val message: String,
    val needGeetest: Boolean = false,
    val eventLinkId: String = "",
    val resolvedTargetId: String = "",
)

data class CouponCenterItem(
    val id: Long,
    val couponCode: String,
    val name: String,
    val typeName: String,
    val interestsDesc: String,
    val couponGetType: Int,
    val integralNumber: Int,
    val remainCount: Int,
    val buttonText: String,
    val buttonEnabled: Boolean,
    val alreadyGot: Boolean,
    val flagOfGet: Boolean,
    val realReceFlag: Boolean,
) {
    val isPaidPoints: Boolean get() = couponGetType == 2 || integralNumber > 0
    val isFreeClaimable: Boolean
        get() = !isPaidPoints && !alreadyGot &&
            ((buttonEnabled && buttonText == "立即领取") || (flagOfGet && remainCount > 0 && realReceFlag))
}

data class CouponPullSummary(
    val scannedTotal: Int,
    val freeEligibleCount: Int,
    val claimedCount: Int,
    val failedCount: Int,
    val skippedPaidCount: Int,
    val message: String,
)

data class SignAttemptLog(
    val timestamp: String,
    val action: String,
    val endpoint: String,
    val success: Boolean,
    val message: String,
)

data class SignExecutionResult(
    val alreadySigned: Boolean,
    val signedNow: Boolean,
    val endpointUsed: String,
    val message: String,
    val rewardSummary: String = "",
)

data class VehicleInfo(
    val vin: String,
    val plateNo: String,
    val nickName: String,
    val modelName: String,
    val seriesName: String,
    val seriesCode: String,
    val tspHost: String,
    val tspPlatform: Int,
    val colorName: String,
    val skuImg: String,
    val tboxId: String = "",
    val iccid: String = "",
)

data class VehicleStatus(
    val updateTimeMs: Long,
    val fuelLevelPct: String,
    val distanceToEmptyKm: String,
    val odometerKm: String,
    val aveFuelConsumption: String,
    val batteryVoltage: String,
    val engineStatus: String,
    val interiorTemp: String,
    val tyreDriver: String,
    val tyrePassenger: String,
    val tyreDriverRear: String,
    val tyrePassengerRear: String,
    val doorLockAllClosed: Boolean,
    val parkBrakeOn: Boolean,
    val latitude: Double?,
    val longitude: Double?,
    val alarmsUnread: Int,
    val remindsUnread: Int,
    val totalUnread: Int,
)

data class DashboardData(
    val refreshedAt: String,
    val profile: UserProfile,
    val signToday: SignDayStatus,
    val continueInfo: ContinueSignInfo,
    val tasks: List<SignTaskItem>,
    val accountTasks: List<AccountTaskItem> = emptyList(),
    val monthCalendar: Map<String, Int>,
    val vehicles: List<Pair<VehicleInfo, VehicleStatus?>>,
    val gricError: String? = null,
)
