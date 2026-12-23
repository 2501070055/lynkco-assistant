package com.lynkco.assistant.network

import android.content.Context
import com.lynkco.assistant.crypto.GitHubSealedBox
import com.lynkco.assistant.data.GitHubSyncResult
import com.lynkco.assistant.data.GitHubWorkflowRunInfo
import com.lynkco.assistant.data.LynkCoSession
import com.lynkco.assistant.data.NotifyChannelType
import com.lynkco.assistant.data.SessionStore
import com.lynkco.assistant.data.SignAttemptLog
import com.lynkco.assistant.ui.buildSessionJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.TimeUnit

class GitHubSecretsClient(
    private val sessionStore: SessionStore,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun syncSessionToGitHub(session: LynkCoSession): GitHubSyncResult = withContext(Dispatchers.IO) {
        val repo = normalizeRepo(session.githubRepo)
        val pat = session.githubPat.trim()
        val secretName = session.githubSecretName.trim().ifBlank { "LYNKCO_SESSION" }
        val apiBase = session.githubApiBaseUrl.trim().ifBlank { "https://api.github.com" }.trimEnd('/')

        if (repo.isBlank() || !repo.contains('/')) {
            return@withContext GitHubSyncResult(false, "请填写正确的 GitHub 仓库（格式：owner/repo）")
        }
        if (pat.isBlank()) {
            return@withContext GitHubSyncResult(false, "请先填写具备 Secrets 写权限的 GitHub PAT")
        }
        if (session.uaaToken.isBlank()) {
            return@withContext GitHubSyncResult(false, "当前账号尚未登录，暂无可发布的 UAA 会话")
        }

        val (pkCode, pkJson) = executeJson(
            method = "GET",
            url = "$apiBase/repos/$repo/actions/secrets/public-key",
            pat = pat,
        )
        val keyId = pkJson.optString("key_id")
        val pubKey = pkJson.optString("key")
        if (pkCode != 200 || keyId.isBlank() || pubKey.isBlank()) {
            val err = pkJson.optString("message", pkJson.toString())
            val msg = "获取仓库公钥失败 (HTTP $pkCode): $err（请确认仓库名正确且 PAT 具备 Secrets: Read and write 权限）"
            logResult("GitHub 同步", "/repos/$repo/actions/secrets/public-key", false, msg)
            return@withContext GitHubSyncResult(false, msg)
        }

        // 1. Push LYNKCO_SESSION (compact JSON)
        val compactSessionJson = JSONObject(buildSessionJson(session)).toString()
        val (sCode, sJson) = putEncryptedSecret(
            apiBase = apiBase,
            repo = repo,
            pat = pat,
            secretName = secretName,
            plainValue = compactSessionJson,
            keyId = keyId,
            pubKeyB64 = pubKey,
        )
        if (sCode !in 200..299) {
            val err = sJson.optString("message", sJson.toString())
            val msg = "写入 Secret `$secretName` 失败 (HTTP $sCode): $err"
            logResult("GitHub 同步", "/repos/$repo/actions/secrets/$secretName", false, msg)
            return@withContext GitHubSyncResult(false, msg)
        }

        val synced = mutableListOf(secretName)
        val warnings = mutableListOf<String>()

        // 2. Optionally push GH_PAT for cloud write-back
        if (session.githubSyncPat) {
            val (pCode, pJson) = putEncryptedSecret(
                apiBase = apiBase,
                repo = repo,
                pat = pat,
                secretName = "GH_PAT",
                plainValue = pat,
                keyId = keyId,
                pubKeyB64 = pubKey,
            )
            if (pCode in 200..299) {
                synced.add("GH_PAT")
            } else {
                warnings.add("GH_PAT 失败(HTTP $pCode:${pJson.optString("message")})")
            }
        }

        // 3. Optionally push configured third-party push notification secret(s)
        val notifySecrets = buildNotifySecrets(session)
        for ((nSecretName, nSecretVal) in notifySecrets) {
            val (nCode, nJson) = putEncryptedSecret(
                apiBase = apiBase,
                repo = repo,
                pat = pat,
                secretName = nSecretName,
                plainValue = nSecretVal,
                keyId = keyId,
                pubKeyB64 = pubKey,
            )
            if (nCode in 200..299) {
                synced.add(nSecretName)
            } else {
                warnings.add("$nSecretName 失败(HTTP $nCode:${nJson.optString("message")})")
            }
        }

        val now = nowStr()
        val updated = sessionStore.load().copy(lastGitHubSyncTime = now)
        sessionStore.save(updated)

        val warnSuffix = if (warnings.isEmpty()) "" else "（部分告警：${warnings.joinToString("；")}）"
        val msg = "已加密发布 ${synced.joinToString(" + ")} 到 $repo$warnSuffix"
        logResult("GitHub 同步", "/repos/$repo/actions/secrets/$secretName", true, msg)
        GitHubSyncResult(true, msg, synced)
    }

    /**
     * Deploy bundled cloud runner template files directly from Android assets to any empty or existing GitHub repo
     * via GitHub Contents API (`PUT /repos/{owner}/{repo}/contents/{path}`).
     */
    suspend fun deployTemplateFiles(context: Context, session: LynkCoSession): GitHubSyncResult = withContext(Dispatchers.IO) {
        val repo = normalizeRepo(session.githubRepo)
        val pat = session.githubPat.trim()
        val apiBase = session.githubApiBaseUrl.trim().ifBlank { "https://api.github.com" }.trimEnd('/')

        if (repo.isBlank() || !repo.contains('/')) {
            return@withContext GitHubSyncResult(false, "请先填写正确的 GitHub 仓库（格式：owner/repo）")
        }
        if (pat.isBlank()) {
            return@withContext GitHubSyncResult(false, "请先填写 GitHub PAT（部署代码需要 Contents + Workflows 写权限，或 Classic PAT 的 repo + workflow）")
        }

        val workflowName = session.githubWorkflowFile.trim().ifBlank { "daily_checkin.yml" }
        val fileSpecs = listOf(
            "github_template/README.md" to "README.md",
            "github_template/requirements.txt" to "requirements.txt",
            "github_template/runner.py" to "runner.py",
            "github_template/daily_checkin.yml" to ".github/workflows/$workflowName",
        )

        val deployed = mutableListOf<String>()
        for ((assetPath, repoPath) in fileSpecs) {
            val rawBytes = try {
                val orig = context.assets.open(assetPath).use { it.readBytes() }
                if (assetPath == "github_template/daily_checkin.yml") {
                    renderWorkflowYaml(String(orig, StandardCharsets.UTF_8), session)
                        .toByteArray(StandardCharsets.UTF_8)
                } else {
                    orig
                }
            } catch (t: Throwable) {
                val msg = "读取内置模板文件失败 ($assetPath): ${t.message}"
                logResult("部署云端脚本", "/repos/$repo/contents/$repoPath", false, msg)
                return@withContext GitHubSyncResult(false, msg)
            }

            // Check if file already exists to get its blob SHA
            val (getCode, getJson) = executeJson("GET", "$apiBase/repos/$repo/contents/$repoPath", pat)
            val existingSha = if (getCode == 200) getJson.optString("sha") else ""

            val putPayload = JSONObject().apply {
                put("message", if (existingSha.isBlank()) "chore: init $repoPath from LynkCo Android" else "chore: update $repoPath from LynkCo Android")
                put("content", Base64.getEncoder().encodeToString(rawBytes))
                if (existingSha.isNotBlank()) {
                    put("sha", existingSha)
                }
            }.toString()

            val (putCode, putJson) = executeJson(
                method = "PUT",
                url = "$apiBase/repos/$repo/contents/$repoPath",
                pat = pat,
                bodyJson = putPayload,
            )
            if (putCode !in 200..299) {
                val err = putJson.optString("message", putJson.toString())
                val permHint = if (repoPath.startsWith(".github/workflows/")) {
                    "（写入 workflow 需要 Classic PAT 勾选 workflow，或 Fine-grained PAT 开启 Workflows: Read and write）"
                } else {
                    "（请确认仓库已创建且 PAT 具备 Contents: Read and write 权限）"
                }
                val msg = "推送 $repoPath 失败 (HTTP $putCode): $err$permHint"
                logResult("部署云端脚本", "/repos/$repo/contents/$repoPath", false, msg)
                return@withContext GitHubSyncResult(false, msg)
            }
            deployed.add(repoPath)
        }

        val scheduleDesc = buildScheduleSummary(session)
        val commentDesc = if (session.autoCommentEnabled) "自动评论：开启" else "自动评论：关闭"
        val msg = "已一键部署 ${deployed.size} 个云端脚本文件到 $repo（定时：$scheduleDesc；$commentDesc）"
        logResult("部署云端脚本", "/repos/$repo/contents", true, msg)
        GitHubSyncResult(true, msg, deployed)
    }

    suspend fun triggerWorkflowDispatch(session: LynkCoSession): GitHubSyncResult = withContext(Dispatchers.IO) {
        val repo = normalizeRepo(session.githubRepo)
        val pat = session.githubPat.trim()
        val workflow = session.githubWorkflowFile.trim().ifBlank { "daily_checkin.yml" }
        val apiBase = session.githubApiBaseUrl.trim().ifBlank { "https://api.github.com" }.trimEnd('/')

        if (repo.isBlank() || !repo.contains('/') || pat.isBlank()) {
            return@withContext GitHubSyncResult(false, "请先保存 GitHub 仓库与 PAT 配置")
        }

        val (repoCode, repoJson) = executeJson("GET", "$apiBase/repos/$repo", pat)
        val defaultBranch = if (repoCode == 200) {
            repoJson.optString("default_branch").ifBlank { "main" }
        } else {
            "main"
        }

        val body = JSONObject().apply {
            put("ref", defaultBranch)
            put(
                "inputs",
                JSONObject().apply {
                    put("enable_sign", true)
                    put("enable_share", true)
                    put("enable_comment", session.autoCommentEnabled)
                    put("enable_coupons", true)
                    put("enable_partner_clockin", true)
                    put("skip_jitter", true)
                },
            )
        }.toString()

        val (code, json) = executeJson(
            method = "POST",
            url = "$apiBase/repos/$repo/actions/workflows/$workflow/dispatches",
            pat = pat,
            bodyJson = body,
        )
        if (code == 204 || code in 200..299) {
            val msg = "已远程触发 $repo ($defaultBranch) 的 $workflow，请稍后在 GitHub Actions 或本机通知查看执行报告"
            logResult("触发 GitHub Action", "/repos/$repo/actions/workflows/$workflow/dispatches", true, msg)
            GitHubSyncResult(true, msg)
        } else {
            val err = json.optString("message", json.toString())
            val msg = "触发 Action 失败 (HTTP $code): $err（请确认 PAT 具备 Actions: Read and write 权限且仓库已部署 $workflow）"
            logResult("触发 GitHub Action", "/repos/$repo/actions/workflows/$workflow/dispatches", false, msg)
            GitHubSyncResult(false, msg)
        }
    }

    suspend fun fetchLatestWorkflowRun(session: LynkCoSession): GitHubWorkflowRunInfo? = withContext(Dispatchers.IO) {
        val repo = normalizeRepo(session.githubRepo)
        val pat = session.githubPat.trim()
        val workflow = session.githubWorkflowFile.trim().ifBlank { "daily_checkin.yml" }
        val apiBase = session.githubApiBaseUrl.trim().ifBlank { "https://api.github.com" }.trimEnd('/')

        if (repo.isBlank() || !repo.contains('/') || pat.isBlank()) {
            return@withContext null
        }

        var (code, json) = executeJson(
            "GET",
            "$apiBase/repos/$repo/actions/workflows/$workflow/runs?per_page=1",
            pat,
        )
        if (code != 200) {
            val fallback = executeJson("GET", "$apiBase/repos/$repo/actions/runs?per_page=1", pat)
            code = fallback.first
            json = fallback.second
        }
        if (code != 200) return@withContext null

        val runs = json.optJSONArray("workflow_runs") ?: return@withContext null
        if (runs.length() == 0) return@withContext null
        val latest = runs.optJSONObject(0) ?: return@withContext null
        GitHubWorkflowRunInfo(
            runId = latest.optLong("id", 0L),
            name = latest.optString("name").ifBlank { workflow },
            status = latest.optString("status"),
            conclusion = latest.optString("conclusion"),
            updatedAt = latest.optString("updated_at"),
            htmlUrl = latest.optString("html_url"),
        )
    }

    private fun putEncryptedSecret(
        apiBase: String,
        repo: String,
        pat: String,
        secretName: String,
        plainValue: String,
        keyId: String,
        pubKeyB64: String,
    ): Pair<Int, JSONObject> {
        val encryptedB64 = GitHubSealedBox.sealBase64(plainValue, pubKeyB64)
        val payload = JSONObject().apply {
            put("encrypted_value", encryptedB64)
            put("key_id", keyId)
        }.toString()
        return executeJson(
            method = "PUT",
            url = "$apiBase/repos/$repo/actions/secrets/$secretName",
            pat = pat,
            bodyJson = payload,
        )
    }

    private fun executeJson(
        method: String,
        url: String,
        pat: String,
        bodyJson: String? = null,
    ): Pair<Int, JSONObject> {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $pat")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "LynkCo-Android-Assistant")

        val body = bodyJson?.toByteArray(StandardCharsets.UTF_8)?.toRequestBody(JSON_MEDIA_TYPE)
        when (method.uppercase()) {
            "GET" -> reqBuilder.get()
            "PUT" -> reqBuilder.put(body ?: ByteArray(0).toRequestBody(JSON_MEDIA_TYPE))
            "POST" -> reqBuilder.post(body ?: ByteArray(0).toRequestBody(JSON_MEDIA_TYPE))
            else -> reqBuilder.method(method.uppercase(), body)
        }

        http.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val json = runCatching {
                if (raw.trim().startsWith("{")) JSONObject(raw) else JSONObject().put("raw", raw)
            }.getOrElse { JSONObject().put("raw", raw) }
            return resp.code to json
        }
    }

    private fun logResult(action: String, endpoint: String, success: Boolean, message: String) {
        sessionStore.appendLog(
            SignAttemptLog(
                timestamp = nowStr(),
                action = action,
                endpoint = endpoint,
                success = success,
                message = message,
            ),
        )
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        internal fun normalizeRepo(input: String): String {
            var s = input.trim()
            s = s.removePrefix("https://github.com/")
                .removePrefix("http://github.com/")
                .removePrefix("github.com/")
                .removeSuffix(".git")
                .trim('/')
            val parts = s.split('/').filter { it.isNotBlank() }
            return if (parts.size >= 2) "${parts[0]}/${parts[1]}" else s
        }

        internal fun buildNotifySecrets(session: LynkCoSession): List<Pair<String, String>> {
            val channel = NotifyChannelType.fromCode(session.notifyChannel)
            if (channel == NotifyChannelType.NONE) return emptyList()
            val primaryVal = session.notifyTarget.trim()
            if (primaryVal.isBlank()) return emptyList()

            val out = mutableListOf<Pair<String, String>>()
            if (channel.primarySecret.isNotBlank()) {
                out.add(channel.primarySecret to primaryVal)
            }
            val extraKey = channel.extraSecret
            val extraVal = session.notifyExtra.trim()
            if (!extraKey.isNullOrBlank() && extraVal.isNotBlank()) {
                out.add(extraKey to extraVal)
            }
            return out
        }

        internal fun beijingTimeToUtcCron(hourBj: Int, minuteBj: Int): String {
            val h = hourBj.coerceIn(0, 23)
            val m = minuteBj.coerceIn(0, 59)
            val utcHour = (h - 8 + 24) % 24
            return "$m $utcHour * * *"
        }

        internal fun isGitHubSchedulePeak(hourBj: Int, minuteBj: Int): Boolean {
            val utcHour = (hourBj.coerceIn(0, 23) - 8 + 24) % 24
            val m = minuteBj.coerceIn(0, 59)
            // UTC 00:xx / 12:xx 为 GitHub Actions 全球定时最高峰，整 5 分钟刻度亦易拥堵延迟
            return utcHour == 0 || utcHour == 12 || m % 5 == 0
        }

        internal fun buildScheduleSummary(session: LynkCoSession): String {
            val pH = session.githubPrimaryHour.coerceIn(0, 23)
            val pM = session.githubPrimaryMinute.coerceIn(0, 59)
            val primaryStr = "%02d:%02d".format(pH, pM)
            if (!session.githubBackupEnabled) return "每天北京时间 $primaryStr"
            val bH = session.githubBackupHour.coerceIn(0, 23)
            val bM = session.githubBackupMinute.coerceIn(0, 59)
            if (bH == pH && bM == pM) return "每天北京时间 $primaryStr"
            return "每天北京时间 $primaryStr + 补漏 %02d:%02d".format(bH, bM)
        }

        internal fun renderWorkflowYaml(templateYaml: String, session: LynkCoSession): String {
            val pH = session.githubPrimaryHour.coerceIn(0, 23)
            val pM = session.githubPrimaryMinute.coerceIn(0, 59)
            val pCron = beijingTimeToUtcCron(pH, pM)
            val pUtcH = (pH - 8 + 24) % 24

            val block = buildString {
                appendLine("    # SCHEDULE_START")
                appendLine("    # 北京时间每天 %02d:%02d 主执行 (UTC %02d:%02d)".format(pH, pM, pUtcH, pM))
                appendLine("    - cron: '$pCron'")
                if (session.githubBackupEnabled) {
                    val bH = session.githubBackupHour.coerceIn(0, 23)
                    val bM = session.githubBackupMinute.coerceIn(0, 59)
                    if (bH != pH || bM != pM) {
                        val bCron = beijingTimeToUtcCron(bH, bM)
                        val bUtcH = (bH - 8 + 24) % 24
                        appendLine("    # 北京时间每天 %02d:%02d 幂等补漏 (UTC %02d:%02d)".format(bH, bM, bUtcH, bM))
                        appendLine("    - cron: '$bCron'")
                    }
                }
                append("    # SCHEDULE_END")
            }

            var rendered = templateYaml
            val startMarker = "    # SCHEDULE_START"
            val endMarker = "    # SCHEDULE_END"
            val startIdx = rendered.indexOf(startMarker)
            val endIdx = rendered.indexOf(endMarker)
            if (startIdx >= 0 && endIdx > startIdx) {
                rendered = rendered.substring(0, startIdx) + block + rendered.substring(endIdx + endMarker.length)
            }

            val commentEnabledStr = if (session.autoCommentEnabled) "true" else "false"
            val normalizedLines = session.autoCommentLines
                .lines()
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .joinToString("\n")
            val commentB64 = if (normalizedLines.isNotBlank()) {
                Base64.getEncoder().encodeToString(normalizedLines.toByteArray(StandardCharsets.UTF_8))
            } else {
                ""
            }
            val commentBlock = buildString {
                appendLine("          # COMMENT_CONFIG_START")
                appendLine("          ENABLE_COMMENT: \${{ (github.event_name == 'workflow_dispatch' && format('{0}', inputs.enable_comment)) || '$commentEnabledStr' }}")
                appendLine("          COMMENT_CONTENT_B64: '$commentB64'")
                appendLine("          COMMENT_PRIMARY_CRON: '$pCron'")
                appendLine("          COMMENT_ONLY_PRIMARY: 'true'")
                append("          # COMMENT_CONFIG_END")
            }
            val cmtStart = "          # COMMENT_CONFIG_START"
            val cmtEnd = "          # COMMENT_CONFIG_END"
            val cmtStartIdx = rendered.indexOf(cmtStart)
            val cmtEndIdx = rendered.indexOf(cmtEnd)
            if (cmtStartIdx >= 0 && cmtEndIdx > cmtStartIdx) {
                rendered = rendered.substring(0, cmtStartIdx) + commentBlock + rendered.substring(cmtEndIdx + cmtEnd.length)
            }
            return rendered
        }

        private fun nowStr(): String = LocalDateTime.now().format(TS_FMT)
    }
}
