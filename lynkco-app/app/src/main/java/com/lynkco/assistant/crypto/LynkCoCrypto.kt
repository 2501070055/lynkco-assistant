package com.lynkco.assistant.crypto

import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 领克 APP 双网关签名与加密工具：
 * 1. UAA 网关：AliCloud API Gateway HmacSHA256 (X-Ca-Key=204644386)
 * 2. GRIC v2.1 网关：HMAC-SHA256 + AES/CBC/PKCS5Padding VIN 加密
 */
object LynkCoCrypto {
    // ===== UAA H5 Gateway =====
    const val UAA_APP_KEY = "204644386"
    private const val UAA_APP_SECRET = "QCl7udM3PB9cOIOwquwPglikFQnzJRsX"
    private const val UAA_SIG_METHOD = "HmacSHA256"

    // ===== UAA Native Gateway (KeyVault SWGeelyCode) =====
    const val NATIVE_UAA_APP_KEY = "203760416"
    private const val NATIVE_UAA_APP_SECRET = "e1msl9aqd101gfcjpo873hrs5jg752og"
    const val NATIVE_UAA_APPCODE = "SWGeelyCode"
    const val NATIVE_UAA_USER_AGENT = "ALIYUN-ANDROID-UA"
    const val SIGN_IN_SCENE_CODE = "SIGN_IN"
    const val SIGN_IN_SCENE_PARAMS = """{"path":"/sign/upgrade/secured"}"""
    private val UAA_SIGN_ORDER = listOf(
        "X-Ca-Key",
        "X-Ca-Nonce",
        "X-Ca-Signature-Method",
        "X-Ca-Timestamp",
    )
    const val UAA_SIG_HEADERS_VALUE = "X-Ca-Key,X-Ca-Timestamp,X-Ca-Nonce,X-Ca-Signature-Method"

    // ===== GRIC Gateway v2.1 =====
    const val GRIC_APP_ID = "GEELYCNCH001M0001"
    const val GRIC_SIGN_VERSION = "2.1"
    private const val GRIC_APP_SECRET = "e70024ed24bda3cbd4a6295ed3fac5aa"
    private const val GRIC_AES_KEY = "2cd8bafdd1c4789a"
    private const val GRIC_AES_IV = "765a61ce8a29a2e1"

    // ===== UAA Password Login AesCrypto =====
    private const val LOGIN_PWD_AES_KEY = "db2139561c9fe068"
    private const val LOGIN_PWD_AES_IV = "db2139561c9fe068"

    private val GRIC_TO_BE_SIGNED_HEADERS = setOf(
        "x-app-id",
        "x-api-signature-nonce",
        "x-timestamp",
        "x-api-signature-version",
        "x-project-id",
        "authorization",
        "accept-language",
        "x-device-id",
        "x-platform",
        "x-app-version",
        "x-ota-version",
        "x-device-brand",
        "x-device-model",
        "x-device-os-version",
        "x-vehicle-identifier",
        "x-vehicle-brand",
        "x-vehicle-series",
        "x-vehicle-model",
        "x-tsp-platform",
        "x-tenant-id",
        "x-sales-platform",
    )

    data class UaaSignedHeaders(
        val headers: Map<String, String>,
        val stringToSign: String,
    )

    fun buildUaaSignature(
        method: String,
        urlPath: String,
        timestampMs: String = System.currentTimeMillis().toString(),
        nonce: String = UUID.randomUUID().toString(),
        contentType: String = "application/json",
        accept: String = "*/*",
    ): UaaSignedHeaders {
        val hdr = mapOf(
            "X-Ca-Key" to UAA_APP_KEY,
            "X-Ca-Nonce" to nonce,
            "X-Ca-Signature-Method" to UAA_SIG_METHOD,
            "X-Ca-Timestamp" to timestampMs,
        )
        val signedPath = normalizeUaaPath(urlPath)
        val parts = buildList {
            add(method.uppercase())
            add(accept)
            add("")
            add(contentType)
            add("")
            for (k in UAA_SIGN_ORDER) {
                add("$k:${hdr.getValue(k)}")
            }
            add(signedPath)
        }
        val stringToSign = parts.joinToString("\n")
        val signature = hmacSha256Base64(UAA_APP_SECRET, stringToSign)

        val out = LinkedHashMap<String, String>()
        out.putAll(hdr)
        out["X-Ca-Signature-Headers"] = UAA_SIG_HEADERS_VALUE
        out["X-Ca-Signature"] = signature
        out["Content-Type"] = contentType
        out["Accept"] = accept
        return UaaSignedHeaders(out, stringToSign)
    }

    /**
     * 原生 APP (SWGeelyCode / X-Ca-Key=203760416) 的 AliCloud 网关签名。
     * 用于 `/app/signature/secret`、`/up/api/v1/user/sign/upgrade/secured`、`/up/api/v1/user/sign/upgrade` 等仅放行原生端的接口。
     */
    fun buildNativeUaaSignature(
        method: String,
        urlPath: String,
        token: String = "",
        bodyBytes: ByteArray? = null,
        timestampMs: String = System.currentTimeMillis().toString(),
        nonce: String = UUID.randomUUID().toString(),
        rfc1123Date: String = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC)),
    ): UaaSignedHeaders {
        val upperMethod = method.uppercase()
        val accept = "application/json; charset=utf-8"
        val hasBody = bodyBytes != null
        val contentType = if (hasBody) {
            "application/json; charset=utf-8"
        } else {
            "application/x-www-form-urlencoded; charset=utf-8"
        }
        val contentMd5 = if (bodyBytes != null) {
            val md5 = MessageDigest.getInstance("MD5").digest(bodyBytes)
            Base64.getEncoder().encodeToString(md5)
        } else {
            ""
        }

        val signedHeaders = sortedMapOf(
            "x-ca-appcode" to NATIVE_UAA_APPCODE,
            "x-ca-key" to NATIVE_UAA_APP_KEY,
            "x-ca-nonce" to nonce,
            "x-ca-timestamp" to timestampMs,
        )
        if (token.isNotBlank()) {
            signedHeaders["token"] = token
        }

        val sigHeaderNames = signedHeaders.keys.joinToString(",")
        val signedPath = normalizeUaaPath(urlPath)
        val parts = buildList {
            add(upperMethod)
            add(accept)
            add(contentMd5)
            add(contentType)
            add(rfc1123Date)
            for ((k, v) in signedHeaders) {
                add("$k:$v")
            }
            add(signedPath)
        }
        val stringToSign = parts.joinToString("\n")
        val signature = hmacSha256Base64(NATIVE_UAA_APP_SECRET, stringToSign)

        val out = LinkedHashMap<String, String>()
        out["Accept"] = accept
        out["Content-Type"] = contentType
        if (contentMd5.isNotEmpty()) {
            out["Content-MD5"] = contentMd5
        }
        out["Date"] = rfc1123Date
        out["Ca_version"] = "1"
        out["User-Agent"] = NATIVE_UAA_USER_AGENT
        out["X-Ca-Appcode"] = NATIVE_UAA_APPCODE
        out["X-Ca-Key"] = NATIVE_UAA_APP_KEY
        out["X-Ca-Nonce"] = nonce
        out["X-Ca-Timestamp"] = timestampMs
        out["X-Ca-Signature-Headers"] = sigHeaderNames
        out["X-Ca-Signature"] = signature
        if (token.isNotBlank()) {
            out["token"] = token
        }
        return UaaSignedHeaders(out, stringToSign)
    }

    /**
     * KeyVault `signDynamic` 场景动态防重放签名 (`X-Signature`)：
     * `SHA-256("${timestampMs}|${nonce}|${sceneParams}|${sceneCode}|${dynamicSecret}")` 小写 hex。
     */
    fun buildSceneSignature(
        sceneCode: String,
        timestampMs: String,
        nonce: String,
        sceneParams: String,
        dynamicSecret: String,
    ): String {
        val raw = "$timestampMs|$nonce|$sceneParams|$sceneCode|$dynamicSecret"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun normalizeUaaPath(urlPath: String): String {
        val qIdx = urlPath.indexOf('?')
        if (qIdx == -1) return urlPath
        val path = urlPath.substring(0, qIdx)
        val rawQuery = urlPath.substring(qIdx + 1)
        if (rawQuery.isEmpty()) return path

        val map = sortedMapOf<String, MutableList<String>>()
        for (segment in rawQuery.split('&')) {
            if (segment.isEmpty()) continue
            val eqIdx = segment.indexOf('=')
            val key = if (eqIdx == -1) segment else segment.substring(0, eqIdx)
            val valRaw = if (eqIdx == -1) "" else segment.substring(eqIdx + 1)
            val decodedKey = URLDecoder.decode(key, StandardCharsets.UTF_8.name())
            val decodedVal = URLDecoder.decode(valRaw, StandardCharsets.UTF_8.name())
            map.getOrPut(decodedKey) { mutableListOf() }.add(decodedVal)
        }
        if (map.isEmpty()) return path
        val pairs = mutableListOf<String>()
        for ((k, vals) in map) {
            for (v in vals) {
                pairs.add(if (v.isEmpty()) k else "$k=$v")
            }
        }
        return "$path?${pairs.joinToString("&")}"
    }

    fun encryptVin(vin: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        val keySpec = SecretKeySpec(GRIC_AES_KEY.toByteArray(StandardCharsets.US_ASCII), "AES")
        val ivSpec = IvParameterSpec(GRIC_AES_IV.toByteArray(StandardCharsets.US_ASCII))
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, ivSpec)
        val encrypted = cipher.doFinal(vin.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
    }

    /**
     * 对应 APK `com.lynkco.user.utils.AesCrypto.encrypt`:
     * 使用 AES/CBC/PKCS5Padding (PKCS7) 对明文密码加密并输出小写十六进制字符串。
     */
    fun encryptLoginPassword(plainPassword: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        val keySpec = SecretKeySpec(LOGIN_PWD_AES_KEY.toByteArray(StandardCharsets.UTF_8), "AES")
        val ivSpec = IvParameterSpec(LOGIN_PWD_AES_IV.toByteArray(StandardCharsets.UTF_8))
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, ivSpec)
        val encrypted = cipher.doFinal(plainPassword.toByteArray(StandardCharsets.UTF_8))
        return encrypted.joinToString("") { "%02x".format(it) }
    }

    fun base64Utf8(text: String): String {
        return Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))
    }

    /**
     * 精确复现 GLSignatureCalculator.computeSignature 的 GRIC v2.1 签名实现。
     */
    fun buildGricSignature(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyJson: String? = null,
    ): Pair<String, String> {
        val headerBuilder = StringBuilder()
        headers.entries
            .mapNotNull { (k, v) ->
                val lower = k.lowercase()
                if (lower in GRIC_TO_BE_SIGNED_HEADERS) lower to v else null
            }
            .sortedBy { it.first }
            .forEach { (lower, v) ->
                if (lower == "authorization" && v.isEmpty()) return@forEach
                headerBuilder.append(lower).append(':').append(v).append('\n')
            }

        val comIdx = url.indexOf(".com")
        val afterCom = if (comIdx != -1) url.substring(comIdx + 4) else URI(url).rawPath
        val qIdx = afterCom.indexOf('?')
        val path: String
        var queryPart = ""
        if (qIdx != -1) {
            path = afterCom.substring(0, qIdx)
            val qs = afterCom.substring(qIdx + 1)
            val kv = sortedMapOf<String, String>()
            for (seg in qs.split('&')) {
                val eq = seg.indexOf('=')
                if (eq != -1) {
                    kv[seg.substring(0, eq)] = seg.substring(eq + 1)
                }
            }
            if (kv.isNotEmpty()) {
                queryPart = kv.entries.joinToString("&") { (qk, qv) ->
                    val normVal = qv.replace("*", "%2A")
                        .replace("%2F", "/")
                        .replace("%3F", "?")
                    "$qk=$normVal"
                } + "\n"
            }
        } else {
            path = afterCom
        }

        var bodyPart = ""
        if (bodyJson != null) {
            val contentType = headers.entries.firstOrNull { it.key.equals("content-type", ignoreCase = true) }?.value.orEmpty()
            if (contentType.contains("application/json", ignoreCase = true)) {
                val compact = compactJsonPreservingOrder(bodyJson)
                val md5Bytes = MessageDigest.getInstance("MD5")
                    .digest(compact.toByteArray(StandardCharsets.UTF_8))
                bodyPart = Base64.getEncoder().encodeToString(md5Bytes) + "\n"
            }
        }

        val stringToSign = "${headerBuilder}${queryPart}${bodyPart}${method.uppercase()}\n$path"
        val signature = hmacSha256Base64(GRIC_APP_SECRET, stringToSign)
        return signature to stringToSign
    }

    /**
     * 去除 JSON 词法空白（等价于 Gson().disableHtmlEscaping().toJson(JsonParser.parseString(s)) 的紧缩输出，保留键顺序）。
     */
    internal fun compactJsonPreservingOrder(raw: String): String {
        val sb = StringBuilder(raw.length)
        var inString = false
        var escaped = false
        for (ch in raw) {
            if (inString) {
                sb.append(ch)
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> {
                        inString = true
                        sb.append(ch)
                    }
                    ' ', '\t', '\r', '\n' -> Unit
                    else -> sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    fun decodeJwtPayload(jwt: String): JSONObject? {
        val parts = jwt.split('.')
        if (parts.size < 2) return null
        return runCatching {
            val bytes = Base64.getUrlDecoder().decode(parts[1])
            JSONObject(String(bytes, StandardCharsets.UTF_8))
        }.getOrNull()
    }

    private fun hmacSha256Base64(secret: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal(data.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(digest)
    }
}
