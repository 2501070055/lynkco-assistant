package com.lynkco.assistant.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lynkco.assistant.data.SessionStore
import com.lynkco.assistant.data.SignAttemptLog
import com.lynkco.assistant.network.ApiException
import com.lynkco.assistant.network.LynkCoApiClient
import com.lynkco.assistant.network.UaaSessionExpiredException
import com.lynkco.assistant.util.Notifier
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

class AutoSignWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = SessionStore(applicationContext)
        val session = store.load()
        if (!session.autoSignEnabled) {
            return Result.success()
        }
        if (session.uaaToken.isBlank()) {
            return Result.success()
        }

        val api = LynkCoApiClient(store)
        return try {
            val res = api.performAutoSignIn("定时后台任务")
            val latestSession = store.load()
            val todayStr = LocalDate.now().toString()
            val commentNote = if (latestSession.autoCommentEnabled && latestSession.lastAutoCommentDate != todayStr) {
                runCatching { api.performAutoComment("") }
                    .getOrNull()
                    ?.let { if (it.success) " · 已自动发评" else "" }
                    .orEmpty()
            } else {
                ""
            }
            if (res.signedNow) {
                Notifier.notifySignEvent(
                    applicationContext,
                    "领克每日签到成功",
                    "${res.message} ${res.rewardSummary}$commentNote".trim(),
                )
            } else if (!res.alreadySigned) {
                Notifier.notifySignEvent(
                    applicationContext,
                    "领克自动签到失败",
                    res.message,
                )
            } else if (commentNote.isNotBlank()) {
                Notifier.notifySignEvent(
                    applicationContext,
                    "领克自动评论完成",
                    "已从探索文章列表随机选文并发表评论",
                )
            }
            Result.success()
        } catch (e: ApiException) {
            val nowStr = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            store.appendLog(
                SignAttemptLog(
                    timestamp = nowStr,
                    action = "定时后台任务",
                    endpoint = "-",
                    success = false,
                    message = e.message ?: "API 异常",
                ),
            )
            if (e is UaaSessionExpiredException || e.apiCode == "UAA_SESSION_EXPIRED" ||
                e.httpCode == 401 || e.apiCode == "NO_TOKEN" || e.message?.contains("过期") == true
            ) {
                // 清除失效凭据，用户下次打开 App 将直接进入登录界面
                store.clearAuthTokens()
                Notifier.notifySignEvent(
                    applicationContext,
                    "领克登录已失效",
                    e.message ?: "请打开 App 重新登录以继续自动签到",
                    id = 1002,
                )
                Result.failure()
            } else {
                Result.retry()
            }
        } catch (t: Throwable) {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_PERIODIC_NAME = "lynkco_daily_auto_sign"

        fun schedule(context: Context, enabled: Boolean, hour: Int, minute: Int) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(UNIQUE_PERIODIC_NAME)
                return
            }

            val now = LocalDateTime.now()
            var nextRun = now.withHour(hour.coerceIn(0, 23))
                .withMinute(minute.coerceIn(0, 59))
                .withSecond(0)
                .withNano(0)
            if (!nextRun.isAfter(now)) {
                nextRun = nextRun.plusDays(1)
            }
            val initialDelayMinutes = Duration.between(now, nextRun).toMinutes().coerceAtLeast(1)

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<AutoSignWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(initialDelayMinutes, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            wm.enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        fun runImmediateOnce(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<AutoSignWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueue(req)
        }
    }
}
