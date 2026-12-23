package com.lynkco.assistant.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 基于 Android Keystore (AES/GCM/NoPadding) 加密存储用户会话与自动签到配置。
 * 不在源码中硬编码任何个人凭证。
 */
class SessionStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun load(): LynkCoSession {
        val raw = prefs.getString(KEY_ENC_SESSION, null)
        var session = if (raw != null) {
            runCatching { decryptJson(raw) }.getOrNull()?.let { parseSession(it) } ?: LynkCoSession()
        } else {
            LynkCoSession()
        }
        var changed = false
        if (session.uaaDeviceId.isBlank()) {
            session = session.copy(uaaDeviceId = UUID.randomUUID().toString().replace("-", ""))
            changed = true
        }
        if (session.gricDeviceId.isBlank()) {
            session = session.copy(gricDeviceId = UUID.randomUUID().toString())
            changed = true
        }
        if (changed) {
            save(session)
        }
        return session
    }

    @Synchronized
    fun save(session: LynkCoSession) {
        val json = serializeSession(session)
        val encrypted = encryptJson(json)
        prefs.edit().putString(KEY_ENC_SESSION, encrypted).apply()
    }

    @Synchronized
    fun clearAuthTokens() {
        val current = load()
        save(
            current.copy(
                uaaToken = "",
                uaaRefreshToken = "",
                uaaExpireAt = 0L,
                uaaRefreshExpireAt = 0L,
                accountId = "",
                gricAccessToken = "",
                gricRefreshToken = "",
                gricExpireAt = 0L,
                gricUserId = "",
            ),
        )
    }

    @Synchronized
    fun appendLog(entry: SignAttemptLog): LynkCoSession {
        val current = load()
        val updatedLogs = (listOf(entry) + current.signLogs).take(30)
        val updated = current.copy(signLogs = updatedLogs)
        save(updated)
        return updated
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encryptJson(plain: String): String {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun decryptJson(encoded: String): String {
        val parts = encoded.split(':')
        require(parts.size == 2)
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ct = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ct), StandardCharsets.UTF_8)
    }

    private fun serializeSession(s: LynkCoSession): String {
        val logsArr = JSONArray()
        for (item in s.signLogs) {
            logsArr.put(
                JSONObject().apply {
                    put("timestamp", item.timestamp)
                    put("action", item.action)
                    put("endpoint", item.endpoint)
                    put("success", item.success)
                    put("message", item.message)
                },
            )
        }
        return JSONObject().apply {
            put("uaaToken", s.uaaToken)
            put("uaaRefreshToken", s.uaaRefreshToken)
            put("uaaExpireAt", s.uaaExpireAt)
            put("uaaRefreshExpireAt", s.uaaRefreshExpireAt)
            put("uaaDeviceId", s.uaaDeviceId)
            put("accountId", s.accountId)
            put("gricAccessToken", s.gricAccessToken)
            put("gricRefreshToken", s.gricRefreshToken)
            put("gricExpireAt", s.gricExpireAt)
            put("gricDeviceId", s.gricDeviceId)
            put("gricUserId", s.gricUserId)
            put("autoSignEnabled", s.autoSignEnabled)
            put("autoSignHour", s.autoSignHour)
            put("autoSignMinute", s.autoSignMinute)
            put("lastAutoSignDate", s.lastAutoSignDate)
            put("signLogs", logsArr)
            put("githubRepo", s.githubRepo)
            put("githubPat", s.githubPat)
            put("githubSecretName", s.githubSecretName)
            put("githubSyncPat", s.githubSyncPat)
            put("githubAutoSyncOnLogin", s.githubAutoSyncOnLogin)
            put("githubApiBaseUrl", s.githubApiBaseUrl)
            put("githubWorkflowFile", s.githubWorkflowFile)
            put("lastGitHubSyncTime", s.lastGitHubSyncTime)
            put("notifyChannel", s.notifyChannel)
            put("notifyTarget", s.notifyTarget)
            put("notifyExtra", s.notifyExtra)
            put("githubPollEnabled", s.githubPollEnabled)
            put("lastNotifiedRunId", s.lastNotifiedRunId)
            put("githubPrimaryHour", s.githubPrimaryHour)
            put("githubPrimaryMinute", s.githubPrimaryMinute)
            put("githubBackupEnabled", s.githubBackupEnabled)
            put("githubBackupHour", s.githubBackupHour)
            put("githubBackupMinute", s.githubBackupMinute)
            put("autoCheckUpdate", s.autoCheckUpdate)
            put("lastUpdateCheckMs", s.lastUpdateCheckMs)
            put("ignoredUpdateTag", s.ignoredUpdateTag)
            put("updateMirrorPrefix", s.updateMirrorPrefix)
            put("autoCommentEnabled", s.autoCommentEnabled)
            put("autoCommentLines", s.autoCommentLines)
            put("lastAutoCommentDate", s.lastAutoCommentDate)
        }.toString()
    }

    private fun parseSession(jsonStr: String): LynkCoSession {
        val obj = JSONObject(jsonStr)
        val logsArr = obj.optJSONArray("signLogs") ?: JSONArray()
        val logs = buildList {
            for (i in 0 until logsArr.length()) {
                val it = logsArr.optJSONObject(i) ?: continue
                add(
                    SignAttemptLog(
                        timestamp = it.optString("timestamp"),
                        action = it.optString("action"),
                        endpoint = it.optString("endpoint"),
                        success = it.optBoolean("success"),
                        message = it.optString("message"),
                    ),
                )
            }
        }
        return LynkCoSession(
            uaaToken = obj.optString("uaaToken"),
            uaaRefreshToken = obj.optString("uaaRefreshToken"),
            uaaExpireAt = obj.optLong("uaaExpireAt"),
            uaaRefreshExpireAt = obj.optLong("uaaRefreshExpireAt"),
            uaaDeviceId = obj.optString("uaaDeviceId"),
            accountId = obj.optString("accountId"),
            gricAccessToken = obj.optString("gricAccessToken"),
            gricRefreshToken = obj.optString("gricRefreshToken"),
            gricExpireAt = obj.optLong("gricExpireAt"),
            gricDeviceId = obj.optString("gricDeviceId"),
            gricUserId = obj.optString("gricUserId"),
            autoSignEnabled = obj.optBoolean("autoSignEnabled", true),
            autoSignHour = obj.optInt("autoSignHour", 8),
            autoSignMinute = obj.optInt("autoSignMinute", 30),
            lastAutoSignDate = obj.optString("lastAutoSignDate"),
            signLogs = logs,
            githubRepo = obj.optString("githubRepo"),
            githubPat = obj.optString("githubPat"),
            githubSecretName = obj.optString("githubSecretName").ifBlank { "LYNKCO_SESSION" },
            githubSyncPat = obj.optBoolean("githubSyncPat", true),
            githubAutoSyncOnLogin = obj.optBoolean("githubAutoSyncOnLogin", false),
            githubApiBaseUrl = obj.optString("githubApiBaseUrl").ifBlank { "https://api.github.com" },
            githubWorkflowFile = obj.optString("githubWorkflowFile").ifBlank { "daily_checkin.yml" },
            lastGitHubSyncTime = obj.optString("lastGitHubSyncTime"),
            notifyChannel = obj.optString("notifyChannel").ifBlank { "NONE" },
            notifyTarget = obj.optString("notifyTarget"),
            notifyExtra = obj.optString("notifyExtra"),
            githubPollEnabled = obj.optBoolean("githubPollEnabled", true),
            lastNotifiedRunId = obj.optLong("lastNotifiedRunId", 0L),
            githubPrimaryHour = obj.optInt("githubPrimaryHour", LynkCoSession.DEFAULT_CLOUD_PRIMARY_HOUR),
            githubPrimaryMinute = obj.optInt("githubPrimaryMinute", LynkCoSession.DEFAULT_CLOUD_PRIMARY_MINUTE),
            githubBackupEnabled = obj.optBoolean("githubBackupEnabled", true),
            githubBackupHour = obj.optInt("githubBackupHour", LynkCoSession.DEFAULT_CLOUD_BACKUP_HOUR),
            githubBackupMinute = obj.optInt("githubBackupMinute", LynkCoSession.DEFAULT_CLOUD_BACKUP_MINUTE),
            autoCheckUpdate = obj.optBoolean("autoCheckUpdate", true),
            lastUpdateCheckMs = obj.optLong("lastUpdateCheckMs", 0L),
            ignoredUpdateTag = obj.optString("ignoredUpdateTag"),
            updateMirrorPrefix = obj.optString("updateMirrorPrefix"),
            autoCommentEnabled = obj.optBoolean("autoCommentEnabled", false),
            autoCommentLines = obj.optString("autoCommentLines"),
            lastAutoCommentDate = obj.optString("lastAutoCommentDate"),
        )
    }

    companion object {
        private const val PREFS_NAME = "lynkco_secure_session"
        private const val KEY_ENC_SESSION = "enc_session_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "lynkco_session_aes_key"
        private const val AES_GCM = "AES/GCM/NoPadding"
    }
}
