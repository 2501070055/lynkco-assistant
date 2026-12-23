package com.lynkco.assistant.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lynkco.assistant.data.SessionStore
import com.lynkco.assistant.data.SignAttemptLog
import com.lynkco.assistant.network.GitHubSecretsClient
import com.lynkco.assistant.util.Notifier
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

class GitHubRunMonitorWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = SessionStore(applicationContext)
        val session = store.load()
        if (!session.githubPollEnabled || session.githubRepo.isBlank() || session.githubPat.isBlank()) {
            return Result.success()
        }

        return try {
            checkAndNotify(applicationContext, store, forceNotify = false)
            Result.success()
        } catch (_: Throwable) {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_MONITOR_NAME = "lynkco_github_actions_monitor"
        private val LOCAL_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(UNIQUE_MONITOR_NAME)
                return
            }

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val req = PeriodicWorkRequestBuilder<GitHubRunMonitorWorker>(30, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            wm.enqueueUniquePeriodicWork(
                UNIQUE_MONITOR_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                req,
            )
        }

        suspend fun checkAndNotify(
            context: Context,
            store: SessionStore,
            forceNotify: Boolean,
        ): String {
            val session = store.load()
            val repo = GitHubSecretsClient.normalizeRepo(session.githubRepo)
            if (repo.isBlank() || session.githubPat.isBlank()) {
                return "请先保存 GitHub 仓库与 PAT 配置"
            }
            val client = GitHubSecretsClient(store)
            val run = client.fetchLatestWorkflowRun(session)
                ?: return "暂未查询到 $repo 的 Actions 运行记录（请先部署脚本并触发一次运行）"

            val localTime = formatIsoToLocal(run.updatedAt)
            val isCompleted = run.status.equals("completed", ignoreCase = true)
            val isSuccess = run.conclusion.equals("success", ignoreCase = true)
            val isNewRun = run.runId > 0L && run.runId != session.lastNotifiedRunId

            val summary = when {
                !isCompleted -> "云端任务运行中：${run.name} (#${run.runId}) · 状态 ${run.status} · $localTime"
                isSuccess -> "云端任务执行成功：${run.name} (#${run.runId}) · $localTime"
                else -> "云端任务异常 (${run.conclusion})：${run.name} (#${run.runId}) · $localTime（若为登录态失效请点击一键同步）"
            }

            if (isCompleted && (isNewRun || forceNotify)) {
                val updated = store.load().copy(lastNotifiedRunId = run.runId)
                store.save(updated)
                store.appendLog(
                    SignAttemptLog(
                        timestamp = LocalDateTime.now().format(LOCAL_FMT),
                        action = "云端运行回执",
                        endpoint = "/repos/$repo/actions/runs/${run.runId}",
                        success = isSuccess,
                        message = summary,
                    ),
                )
                Notifier.notifySignEvent(
                    context = context,
                    title = if (isSuccess) "领克云端自动任务成功" else "领克云端自动任务异常",
                    content = "$summary\n仓库：$repo",
                    id = 1003,
                )
            }
            return summary
        }

        private fun formatIsoToLocal(isoStr: String): String {
            if (isoStr.isBlank()) return "-"
            return runCatching {
                Instant.parse(isoStr)
                    .atZone(ZoneId.systemDefault())
                    .format(LOCAL_FMT)
            }.getOrDefault(isoStr)
        }
    }
}
