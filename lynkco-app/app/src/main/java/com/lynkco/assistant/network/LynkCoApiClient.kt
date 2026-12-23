package com.lynkco.assistant.network

import android.os.Build
import com.lynkco.assistant.crypto.LynkCoCrypto
import com.lynkco.assistant.data.AccountTaskItem
import com.lynkco.assistant.data.ContinueSignInfo
import com.lynkco.assistant.data.CouponCenterItem
import com.lynkco.assistant.data.CouponPullSummary
import com.lynkco.assistant.data.DashboardData
import com.lynkco.assistant.data.ExploreArticleItem
import com.lynkco.assistant.data.GeetestConfig
import com.lynkco.assistant.data.GeetestResult
import com.lynkco.assistant.data.LynkCoSession
import com.lynkco.assistant.data.SessionStore
import com.lynkco.assistant.data.SignAttemptLog
import com.lynkco.assistant.data.SignDayStatus
import com.lynkco.assistant.data.SignExecutionResult
import com.lynkco.assistant.data.SignTaskItem
import com.lynkco.assistant.data.TaskActionResult
import com.lynkco.assistant.data.UserProfile
import com.lynkco.assistant.data.VehicleInfo
import com.lynkco.assistant.data.VehicleStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit

open class ApiException(message: String, val httpCode: Int = 0, val apiCode: String = "") : Exception(message)

class UaaSessionExpiredException(
    message: String = "UAA 登录配置已失效，请重新登录",
    httpCode: Int = 401,
    apiCode: String = "UAA_SESSION_EXPIRED",
) : ApiException(message, httpCode, apiCode)

class LynkCoApiClient(
    private val sessionStore: SessionStore,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build(),
) {
    private val jsonMedia = "application/json".toMediaType()
    private val nativeJsonMedia = "application/json; charset=utf-8".toMediaType()
    private val gricJsonMedia = "application/json; charset=UTF-8".toMediaType()

    private fun nowStr(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

    private fun isUaaAuthInvalid(httpCode: Int, res: JSONObject): Boolean {
        if (httpCode == 401) return true
        val code = res.optString("code").trim().lowercase()
        if (code in setOf(
                "user-login-invalid-expired",
                "user-refresh-invalid-expired",
                "user-login-invalid",
                "user-not-login",
                "user-crowded-out",
                "invalid_token",
            )
        ) {
            return true
        }
        val msg = res.optString("message").trim().lowercase()
        return msg.contains("invalid-expired") || msg.contains("crowded-out") || msg.contains("user-not-login")
    }

    // ==================== Raw HTTP Helpers ====================

    private suspend fun uaaRequest(
        host: String,
        method: String,
        path: String,
        bodyJson: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        includeToken: Boolean = true,
        detectAuthExpired: Boolean = true,
    ): Pair<Int, JSONObject> = withContext(Dispatchers.IO) {
        val session = sessionStore.load()
        val signed = LynkCoCrypto.buildUaaSignature(method, path)
        val reqBuilder = Request.Builder()
            .url(host.trimEnd('/') + path)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
            )
            .header("Origin", "https://h5.lynkco.com")
            .header("Referer", "https://h5.lynkco.com/lynkco3-cordova/index.html")

        for ((k, v) in signed.headers) {
            reqBuilder.header(k, v)
        }
        if (includeToken && session.uaaToken.isNotBlank()) {
            reqBuilder.header("token", session.uaaToken)
        }
        for ((k, v) in extraHeaders) {
            reqBuilder.header(k, v)
        }

        if (method.equals("GET", ignoreCase = true)) {
            reqBuilder.get()
        } else {
            val payloadBytes = (bodyJson ?: "{}").toByteArray(StandardCharsets.UTF_8)
            reqBuilder.method(method.uppercase(), payloadBytes.toRequestBody(jsonMedia))
        }

        val result = http.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrElse {
                val caErr = resp.header("X-Ca-Error-Message").orEmpty()
                JSONObject().put("raw", if (caErr.isNotBlank()) "HTTP ${resp.code}: $caErr" else raw)
            }
            resp.code to obj
        }
        if (detectAuthExpired && includeToken && session.uaaToken.isNotBlank() &&
            isUaaAuthInvalid(result.first, result.second)
        ) {
            sessionStore.clearAuthTokens()
            throw UaaSessionExpiredException()
        }
        result
    }

    private suspend fun nativeUaaRequest(
        host: String,
        method: String,
        path: String,
        bodyJson: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        includeToken: Boolean = true,
        sceneCode: String? = null,
        sceneParams: String = "",
        dynamicSecret: String? = null,
    ): Pair<Int, JSONObject> = withContext(Dispatchers.IO) {
        val session = sessionStore.load()
        val token = if (includeToken) session.uaaToken else ""
        val isGet = method.equals("GET", ignoreCase = true)
        val payloadBytes = if (isGet) null else (bodyJson ?: "{}").toByteArray(StandardCharsets.UTF_8)
        val ts = System.currentTimeMillis().toString()
        val nonce = UUID.randomUUID().toString()
        val signed = LynkCoCrypto.buildNativeUaaSignature(
            method = method,
            urlPath = path,
            token = token,
            bodyBytes = payloadBytes,
            timestampMs = ts,
            nonce = nonce,
        )

        val reqBuilder = Request.Builder()
            .url(host.trimEnd('/') + path)
        for ((k, v) in signed.headers) {
            reqBuilder.header(k, v)
        }
        for ((k, v) in extraHeaders) {
            reqBuilder.header(k, v)
        }
        if (!sceneCode.isNullOrBlank() && !dynamicSecret.isNullOrBlank()) {
            val xSig = LynkCoCrypto.buildSceneSignature(
                sceneCode = sceneCode,
                timestampMs = ts,
                nonce = nonce,
                sceneParams = sceneParams,
                dynamicSecret = dynamicSecret,
            )
            reqBuilder.header("X-Signature", xSig)
        }

        if (isGet) {
            reqBuilder.get()
        } else {
            reqBuilder.method(method.uppercase(), (payloadBytes ?: ByteArray(0)).toRequestBody(nativeJsonMedia))
        }

        val result = http.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrElse {
                val caErr = resp.header("X-Ca-Error-Message").orEmpty()
                JSONObject().put("raw", if (caErr.isNotBlank()) "HTTP ${resp.code}: $caErr" else raw)
            }
            resp.code to obj
        }
        if (includeToken && token.isNotBlank() && isUaaAuthInvalid(result.first, result.second)) {
            sessionStore.clearAuthTokens()
            throw UaaSessionExpiredException()
        }
        result
    }

    private suspend fun fetchDynamicSceneSecret(sceneCode: String): Pair<String, String> {
        val (httpCode, res) = nativeUaaRequest(
            host = HOST_API_GW_TOC,
            method = "GET",
            path = "/app/signature/secret",
            extraHeaders = mapOf("X-Scene-Code" to sceneCode),
        )
        val secret = res.optJSONObject("data")?.optString("secret").orEmpty()
        if (isUaaBizSuccess(httpCode, res) && secret.isNotBlank()) {
            return secret to ""
        }
        val err = "HTTP $httpCode / ${res.optString("code")}: ${res.optString("message", res.toString())}"
        return "" to err
    }

    private suspend fun gricRequest(
        method: String,
        url: String,
        bodyJson: String? = null,
        vehicle: VehicleInfo? = null,
        includeAuth: Boolean = true,
    ): Pair<Int, JSONObject> = withContext(Dispatchers.IO) {
        val session = sessionStore.load()
        val deviceModel = Build.MODEL?.ifBlank { "24122RKC7C" } ?: "24122RKC7C"
        val deviceBrand = Build.BRAND?.lowercase()?.ifBlank { "android" } ?: "android"
        val osVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

        val signHeaders = linkedMapOf(
            "X-TENANT-ID" to "LYNKCO",
            "X-PLATFORM" to "Android",
            "X-SALES-PLATFORM" to "LYNKCO",
            "X-DEVICE-BRAND" to deviceBrand,
            "X-DEVICE-MODEL" to deviceModel,
            "X-DEVICE-OS-VERSION" to osVersion,
            "X-APP-VERSION" to "4.3.1",
            "X-APP-ID" to LynkCoCrypto.GRIC_APP_ID,
            "ACCEPT" to "application/json; charset=UTF-8",
            "Content-Type" to "application/json; charset=UTF-8",
            "ACCEPT-LANGUAGE" to "zh_CN",
            "X-API-SIGNATURE-VERSION" to LynkCoCrypto.GRIC_SIGN_VERSION,
            "X-API-SIGNATURE-NONCE" to UUID.randomUUID().toString(),
            "X-TIMESTAMP" to System.currentTimeMillis().toString(),
            "X-DEVICE-ID" to session.gricDeviceId,
        )
        if (includeAuth && session.gricAccessToken.isNotBlank()) {
            signHeaders["AUTHORIZATION"] = session.gricAccessToken
        }
        if (vehicle != null) {
            signHeaders["X-VEHICLE-IDENTIFIER"] = LynkCoCrypto.encryptVin(vehicle.vin)
            signHeaders["X-VEHICLE-BRAND"] = "LYNKCO"
            if (vehicle.seriesCode.isNotBlank()) {
                signHeaders["X-VEHICLE-SERIES"] = LynkCoCrypto.base64Utf8(vehicle.seriesCode)
            }
            signHeaders["X-TSP-PLATFORM"] = vehicle.tspPlatform.toString()
        }

        val (sig, _) = LynkCoCrypto.buildGricSignature(method, url, signHeaders, bodyJson)

        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "okhttp/3.12.6")
        for ((k, v) in signHeaders) {
            reqBuilder.header(k, v)
        }
        reqBuilder.header("X-SIGNATURE", sig)

        if (method.equals("GET", ignoreCase = true)) {
            reqBuilder.get()
        } else {
            val payload = bodyJson ?: "{}"
            reqBuilder.method(method.uppercase(), payload.toRequestBody(gricJsonMedia))
        }

        http.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrElse {
                JSONObject().put("raw", raw)
            }
            resp.code to obj
        }
    }

    // ==================== Auth & Session Management ====================

    suspend fun getGeetestConfig(): GeetestConfig {
        val (code, res) = uaaRequest(
            HOST_APP_SERVICES,
            "GET",
            "/auth/v1/security/config?type=GEE_TEST_V4",
            extraHeaders = mapOf("tenantId" to LYNKCO_TENANT_ID),
            includeToken = false,
        )
        if (code != 200 || res.optString("code") != "success") {
            throw ApiException("获取极验配置失败: ${res.optString("message", res.toString())}", code, res.optString("code"))
        }
        val d = res.getJSONObject("data")
        return GeetestConfig(
            captchaId = d.getString("captchaId"),
            apiServer = d.optString("apiServer", "https://captcha4.geely.com"),
            staticServer = d.optString("staticServer", "https://captcha4.geely.com/www/js/"),
            resourcePath = d.optString("resourcePath", "https://captcha4.geely.com/www/gt4-index.html"),
        )
    }

    suspend fun validateGeetestOnly(gt: GeetestResult): String {
        val validateBody = JSONObject().apply {
            put("lotNumber", gt.lotNumber)
            put("passToken", gt.passToken)
            put("genTime", gt.genTime)
            put("captchaOutput", gt.captchaOutput)
        }.toString()

        val (vCode, vRes) = uaaRequest(
            HOST_APP_SERVICES,
            "POST",
            "/auth/v1/security/geeTestV4/validate",
            bodyJson = validateBody,
            extraHeaders = mapOf("tenantId" to LYNKCO_TENANT_ID),
            includeToken = false,
        )
        val vData = vRes.optJSONObject("data")
        if (vCode != 200 || vRes.optString("code") != "success" || vData?.optBoolean("pass") != true) {
            throw ApiException("极验服务端核验失败: ${vRes.optString("message", vRes.toString())}", vCode, vRes.optString("code"))
        }
        return vData.optString("certifyId").ifBlank { gt.lotNumber }
    }

    suspend fun validateGeetestAndSendSms(mobile: String, gt: GeetestResult) {
        val validateBody = JSONObject().apply {
            put("lotNumber", gt.lotNumber)
            put("passToken", gt.passToken)
            put("genTime", gt.genTime)
            put("captchaOutput", gt.captchaOutput)
        }.toString()

        val (vCode, vRes) = uaaRequest(
            HOST_APP_SERVICES,
            "POST",
            "/auth/v1/security/geeTestV4/validate",
            bodyJson = validateBody,
            extraHeaders = mapOf("tenantId" to LYNKCO_TENANT_ID),
            includeToken = false,
        )
        val vData = vRes.optJSONObject("data")
        if (vCode != 200 || vRes.optString("code") != "success" || vData?.optBoolean("pass") != true) {
            throw ApiException("极验服务端核验失败: ${vRes.optString("message", vRes.toString())}", vCode, vRes.optString("code"))
        }

        val smsBody = JSONObject().apply {
            put("challenge", gt.lotNumber)
            put("mobile", mobile.trim())
        }.toString()
        val (sCode, sRes) = uaaRequest(
            HOST_APP_SERVICES,
            "POST",
            "/auth/login/sliding/sendSms",
            bodyJson = smsBody,
            extraHeaders = mapOf("tenantId" to LYNKCO_TENANT_ID),
            includeToken = false,
        )
        if (sCode != 200 || sRes.optString("code") != "success") {
            throw ApiException("发送短信失败: ${sRes.optString("message", sRes.toString())}", sCode, sRes.optString("code"))
        }
    }

    suspend fun loginWithSms(mobile: String, smsCode: String): LynkCoSession {
        val current = sessionStore.load()
        val deviceModel = (Build.MODEL ?: "Android").ifBlank { "Android" }
        val hwId = current.uaaDeviceId.take(16)
        val qs = listOf(
            "deviceType" to "ANDROID",
            "appVersion" to "4.3.1",
            "hardwareDeviceId" to hwId,
            "mobile" to mobile.trim(),
            "deviceModel" to deviceModel,
            "deviceId" to current.uaaDeviceId,
            "verificationCode" to smsCode.trim(),
        ).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

        val (code, res) = uaaRequest(
            HOST_APP_SERVICES,
            "POST",
            "/auth/login/mobileCodeLogin?$qs",
            bodyJson = "{}",
            includeToken = false,
        )
        if (code != 200 || res.optString("code") != "success") {
            throw ApiException("登录失败: ${res.optString("message", res.toString())}", code, res.optString("code"))
        }

        val data = res.getJSONObject("data")
        return saveUaaLoginResult(current, data)
    }

    suspend fun loginWithPassword(mobile: String, plainPassword: String, gt: GeetestResult): LynkCoSession {
        val validateBody = JSONObject().apply {
            put("lotNumber", gt.lotNumber)
            put("passToken", gt.passToken)
            put("genTime", gt.genTime)
            put("captchaOutput", gt.captchaOutput)
        }.toString()

        val (vCode, vRes) = uaaRequest(
            HOST_APP_SERVICES,
            "POST",
            "/auth/v1/security/geeTestV4/validate",
            bodyJson = validateBody,
            extraHeaders = mapOf("tenantId" to LYNKCO_TENANT_ID),
            includeToken = false,
        )
        val vData = vRes.optJSONObject("data")
        if (vCode != 200 || vRes.optString("code") != "success" || vData?.optBoolean("pass") != true) {
            throw ApiException("极验服务端核验失败: ${vRes.optString("message", vRes.toString())}", vCode, vRes.optString("code"))
        }

        val current = sessionStore.load()
        val deviceModel = (Build.MODEL ?: "Android").ifBlank { "Android" }
        val hwId = current.uaaDeviceId.take(16)
        val encryptedPwd = LynkCoCrypto.encryptLoginPassword(plainPassword)
        val qs = listOf(
            "username" to mobile.trim(),
            "password" to encryptedPwd,
            "challenge" to gt.lotNumber,
            "appVersion" to "4.3.1",
            "hardwareDeviceId" to hwId,
            "deviceType" to "ANDROID",
            "deviceId" to current.uaaDeviceId,
            "deviceModel" to deviceModel,
        ).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

        val (code, res) = uaaRequest(
            HOST_APP_SERVICES,
            "POST",
            "/auth/login/sliding/login?$qs",
            bodyJson = "{}",
            extraHeaders = mapOf("certifyId" to ""),
            includeToken = false,
        )
        val bizCode = res.optString("code")
        if (code != 200 || bizCode != "success") {
            throw ApiException(res.optString("message", res.toString()), code, bizCode)
        }
        val data = res.getJSONObject("data")
        return saveUaaLoginResult(current, data)
    }

    private suspend fun saveUaaLoginResult(current: LynkCoSession, data: JSONObject): LynkCoSession {
        val dto = data.getJSONObject("centerTokenDto")
        val user = data.optJSONObject("centerUserInfoDto")
        val accountId = user?.optString("id").orEmpty()

        val updated = current.copy(
            uaaToken = dto.getString("token"),
            uaaRefreshToken = dto.optString("refreshToken"),
            uaaExpireAt = dto.optLong("expireAt"),
            uaaRefreshExpireAt = dto.optLong("refreshExpireAt"),
            accountId = accountId,
            gricAccessToken = "",
            gricRefreshToken = "",
            gricExpireAt = 0L,
        )
        sessionStore.save(updated)

        if (accountId.isNotBlank()) {
            runCatching {
                val bindJson = JSONObject().apply {
                    put("accountId", accountId)
                    put("device", updated.uaaDeviceId)
                    put("deviceType", "Android")
                }.toString()
                uaaRequest(HOST_APP_SERVICES, "POST", "/auth/device/bind", bodyJson = bindJson)
            }
        }
        return updated
    }

    suspend fun importManualTokens(uaaToken: String, uaaRefreshToken: String): LynkCoSession {
        val current = sessionStore.load()
        val updated = current.copy(
            uaaToken = uaaToken.trim(),
            uaaRefreshToken = uaaRefreshToken.trim(),
            uaaExpireAt = 0L,
            gricAccessToken = "",
            gricRefreshToken = "",
            gricExpireAt = 0L,
        )
        sessionStore.save(updated)
        val probe = ensureValidUaaSession()
        val accId = probe.optJSONObject("data")?.optString("id").orEmpty()
        val finalSession = sessionStore.load().copy(accountId = accId)
        sessionStore.save(finalSession)
        return finalSession
    }

    suspend fun importSessionJson(rawJson: String): LynkCoSession {
        val normalized = rawJson.trim().trimStart('\uFEFF')
        if (normalized.isBlank()) {
            throw ApiException("请粘贴或选择 Session JSON", 400, "INVALID_SESSION_JSON")
        }
        val obj = runCatching {
            if (normalized.startsWith("[")) {
                val arr = JSONArray(normalized)
                if (arr.length() == 0) throw IllegalArgumentException("JSON 数组为空")
                arr.getJSONObject(0)
            } else {
                JSONObject(normalized)
            }
        }.getOrElse { err ->
            throw ApiException("JSON 格式错误：${err.message ?: "无法解析"}", 400, "INVALID_SESSION_JSON")
        }

        fun pick(vararg keys: String): String {
            for (k in keys) {
                if (obj.has(k) && !obj.isNull(k)) {
                    val value = obj.opt(k)?.toString()?.trim().orEmpty()
                    if (value.isNotBlank()) return value
                }
            }
            return ""
        }

        fun pickLong(vararg keys: String): Long {
            for (k in keys) {
                if (obj.has(k) && !obj.isNull(k)) {
                    val value = obj.opt(k)
                    val parsed = (value as? Number)?.toLong() ?: value?.toString()?.trim()?.toLongOrNull()
                    if (parsed != null) return parsed
                }
            }
            return 0L
        }

        val token = pick("uaa_token", "uaaToken", "token", "accessToken")
        val refresh = pick("uaa_refresh_token", "uaaRefreshToken", "refresh_token", "refreshToken", "refresh")
        if (token.isBlank() && refresh.isBlank()) {
            throw ApiException("JSON 中缺少 uaa_token 或 uaa_refresh_token 字段", 400, "INVALID_SESSION_JSON")
        }

        val current = sessionStore.load()
        val deviceId = pick("uaa_device_id", "uaaDeviceId", "device_id", "deviceId")
        val gricDeviceId = pick("gric_device_id", "gricDeviceId")
        val importedAccountId = pick("account_id", "accountId")
        val updated = current.copy(
            uaaToken = token,
            uaaRefreshToken = refresh,
            uaaExpireAt = pickLong("uaa_expire_at", "uaaExpireAt", "expireAt"),
            uaaRefreshExpireAt = pickLong("uaa_refresh_expire_at", "uaaRefreshExpireAt", "refreshExpireAt"),
            uaaDeviceId = deviceId.ifBlank { current.uaaDeviceId },
            accountId = importedAccountId,
            gricAccessToken = pick("gric_access_token", "gricAccessToken"),
            gricRefreshToken = pick("gric_refresh_token", "gricRefreshToken"),
            gricExpireAt = pickLong("gric_expire_at", "gricExpireAt"),
            gricDeviceId = gricDeviceId.ifBlank { current.gricDeviceId },
            gricUserId = pick("gric_user_id", "gricUserId"),
        )
        sessionStore.save(updated)

        if (token.isBlank()) {
            if (!refreshUaaToken()) {
                sessionStore.clearAuthTokens()
                throw UaaSessionExpiredException("JSON 中的 refresh token 无效或已过期，请重新导入", 401, "REFRESH_FAILED")
            }
        }
        val probe = ensureValidUaaSession()
        val accId = probe.optJSONObject("data")?.optString("id").orEmpty()
        val finalSession = sessionStore.load().copy(accountId = accId.ifBlank { importedAccountId })
        sessionStore.save(finalSession)
        return finalSession
    }

    suspend fun refreshUaaToken(): Boolean {
        val session = sessionStore.load()
        if (session.uaaRefreshToken.isBlank()) return false
        val qs = "refreshToken=${URLEncoder.encode(session.uaaRefreshToken, "UTF-8")}&deviceId=${URLEncoder.encode(session.uaaDeviceId, "UTF-8")}"
        val (code, res) = uaaRequest(
            HOST_APP_SERVICES,
            "GET",
            "/auth/login/refresh?$qs",
            extraHeaders = mapOf("OAUTH" to "false", "x-requireToken" to "false"),
            includeToken = false,
        )
        val dto = res.optJSONObject("data")?.optJSONObject("centerTokenDto")
        if (code == 200 && res.optString("code") == "success" && dto != null && dto.optString("token").isNotBlank()) {
            sessionStore.save(
                session.copy(
                    uaaToken = dto.getString("token"),
                    uaaRefreshToken = dto.optString("refreshToken", session.uaaRefreshToken),
                    uaaExpireAt = dto.optLong("expireAt"),
                    uaaRefreshExpireAt = dto.optLong("refreshExpireAt"),
                ),
            )
            return true
        }
        return false
    }

    suspend fun ensureValidUaaSession(): JSONObject {
        val session = sessionStore.load()
        if (session.uaaToken.isBlank()) {
            throw UaaSessionExpiredException("UAA 登录配置已失效，请重新登录", 401, "NO_TOKEN")
        }
        if (session.uaaExpireAt > 0L && System.currentTimeMillis() >= session.uaaExpireAt - 180_000L) {
            refreshUaaToken()
        }
        val (code, probe) = uaaRequest(
            HOST_APP_SERVICES,
            "GET",
            "/auth/user/info",
            detectAuthExpired = false,
        )
        if (code == 200 && probe.optString("code") == "success") {
            return probe
        }
        var lastCode = code
        var lastProbe = probe
        if (refreshUaaToken()) {
            val (code2, probe2) = uaaRequest(
                HOST_APP_SERVICES,
                "GET",
                "/auth/user/info",
                detectAuthExpired = false,
            )
            if (code2 == 200 && probe2.optString("code") == "success") {
                return probe2
            }
            lastCode = code2
            lastProbe = probe2
        }
        if (isUaaAuthInvalid(code, probe) || isUaaAuthInvalid(lastCode, lastProbe)) {
            sessionStore.clearAuthTokens()
            throw UaaSessionExpiredException(
                message = "UAA 登录配置已失效，请重新登录",
                httpCode = lastCode,
                apiCode = lastProbe.optString("code").ifBlank { "UAA_SESSION_EXPIRED" },
            )
        }
        throw ApiException(
            "UAA 会话校验失败（HTTP $lastCode / ${lastProbe.optString("code")}），请稍后重试",
            lastCode,
            lastProbe.optString("code"),
        )
    }

    private suspend fun exchangeGricToken(): Boolean {
        val (aCode, aRes) = uaaRequest(
            HOST_APP_SERVICES,
            "GET",
            "/auth/oauth2/access-code?scope=openid&state=vehiclenet",
        )
        val accessCode = aRes.optJSONObject("data")?.optString("accessCode").orEmpty()
        if (aCode != 200 || accessCode.isBlank()) return false

        val reqBody = JSONObject().apply {
            put("authCode", accessCode)
            put("identityType", "1")
        }.toString()
        val (gCode, gRes) = gricRequest(
            "POST",
            "$GRIC_HOST_AUTH/ms-midground-user/api/v1.0/user/auth/get/token",
            bodyJson = reqBody,
            includeAuth = false,
        )
        return applyGricTokenResponse(gCode, gRes)
    }

    private suspend fun refreshGricToken(): Boolean {
        val session = sessionStore.load()
        if (session.gricRefreshToken.isBlank()) return false
        val body = JSONObject().put("refreshToken", session.gricRefreshToken).toString()
        val (code, res) = gricRequest(
            "POST",
            "$GRIC_HOST_AUTH/ms-midground-user/api/v1.0/user/auth/refresh/token",
            bodyJson = body,
            includeAuth = session.gricAccessToken.isNotBlank(),
        )
        return applyGricTokenResponse(code, res)
    }

    private fun applyGricTokenResponse(httpCode: Int, res: JSONObject): Boolean {
        if (httpCode != 200 || res.optString("code") != "0") return false
        val data = res.optJSONObject("data") ?: return false
        val jwt = data.optString("accessToken")
        if (jwt.isBlank()) return false
        val claims = LynkCoCrypto.decodeJwtPayload(jwt)
        val current = sessionStore.load()
        sessionStore.save(
            current.copy(
                gricAccessToken = jwt,
                gricRefreshToken = data.optString("refreshToken", current.gricRefreshToken),
                gricExpireAt = data.optLong("accessExpiresTimestamp", (claims?.optLong("exp") ?: 0L) * 1000L),
                gricDeviceId = claims?.optString("deviceId").orEmpty().ifBlank { current.gricDeviceId },
                gricUserId = claims?.optString("userId").orEmpty().ifBlank { current.gricUserId },
            ),
        )
        return true
    }

    suspend fun ensureValidGricSession() {
        val session = sessionStore.load()
        if (session.gricAccessToken.isNotBlank()) {
            val claims = LynkCoCrypto.decodeJwtPayload(session.gricAccessToken)
            val expMs = (claims?.optLong("exp") ?: 0L) * 1000L
            val effectiveExp = if (expMs > 0L) expMs else session.gricExpireAt
            if (effectiveExp == 0L || System.currentTimeMillis() < effectiveExp - 300_000L) {
                return
            }
            if (refreshGricToken()) return
        }
        if (!exchangeGricToken()) {
            throw ApiException("GRIC 车联网授权换票失败", 401, "GRIC_AUTH_FAILED")
        }
    }

    // ==================== Auto Sign-In & Supplement Sign ====================

    suspend fun performAutoSignIn(triggerLabel: String = "自动检查"): SignExecutionResult {
        // 1. 先自动刷新校验 UAA Token
        ensureValidUaaSession()

        // 2. 查询今日签到状态
        val (dayHttp, dayRes) = uaaRequest(HOST_API_GW_TOC, "GET", "/up/api/v1/user/sign/day/info")
        val dayData = dayRes.optJSONObject("data")
        val todayStr = dayData?.optString("date").orEmpty().ifBlank { LocalDate.now().toString() }
        if (dayHttp == 200 && dayData?.optInt("signStatus") == 1) {
            val cur = sessionStore.load()
            sessionStore.save(cur.copy(lastAutoSignDate = todayStr))
            sessionStore.appendLog(
                SignAttemptLog(
                    timestamp = nowStr(),
                    action = triggerLabel,
                    endpoint = "/up/api/v1/user/sign/day/info",
                    success = true,
                    message = "今日 ($todayStr) 已签到，跳过重复提交",
                ),
            )
            return SignExecutionResult(
                alreadySigned = true,
                signedNow = false,
                endpointUsed = "/up/api/v1/user/sign/day/info",
                message = "今日已签到",
            )
        }

        // 3. 优先调用新版 /up/api/v1/user/sign/upgrade/secured (原生 203760416 签名 + KeyVault SIGN_IN 动态防重放签名)
        val securedPath = "/up/api/v1/user/sign/upgrade/secured"
        val (secret1, secretErr) = fetchDynamicSceneSecret(LynkCoCrypto.SIGN_IN_SCENE_CODE)
        var secHttp = 0
        var secRes = JSONObject()
        if (secret1.isNotBlank()) {
            val firstTry = nativeUaaRequest(
                host = HOST_API_GW_TOC,
                method = "POST",
                path = securedPath,
                bodyJson = "{}",
                extraHeaders = mapOf("use_security" to "true"),
                sceneCode = LynkCoCrypto.SIGN_IN_SCENE_CODE,
                sceneParams = LynkCoCrypto.SIGN_IN_SCENE_PARAMS,
                dynamicSecret = secret1,
            )
            secHttp = firstTry.first
            secRes = firstTry.second
            if (secHttp == 200 && secRes.optString("code") == "40002") {
                val (secret2, _) = fetchDynamicSceneSecret(LynkCoCrypto.SIGN_IN_SCENE_CODE)
                if (secret2.isNotBlank()) {
                    val retry = nativeUaaRequest(
                        host = HOST_API_GW_TOC,
                        method = "POST",
                        path = securedPath,
                        bodyJson = "{}",
                        extraHeaders = mapOf("use_security" to "true"),
                        sceneCode = LynkCoCrypto.SIGN_IN_SCENE_CODE,
                        sceneParams = LynkCoCrypto.SIGN_IN_SCENE_PARAMS,
                        dynamicSecret = secret2,
                    )
                    secHttp = retry.first
                    secRes = retry.second
                }
            }
        } else {
            secRes = JSONObject().put("code", "SECRET_FETCH_FAILED").put("message", secretErr)
        }

        if (isUaaBizSuccess(secHttp, secRes)) {
            val rewardSummary = extractSignRewardSummary(secRes.optJSONObject("data"))
            val cur = sessionStore.load()
            sessionStore.save(cur.copy(lastAutoSignDate = todayStr))
            sessionStore.appendLog(
                SignAttemptLog(
                    timestamp = nowStr(),
                    action = triggerLabel,
                    endpoint = securedPath,
                    success = true,
                    message = "新版签到成功 $rewardSummary".trim(),
                ),
            )
            return SignExecutionResult(
                alreadySigned = false,
                signedNow = true,
                endpointUsed = securedPath,
                message = "签到成功（secured）",
                rewardSummary = rewardSummary,
            )
        }

        val secErr = "HTTP $secHttp / ${secRes.optString("code")}: ${secRes.optString("message", secRes.toString())}"
        sessionStore.appendLog(
            SignAttemptLog(
                timestamp = nowStr(),
                action = "$triggerLabel(风控回退)",
                endpoint = securedPath,
                success = false,
                message = "secured 受限，尝试旧版降级：$secErr",
            ),
        )

        // 4. 自动回退旧版 /up/api/v1/user/sign/upgrade (同样需原生 203760416 签名)
        val legacyPath = "/up/api/v1/user/sign/upgrade"
        val (legHttp, legRes) = nativeUaaRequest(
            HOST_API_GW_TOC,
            "POST",
            legacyPath,
            bodyJson = "{}",
            extraHeaders = mapOf("use_security" to "true"),
        )
        if (isUaaBizSuccess(legHttp, legRes)) {
            val rewardSummary = extractSignRewardSummary(legRes.optJSONObject("data"))
            val cur = sessionStore.load()
            sessionStore.save(cur.copy(lastAutoSignDate = todayStr))
            sessionStore.appendLog(
                SignAttemptLog(
                    timestamp = nowStr(),
                    action = triggerLabel,
                    endpoint = legacyPath,
                    success = true,
                    message = "旧版回退签到成功 $rewardSummary".trim(),
                ),
            )
            return SignExecutionResult(
                alreadySigned = false,
                signedNow = true,
                endpointUsed = legacyPath,
                message = "签到成功（旧版回退）",
                rewardSummary = rewardSummary,
            )
        }

        val legErr = "HTTP $legHttp / ${legRes.optString("code")}: ${legRes.optString("message", legRes.toString())}"
        sessionStore.appendLog(
            SignAttemptLog(
                timestamp = nowStr(),
                action = triggerLabel,
                endpoint = legacyPath,
                success = false,
                message = "签到失败：$legErr",
            ),
        )
        return SignExecutionResult(
            alreadySigned = false,
            signedNow = false,
            endpointUsed = "$securedPath -> $legacyPath",
            message = "签到失败: $legErr",
        )
    }

    suspend fun supplementSign(dateStr: String): SignExecutionResult {
        ensureValidUaaSession()
        val localDate = LocalDate.parse(dateStr)
        val dateMs = localDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val path = "/up/api/v1/user/sign/supplementSign"
        val body = JSONObject().put("date", dateMs).toString()
        val (httpCode, res) = nativeUaaRequest(
            HOST_API_GW_TOC,
            "POST",
            path,
            bodyJson = body,
            extraHeaders = mapOf("use_security" to "true"),
        )
        val ok = isUaaBizSuccess(httpCode, res)
        val msg = if (ok) "补签 $dateStr 成功" else "补签 $dateStr 失败: ${res.optString("message", res.toString())}"
        sessionStore.appendLog(
            SignAttemptLog(
                timestamp = nowStr(),
                action = "手动补签",
                endpoint = path,
                success = ok,
                message = msg,
            ),
        )
        return SignExecutionResult(
            alreadySigned = false,
            signedNow = ok,
            endpointUsed = path,
            message = msg,
        )
    }

    // ==================== Account Tasks: Auto Share & Comment ====================

    suspend fun fetchExploreArticles(pageNum: Int = 1, pageSize: Int = 20): List<ExploreArticleItem> {
        val (code, res) = uaaRequest(
            HOST_API_GW_TOC,
            "GET",
            "/app/explore/home-page/v3/list?pageNum=$pageNum&pageSize=$pageSize",
            includeToken = false,
        )
        if (code != 200) {
            throw ApiException("获取探索推荐文章失败: ${res.optString("message", res.toString())}", code)
        }
        val items = res.optJSONObject("data")
            ?.optJSONObject("queryResult")
            ?.optJSONArray("items")
        return parseValidExploreArticles(items)
    }

    suspend fun pickRandomExploreArticle(pageSize: Int = 20): ExploreArticleItem {
        val articles = fetchExploreArticles(pageNum = 1, pageSize = pageSize)
        if (articles.isNotEmpty()) {
            return articles.random()
        }
        val page2 = fetchExploreArticles(pageNum = 2, pageSize = pageSize)
        if (page2.isNotEmpty()) {
            return page2.random()
        }
        throw ApiException("未能从探索文章列表获取到可操作的有效文章")
    }

    suspend fun performAutoShare(targetArticleId: String? = null): TaskActionResult {
        ensureValidUaaSession()
        val picked = if (targetArticleId.isNullOrBlank()) pickRandomExploreArticle() else null
        val articleId = targetArticleId?.trim()?.takeIf { it.isNotBlank() } ?: picked!!.id
        val deepLink = "lynkco://wx/?routeUrl=/pages/exploration/article/index.js?id=$articleId"
        val shareUrl = "https://h5.lynkco.com/app-h5/dist/web/pages/exploration/article/index.html" +
            "?id=$articleId&isShare=${URLEncoder.encode(deepLink, "UTF-8")}"
        val riskInfo = JSONObject().apply {
            put("openTimeStamp", System.currentTimeMillis())
            put("shareContentType", 1)
            put("shareContentURL", shareUrl)
        }.toString()

        val (scHttp, scRes) = uaaRequest(
            HOST_API_GW_TOC,
            "GET",
            "/app/v1/task/getShareCode",
            extraHeaders = mapOf(
                "use_security" to "true",
                "risk_type" to "1",
                "appVersion" to "4.3.1",
                "risk_request_info" to riskInfo,
            ),
        )
        val shareCode = if (scHttp == 200 && scRes.optString("code") == "success") {
            scRes.optString("data")
        } else {
            ""
        }

        val payload = JSONObject().apply {
            put("businessNo", articleId)
            put(
                "eventData",
                JSONObject().apply {
                    put("firstClassification", "文章")
                    put("secondClassification", "")
                },
            )
        }.toString()

        val (r99Http, r99Res) = uaaRequest(
            HOST_API_GW_TOC,
            "POST",
            "/app/v1/task/reporting?type=99",
            bodyJson = payload,
        )
        uaaRequest(
            HOST_API_GW_TOC,
            "POST",
            "/app/explore/home-page/article/countingservice/add?itemId=$articleId&types=ShareCount",
            bodyJson = "{}",
        )

        var viewOk = false
        var viewErr = ""
        if (shareCode.isNotBlank()) {
            val encodedCode = URLEncoder.encode(shareCode, "UTF-8")
            val (vHttp, vRes) = uaaRequest(
                HOST_API_GW_TOC,
                "POST",
                "/app/v1/task/shareReporting?shareCode=$encodedCode",
                bodyJson = payload,
                includeToken = false,
            )
            viewOk = isUaaBizSuccess(vHttp, vRes)
            if (!viewOk) {
                viewErr = vRes.optString("message", vRes.toString())
            }
        } else {
            viewErr = "getShareCode 失败: ${scRes.optString("code")} ${scRes.optString("message")}"
        }

        val reportOk = isUaaBizSuccess(r99Http, r99Res)
        val ok = reportOk && (shareCode.isBlank() || viewOk)
        val msg = if (ok) {
            "文章 $articleId 分享+被浏览上报完成" + if (shareCode.isNotBlank()) " (shareCode=${shareCode.take(8)}...)" else ""
        } else {
            "分享上报状态: type99=$reportOk, view=$viewOk $viewErr".trim()
        }
        sessionStore.appendLog(
            SignAttemptLog(
                timestamp = nowStr(),
                action = "自动分享任务",
                endpoint = "/app/v1/task/reporting?type=99",
                success = ok,
                message = msg,
            ),
        )
        return TaskActionResult(ok, "/app/v1/task/reporting -> shareReporting", msg)
    }

    suspend fun performAutoComment(commentText: String, targetArticleId: String? = null): TaskActionResult {
        ensureValidUaaSession()
        val text = commentText.trim().ifBlank {
            resolveCommentPool(sessionStore.load().autoCommentLines).random()
        }
        val picked = if (targetArticleId.isNullOrBlank()) pickRandomExploreArticle() else null
        val articleId = targetArticleId?.trim()?.takeIf { it.isNotBlank() } ?: picked!!.id
        val (_, artRes) = uaaRequest(
            HOST_API_GW_TOC,
            "GET",
            "/app/explore/home-page/article/content/$articleId?typeCode=content",
            includeToken = false,
        )
        val artData = artRes.optJSONObject("data")?.optJSONObject("data") ?: JSONObject()
        val authorId = artData.optString("authorId")
            .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?: picked?.authorId.orEmpty()
        val cover = artData.optString("videoCover")
            .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?: artData.optString("coverUrl")
                .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?: picked?.coverImage.orEmpty()
        val articleTitle = artData.optString("title")
            .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?: picked?.title.orEmpty()

        val body = JSONObject().apply {
            put("content", text)
            put(
                "insideMessage",
                JSONObject().apply {
                    put("accountId", authorId)
                    put(
                        "param",
                        JSONObject().apply {
                            put("contentType", "文章")
                            put("contentTitle", text.take(50))
                            put("baseContent", cover)
                            put("baseType", 1)
                        },
                    )
                },
            )
            put("insideMessageJumpUrl", "pages/exploration/article/index.js?pageCode=LYNKCO_APP_1019&id=$articleId")
        }.toString()

        val path = "/app/explore/home-page/comment/create" +
            "?displayParentId=0&isPublishLocation=false&logicalParentId=0" +
            "&relaCode=$articleId&relaTypeCode=content&pageType=2&additionalRelaCode=undefined"
        val (httpCode, res) = uaaRequest(HOST_API_GW_TOC, "POST", path, bodyJson = body)
        val ok = isUaaBizSuccess(httpCode, res)
        if (ok) {
            val todayStr = LocalDate.now().toString()
            val cur = sessionStore.load()
            if (cur.lastAutoCommentDate != todayStr) {
                sessionStore.save(cur.copy(lastAutoCommentDate = todayStr))
            }
        }
        val titleHint = if (articleTitle.isNotBlank()) "《${articleTitle.take(24)}》($articleId)" else "文章 $articleId"
        val msg = if (ok) {
            val prefix = if (picked != null) "已随机选择" else "已在"
            "$prefix$titleHint 发表评论"
        } else {
            "评论失败 ($titleHint): HTTP $httpCode ${res.optString("code")} ${res.optString("message", res.toString())}"
        }
        sessionStore.appendLog(
            SignAttemptLog(
                timestamp = nowStr(),
                action = "自动评论任务",
                endpoint = "/app/explore/home-page/comment/create",
                success = ok,
                message = msg,
            ),
        )
        return TaskActionResult(ok, "/app/explore/home-page/comment/create", msg, resolvedTargetId = articleId)
    }

    suspend fun performPartnerClockIn(
        targetHbId: String? = null,
        content: String = "环境不错，领克车主到店打卡体验很好！",
        cAmount: Int = 0,
        geetestChallenge: String? = null,
        geetestCertifyId: String? = null,
        eventLinkId: String? = null,
    ): TaskActionResult {
        ensureValidUaaSession()
        val (_, activeRes) = uaaRequest(
            HOST_API_GW_TOC,
            "GET",
            "/app/evaluate/partner/clockIn/rule/active",
            includeToken = false,
        )
        if (!isUaaBizSuccess(200, activeRes) || !activeRes.optBoolean("data", false)) {
            val msg = "当前无进行中的领地伙伴打卡活动: ${activeRes.optString("message", activeRes.toString())}"
            return TaskActionResult(false, "/app/evaluate/partner/clockIn/rule/active", msg)
        }

        var chosenId = targetHbId?.trim().orEmpty()
        var lastCheckMsg = ""
        if (chosenId.isBlank()) {
            val (lCode, listRes) = uaaRequest(
                HOST_API_GW_TOC,
                "GET",
                "/app/explore/partner/list?pageNum=1&pageSize=10",
                includeToken = false,
            )
            val items = listRes.optJSONObject("data")?.optJSONArray("items")
            if (lCode != 200 || items == null || items.length() == 0) {
                throw ApiException("获取领地伙伴列表失败: ${listRes.optString("message", listRes.toString())}", lCode)
            }
            for (i in 0 until items.length()) {
                val p = items.optJSONObject(i) ?: continue
                val pid = p.optString("hbId")
                if (pid.isBlank()) continue
                val (cHttp, cRes) = uaaRequest(
                    HOST_API_GW_TOC,
                    "GET",
                    "/app/evaluate/partner/clockIn/rule/check?hbId=${URLEncoder.encode(pid, "UTF-8")}",
                )
                val cData = cRes.optJSONObject("data")
                if (isUaaBizSuccess(cHttp, cRes) && cData?.optBoolean("available") == true) {
                    chosenId = pid
                    break
                } else {
                    lastCheckMsg = cData?.optString("message").orEmpty().ifBlank { cRes.optString("message") }
                }
            }
            if (chosenId.isBlank()) {
                chosenId = items.optJSONObject(0)?.optString("hbId").orEmpty()
            }
        }
        if (chosenId.isBlank()) {
            return TaskActionResult(false, "/app/evaluate/partner/clockIn/rule/check", "未找到可用领地伙伴: $lastCheckMsg")
        }

        val (dHttp, detRes) = uaaRequest(
            HOST_API_GW_TOC,
            "GET",
            "/app/explore/partner/detail?hbId=${URLEncoder.encode(chosenId, "UTF-8")}",
            includeToken = false,
        )
        val detail = detRes.optJSONObject("data")
        if (dHttp != 200 || detail == null) {
            throw ApiException("获取领地伙伴详情失败: ${detRes.optString("message", detRes.toString())}", dHttp)
        }
        val hbName = detail.optString("hbName")
        val lon = detail.optString("longitude")
        val lat = detail.optString("latitude")
        val city = detail.optString("city")
        val cityCode = detail.optString("cityCode")
        val province = detail.optString("province")
        val provinceCode = detail.optString("provinceCode")

        val (_, contactRes) = uaaRequest(
            HOST_API_GW_TOC,
            "GET",
            "/app/evaluate/partner/contact?contactCodeStatus=1",
            includeToken = false,
        )
        val contactArr = contactRes.optJSONArray("data")
        val dimsArr = org.json.JSONArray()
        if (contactArr != null) {
            for (i in 0 until contactArr.length()) {
                val item = contactArr.optJSONObject(i) ?: continue
                val copy = JSONObject(item.toString()).put("score", 100)
                dimsArr.put(copy)
            }
        }

        val qrUrl = "https://h5.lynkco.com/app-h5/dist/web/pages/club/partners/publishEval/page-publish-eval.html" +
            "?isSign=1&id=$chosenId&scanType=5"
        val riskInfoJson = JSONObject().apply {
            put("scanQRCheckInStoreID", chosenId)
            put("scanQRCheckInStoreName", URLEncoder.encode(hbName, "UTF-8").replace("+", "%20"))
            put("scanQRCheckInStoreQRURL", URLEncoder.encode(qrUrl, "UTF-8").replace("+", "%20"))
            put("scanQRCheckInStoreGPSLongitude", lon)
            put("scanQRCheckInStoreGPSLatitude", lat)
            put("scanQRCheckInTimeStamp", System.currentTimeMillis())
        }.toString()

        val headers = linkedMapOf(
            "use_security" to "true",
            "risk_type" to "3",
        )
        val challengeVal = geetestChallenge?.trim().orEmpty()
        val isValidatedRetry = challengeVal.isNotEmpty()
        if (isValidatedRetry) {
            headers["risk_validate_info"] = riskInfoJson
            headers["challenge"] = challengeVal
            if (!geetestCertifyId.isNullOrBlank()) headers["certifyId"] = geetestCertifyId
            if (!eventLinkId.isNullOrBlank()) headers["eventLinkId"] = eventLinkId
        } else {
            headers["risk_request_info"] = riskInfoJson
        }

        val body = JSONObject().apply {
            put("assessAttachmentDtos", org.json.JSONArray())
            put("objId", chosenId)
            put("bizDesc", hbName)
            put("content", content.trim().ifBlank { "环境不错，领克车主到店打卡体验很好！" })
            put("dimensions", dimsArr)
            put("latitude", lat)
            put("longitude", lon)
            put("city", city)
            put("cityCode", cityCode)
            put("province", province)
            put("provinceCode", provinceCode)
            put("cAmount", cAmount)
        }.toString()

        val postPath = if (isValidatedRetry) {
            "/app/evaluate/partner/clockIn?challenge=${URLEncoder.encode(challengeVal, "UTF-8")}"
        } else {
            "/app/evaluate/partner/clockIn"
        }
        val (httpCode, res) = uaaRequest(
            HOST_API_GW_TOC,
            "POST",
            postPath,
            bodyJson = body,
            extraHeaders = headers,
        )

        val code = res.optString("code")
        if (code == "need.validate.check") {
            val evId = res.optJSONObject("data")?.optString("eventLinkId").orEmpty()
            return TaskActionResult(
                success = false,
                endpointUsed = "/app/evaluate/partner/clockIn",
                message = "领地伙伴打卡触发风控滑块验证，正在唤起极验...",
                needGeetest = true,
                eventLinkId = evId,
                resolvedTargetId = chosenId,
            )
        }

        val ok = isUaaBizSuccess(httpCode, res)
        val msg = if (ok) {
            "领地伙伴打卡成功：$hbName ($chosenId)"
        } else {
            val errTxt = res.optString("message", res.toString())
            "领地伙伴打卡失败 [$hbName]: HTTP $httpCode / $code $errTxt"
        }
        sessionStore.appendLog(
            SignAttemptLog(
                timestamp = nowStr(),
                action = "领地伙伴打卡",
                endpoint = "/app/evaluate/partner/clockIn",
                success = ok,
                message = msg,
            ),
        )
        return TaskActionResult(ok, "/app/evaluate/partner/clockIn", msg, resolvedTargetId = chosenId)
    }

    // ==================== 领券中心与优惠券一键拉取 ====================

    suspend fun fetchAllCenterCoupons(): List<CouponCenterItem> {
        ensureValidUaaSession()
        val byId = linkedMapOf<Long, CouponCenterItem>()

        fun parseCouponItem(obj: JSONObject): CouponCenterItem? {
            val id = obj.optLong("id", 0L)
            if (id <= 0L) return null
            val st = obj.optJSONObject("couponStatusModel")
            val disp = obj.optJSONObject("couponDisplayModel")
            val buttonText = disp?.optString("buttonText").orEmpty()
            val buttonEnabled = disp != null &&
                disp.optInt("buttonType", 0) == 1 &&
                disp.optBoolean("buttonEnabled", false)
            return CouponCenterItem(
                id = id,
                couponCode = obj.optString("couponCode"),
                name = obj.optString("couponProductName").ifBlank { obj.optString("couponName", "优惠券 #$id") },
                typeName = obj.optString("couponTypeName").ifBlank { "优惠券" },
                interestsDesc = obj.optString("showInterestsDesc"),
                couponGetType = obj.optInt("couponGetType", 0),
                integralNumber = obj.optInt("integralNumber", 0),
                remainCount = st?.optInt("countOfGet", 0) ?: 0,
                buttonText = buttonText,
                buttonEnabled = buttonEnabled,
                alreadyGot = st?.optBoolean("flagOfAlreadyGet", false) ?: false,
                flagOfGet = st?.optBoolean("flagOfGet", false) ?: false,
                realReceFlag = obj.optBoolean("realReceFlag", false),
            )
        }

        suspend fun collectQuery(couponType: Long?, flagRecommend: Boolean, sortType: Int) {
            var pageNo = 1
            var cursor = ""
            while (pageNo <= 10) {
                val params = mutableListOf("sortType=$sortType")
                if (flagRecommend) {
                    params.add("flagOfRecommend=true")
                } else if (couponType != null) {
                    params.add("couponType=$couponType")
                }
                params.add("pageNo=$pageNo")
                params.add("pageSize=20")
                params.add("backgroundUrlVersion=2")
                if (pageNo > 1 && cursor.isNotBlank()) {
                    params.add("nextCursor=${URLEncoder.encode(cursor, "UTF-8")}")
                }
                val (code, res) = uaaRequest(
                    HOST_API_GW_TOC,
                    "POST",
                    "/app/coupon/list?${params.joinToString("&")}",
                    bodyJson = "{}",
                )
                if (!isUaaBizSuccess(code, res)) break
                val dataObj = res.optJSONObject("data") ?: break
                val rows = dataObj.optJSONArray("data") ?: break
                for (i in 0 until rows.length()) {
                    val itemObj = rows.optJSONObject(i) ?: continue
                    val parsed = parseCouponItem(itemObj) ?: continue
                    byId.putIfAbsent(parsed.id, parsed)
                }
                cursor = dataObj.optString("nextCursor")
                val total = dataObj.optInt("total", 0)
                if (rows.length() == 0 || pageNo * 20 >= total) break
                pageNo++
            }
        }

        collectQuery(null, true, 3)

        val (catCode, catRes) = uaaRequest(HOST_API_GW_TOC, "POST", "/app/coupon/type/list", bodyJson = "{}")
        if (isUaaBizSuccess(catCode, catRes)) {
            val cats = catRes.optJSONArray("data")
            if (cats != null) {
                for (i in 0 until cats.length()) {
                    val cat = cats.optJSONObject(i) ?: continue
                    val count = cat.optInt("couponCount", 0)
                    val cid = cat.optLong("id", -1L)
                    if (count > 0 && cid >= 0L) {
                        collectQuery(cid, false, 1)
                    }
                }
            }
        }

        return byId.values.toList()
    }

    suspend fun pullAllFreeCoupons(): CouponPullSummary {
        val items = fetchAllCenterCoupons()
        val paidCount = items.count { it.isPaidPoints }
        val eligible = items.filter { it.couponGetType == 1 && it.isFreeClaimable }

        var claimedCount = 0
        var failedCount = 0
        var ineligibleCount = 0
        val claimedNames = mutableListOf<String>()
        val failedMessages = mutableListOf<String>()

        for (item in eligible) {
            val encodedCode = URLEncoder.encode(item.couponCode, "UTF-8")
            val (httpCode, res) = uaaRequest(
                HOST_API_GW_TOC,
                "POST",
                "/app/coupon/receive?couponId=${item.id}&couponCode=$encodedCode",
                bodyJson = "{}",
            )
            if (isUaaBizSuccess(httpCode, res)) {
                claimedCount++
                claimedNames.add(item.name)
            } else {
                val errMsg = res.optString("message", "HTTP $httpCode")
                if (errMsg.contains("条件")) {
                    ineligibleCount++
                } else {
                    failedCount++
                    failedMessages.add("${item.name}: $errMsg")
                }
            }
        }

        val summaryMsg = when {
            eligible.isEmpty() ->
                "共扫描 ${items.size} 张在架优惠券，当前没有新的免费可领券（已跳过积分兑换券 ${paidCount} 张）"
            claimedCount == 0 && ineligibleCount > 0 && failedCount == 0 ->
                "共扫描 ${items.size} 张在架优惠券，暂无符合当前账号/车型条件的免费新券（已跳过条件不符 $ineligibleCount 张、积分券 $paidCount 张）"
            failedCount == 0 && ineligibleCount == 0 ->
                "已领取 $claimedCount/${eligible.size} 张免费优惠券：${claimedNames.joinToString("、")}（跳过积分券 ${paidCount} 张）"
            failedCount == 0 ->
                "已领取 $claimedCount 张免费优惠券（另 $ineligibleCount 张不符合账号/车型条件、$paidCount 张积分券已跳过）"
            else ->
                "免费券领取完成：成功 $claimedCount 张，失败 $failedCount 张（${failedMessages.take(2).joinToString("；")}）"
        }

        sessionStore.appendLog(
            SignAttemptLog(
                timestamp = nowStr(),
                action = "优惠券一键拉取",
                endpoint = "/app/coupon/receive",
                success = failedCount == 0 || claimedCount > 0,
                message = summaryMsg,
            ),
        )

        return CouponPullSummary(
            scannedTotal = items.size,
            freeEligibleCount = eligible.size,
            claimedCount = claimedCount,
            failedCount = failedCount,
            skippedPaidCount = paidCount,
            message = summaryMsg,
        )
    }

    private fun isUaaBizSuccess(httpCode: Int, res: JSONObject): Boolean {
        if (httpCode != 200) return false
        val code = res.optString("code")
        return code == "200" || code == "success" || res.optBoolean("success", false)
    }

    private fun extractSignRewardSummary(data: JSONObject?): String {
        if (data == null) return ""
        val parts = mutableListOf<String>()
        if (data.has("continueDays")) parts.add("连续${data.optInt("continueDays")}天")
        if (data.has("point") && !data.isNull("point")) parts.add("积分+${data.opt("point")}")
        return if (parts.isEmpty()) "" else "(${parts.joinToString(", ")})"
    }

    // ==================== Full Dashboard Collector ====================

    suspend fun collectDashboard(): DashboardData = coroutineScope {
        val userProbe = ensureValidUaaSession()
        val userData = userProbe.optJSONObject("data") ?: JSONObject()

        val ownerDeferred = async { uaaRequest(HOST_APP_SERVICES, "GET", "/app/setUp/check/car/owner").second }
        val countDeferred = async { uaaRequest(HOST_API_GW_TOC, "GET", "/app/setUp/all/count").second }
        val memberDeferred = async { uaaRequest(HOST_API_GW_TOC, "GET", "/app/member/service/memberInFo").second }
        val energyDeferred = async { uaaRequest(HOST_API_GW_TOC, "GET", "/app/energy/myEnergy").second }
        val expireDeferred = async { uaaRequest(HOST_API_GW_TOC, "GET", "/app/energy/expire").second }
        val dayDeferred = async { uaaRequest(HOST_API_GW_TOC, "GET", "/up/api/v1/user/sign/day/info").second }
        val contDeferred = async { uaaRequest(HOST_API_GW_TOC, "GET", "/up/api/v1/userReward/getContinueDaysAndSignCard").second }
        val taskDeferred = async { uaaRequest(HOST_API_GW_TOC, "GET", "/up/api/v1/userReward/getTaskList").second }
        val colEnergyDeferred = async { uaaRequest(HOST_API_GW_TOC, "GET", "/up/api/v1/user/collection/detail/energy").second }
        val colPointDeferred = async { uaaRequest(HOST_API_GW_TOC, "GET", "/up/api/v1/user/collection/detail/point").second }

        val ym = YearMonth.now()
        val calBody = JSONObject().apply {
            put("startDate", ym.atDay(1).toString())
            put("endDate", ym.atEndOfMonth().toString())
        }.toString()
        val calDeferred = async { uaaRequest(HOST_API_GW_TOC, "POST", "/up/api/v1/user/sign/sign/info", bodyJson = calBody).second }

        val ownerRes = ownerDeferred.await()
        val countData = countDeferred.await().optJSONObject("data") ?: JSONObject()
        val memberData = memberDeferred.await().optJSONObject("data") ?: JSONObject()
        val levelVo = memberData.optJSONObject("accountLevelVo") ?: JSONObject()
        val energyData = energyDeferred.await().optJSONObject("data") ?: JSONObject()
        val expireData = expireDeferred.await().optJSONObject("data") ?: JSONObject()
        val dayData = dayDeferred.await().optJSONObject("data") ?: JSONObject()
        val contData = contDeferred.await().optJSONObject("data") ?: JSONObject()
        val taskRes = taskDeferred.await()
        val colEnergyRes = colEnergyDeferred.await()
        val colPointRes = colPointDeferred.await()
        val calData = calDeferred.await().optJSONObject("data") ?: JSONObject()

        // 官方字段语义（与 APK MineFragment / H5 user-task 一致）：
        // - 能量体 == 成长值 == all/count.growth（H5「能量体总数」取 energy/my/growth.accountLevelVo.growth）
        // - /app/energy/myEnergy 虽名为 energy，返回的 point/expirePoint/incomePoint 实为 Co 积分
        //   余额/即将过期/累计获得（官方 H5「Co积分总数」取 data.point）
        val profile = UserProfile(
            id = userData.optString("id"),
            displayName = userData.optString("displayName", "领克车主"),
            mobile = userData.optString("mobile"),
            avatarUrl = userData.optString("avatarUrl"),
            isCarOwner = ownerRes.optBoolean("data", false),
            levelName = levelVo.optString("name", "-"),
            growth = countData.optInt("growth", levelVo.optInt("growth", 0)),
            pointBalance = countData.optString("pointBalance", energyData.optString("point", "0")),
            pointIncome = energyData.optString("incomePoint", "0"),
            couponCount = countData.optString("couponCount", "0"),
            medalCount = countData.optInt("medalCount", 0),
            expirePoint = expireData.opt("point")?.toString() ?: "0",
            expireDate = expireData.optString("expriedDate"),
        )

        val signToday = SignDayStatus(
            date = dayData.optString("date", LocalDate.now().toString()),
            signStatus = dayData.optInt("signStatus", 0),
        )
        val continueInfo = ContinueSignInfo(
            continueDays = contData.optInt("continueDays", 0),
            signCardNumber = contData.optInt("signCardNumber", 0),
        )

        val taskArr = taskRes.optJSONArray("data")
        val tasks = buildList {
            if (taskArr != null) {
                for (i in 0 until taskArr.length()) {
                    val item = taskArr.optJSONObject(i) ?: continue
                    val rwArr = item.optJSONArray("rewardContent")
                    val rewards = buildList {
                        if (rwArr != null) {
                            for (j in 0 until rwArr.length()) {
                                add(rwArr.optString(j))
                            }
                        }
                    }
                    add(
                        SignTaskItem(
                            taskName = item.optString("taskName"),
                            taskProcess = item.optString("taskProcess"),
                            rewardContent = rewards,
                        ),
                    )
                }
            }
        }

        val accountTasks = buildList {
            for ((colLabel, colJson) in listOf("能量" to colEnergyRes, "积分" to colPointRes)) {
                val cats = colJson.optJSONObject("data")?.optJSONArray("catalogueList") ?: continue
                for (i in 0 until cats.length()) {
                    val cat = cats.optJSONObject(i) ?: continue
                    val catName = cat.optString("catalogueName")
                    val list = cat.optJSONArray("taskList") ?: continue
                    for (j in 0 until list.length()) {
                        val t = list.optJSONObject(j) ?: continue
                        val rw = t.optString("rewardExplain").ifBlank { t.optString("pointExplain") }
                        add(
                            AccountTaskItem(
                                collectionType = colLabel,
                                catalogueName = catName,
                                taskId = t.optInt("taskId"),
                                taskName = t.optString("taskName"),
                                taskStatus = t.optInt("taskStatus", 0),
                                rewardText = rw,
                                taskExplain = t.optString("taskExplain"),
                            ),
                        )
                    }
                }
            }
        }

        val monthCalendar = sortedMapOf<String, Int>()
        val keys = calData.keys()
        while (keys.hasNext()) {
            val dateKey = keys.next()
            val item = calData.optJSONObject(dateKey)
            if (item != null) {
                monthCalendar[dateKey] = item.optInt("signStatus", 0)
            }
        }

        // Collect GRIC vehicles & live telemetry (isolated error handling so UAA dashboard still shows if GRIC fails)
        var gricError: String? = null
        val vehicles = try {
            ensureValidGricSession()
            val (fCode, favRes) = gricRequest(
                "GET",
                "$GRIC_HOST_AUTH/ms-vehicle-core/api/v1.0/vehicle/favorite-vehicles",
            )
            if (fCode != 200 || favRes.optString("code") != "0") {
                throw ApiException("查询车辆失败: ${favRes.optString("msg", favRes.toString())}", fCode, favRes.optString("code"))
            }
            val arr = favRes.optJSONArray("data")
            val result = mutableListOf<Pair<VehicleInfo, VehicleStatus?>>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val vObj = arr.optJSONObject(i) ?: continue
                    val baseVeh = VehicleInfo(
                        vin = vObj.optString("vin"),
                        plateNo = vObj.optString("plateNo"),
                        nickName = vObj.optString("nickName"),
                        modelName = vObj.optString("modelName"),
                        seriesName = vObj.optString("seriesName"),
                        seriesCode = vObj.optString("seriesCode", "BX11-B1"),
                        tspHost = vObj.optString("tspHost", GRIC_HOST_DEFAULT_TSP).trimEnd('/'),
                        tspPlatform = vObj.optInt("tspPlatform", 2),
                        colorName = vObj.optString("colorName"),
                        skuImg = vObj.optString("skuImg"),
                    )
                    if (baseVeh.vin.isBlank()) continue

                    val detDef = async {
                        gricRequest("GET", "${baseVeh.tspHost}/ms-vehicle-account/api/v1.0/vehicle-detail?os=1", vehicle = baseVeh).second
                    }
                    val stDef = async {
                        gricRequest("GET", "${baseVeh.tspHost}/ms-vehicle-status/api/v2.0/vehicle/status/latest?latest=&target=new", vehicle = baseVeh).second
                    }
                    val msgDef = async {
                        gricRequest("GET", "${baseVeh.tspHost}/ms-app-message-center/api/v2.0/car/message/messageCount", vehicle = baseVeh).second
                    }

                    val detData = detDef.await().optJSONObject("data")
                    val fullVeh = baseVeh.copy(
                        tboxId = detData?.optString("tboxId").orEmpty(),
                        iccid = detData?.optString("iccid").orEmpty(),
                    )
                    val stData = stDef.await().optJSONObject("data")
                    val msgData = msgDef.await().optJSONObject("data")
                    val status = parseVehicleStatus(stData, msgData)
                    result.add(fullVeh to status)
                }
            }
            result
        } catch (t: Throwable) {
            gricError = t.message ?: "车况获取失败"
            emptyList()
        }

        DashboardData(
            refreshedAt = nowStr(),
            profile = profile,
            signToday = signToday,
            continueInfo = continueInfo,
            tasks = tasks,
            accountTasks = accountTasks,
            monthCalendar = monthCalendar,
            vehicles = vehicles,
            gricError = gricError,
        )
    }

    private fun parseVehicleStatus(st: JSONObject?, msg: JSONObject?): VehicleStatus? {
        if (st == null) return null
        val running = st.optJSONObject("runningStatus") ?: JSONObject()
        val basic = st.optJSONObject("basic") ?: JSONObject()
        val pos = basic.optJSONObject("position")
        val maint = st.optJSONObject("additionalMaintenanceStatus") ?: JSONObject()
        val safety = st.optJSONObject("drivingSafetyStatus") ?: JSONObject()
        val climate = st.optJSONObject("climateStatus") ?: JSONObject()

        val allLocked = safety.optString("doorLockStatusDriver") == "1" &&
            safety.optString("doorLockStatusPassenger") == "1" &&
            safety.optString("doorLockStatusDriverRear") == "1" &&
            safety.optString("doorLockStatusPassengerRear") == "1"

        return VehicleStatus(
            updateTimeMs = st.optString("updateTime").toLongOrNull() ?: 0L,
            fuelLevelPct = running.optString("fuelLevel", "-"),
            distanceToEmptyKm = basic.optString("distanceToEmpty", "-"),
            odometerKm = maint.optString("odometer", "-"),
            aveFuelConsumption = running.optString("aveFuelConsumption", "-"),
            batteryVoltage = maint.optString("voltage", "-"),
            engineStatus = basic.optString("engineStatus", "-"),
            interiorTemp = climate.optString("interiorTemp", "-"),
            tyreDriver = maint.optString("tyreStatusDriver", "-"),
            tyrePassenger = maint.optString("tyreStatusPassenger", "-"),
            tyreDriverRear = maint.optString("tyreStatusDriverRear", "-"),
            tyrePassengerRear = maint.optString("tyreStatusPassengerRear", "-"),
            doorLockAllClosed = allLocked,
            parkBrakeOn = safety.optString("electricParkBrakeStatus") == "1",
            latitude = pos?.optDouble("latitude")?.takeIf { !it.isNaN() },
            longitude = pos?.optDouble("longitude")?.takeIf { !it.isNaN() },
            alarmsUnread = msg?.optInt("alarmsUnreadTotal", 0) ?: 0,
            remindsUnread = msg?.optInt("remindUnreadTotal", 0) ?: 0,
            totalUnread = msg?.optInt("unreadTotal", 0) ?: 0,
        )
    }

    companion object {
        const val HOST_APP_SERVICES = "https://app-services.lynkco.com.cn"
        const val HOST_API_GW_TOC = "https://app-api-gw-toc.lynkco.com"
        const val GRIC_HOST_AUTH = "https://gric-api.geely.com"
        const val GRIC_HOST_DEFAULT_TSP = "https://gric-hf-api.geely.com"
        const val LYNKCO_TENANT_ID = "569001643002"

        val DEFAULT_COMMENT_POOL: List<String> = listOf(
            "领克设计质感在线，日常出行好伙伴！",
            "分享很用心，给领克车主点赞！",
            "拍得真不错，领克的颜值和质感一直很能打。",
            "实用分享已收藏，祝一路平安顺畅！",
            "领克社区氛围真好，来支持一下精彩内容！",
            "细节体验写得很真实，感谢车友分享！",
        )

        internal fun resolveCommentPool(customLines: String): List<String> {
            val custom = customLines
                .lines()
                .map { it.trim() }
                .filter { it.isNotBlank() }
            return if (custom.isNotEmpty()) custom else DEFAULT_COMMENT_POOL
        }

        internal fun parseValidExploreArticles(items: JSONArray?): List<ExploreArticleItem> {
            if (items == null) return emptyList()
            val out = mutableListOf<ExploreArticleItem>()
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                if (obj.isNull("id")) continue
                val id = obj.optString("id").trim()
                if (id.isBlank() || id.equals("null", ignoreCase = true)) continue
                val title = if (obj.isNull("title")) "" else obj.optString("title").trim()
                val author = if (obj.isNull("author")) "" else obj.optString("author").trim()
                val authorId = if (obj.isNull("authorId")) "" else obj.optString("authorId").trim()
                val coverImage = if (obj.isNull("coverImage")) "" else obj.optString("coverImage").trim()
                out.add(
                    ExploreArticleItem(
                        id = id,
                        title = title,
                        author = author,
                        authorId = authorId,
                        coverImage = coverImage,
                    ),
                )
            }
            return out
        }
    }
}
