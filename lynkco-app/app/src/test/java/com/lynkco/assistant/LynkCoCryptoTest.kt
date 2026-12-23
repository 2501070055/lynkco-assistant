package com.lynkco.assistant

import com.lynkco.assistant.crypto.LynkCoCrypto
import com.lynkco.assistant.data.LynkCoSession
import com.lynkco.assistant.network.LynkCoApiClient
import com.lynkco.assistant.ui.buildSessionJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LynkCoCryptoTest {

    @Test
    fun aesEncryptVinMatchesExpectedVector() {
        val got = LynkCoCrypto.encryptVin("L6T00000000000001")
        assertEquals("1pcfFzcUzGo/mjRlOuwYNhiWV+rO5JqoRqmf1o+YNYc=", got)
    }

    @Test
    fun gricPostSignatureMatchesExpectedVector() {
        val headers = mapOf(
            "X-TENANT-ID" to "LYNKCO",
            "X-PLATFORM" to "Android",
            "X-SALES-PLATFORM" to "LYNKCO",
            "X-DEVICE-BRAND" to "xiaomi",
            "X-DEVICE-MODEL" to "24122RKC7C",
            "X-DEVICE-OS-VERSION" to "Android 15 (API 35)",
            "X-APP-VERSION" to "4.3.1",
            "X-APP-ID" to "GEELYCNCH001M0001",
            "ACCEPT" to "application/json; charset=UTF-8",
            "Content-Type" to "application/json; charset=UTF-8",
            "ACCEPT-LANGUAGE" to "zh_CN",
            "X-API-SIGNATURE-VERSION" to "2.1",
            "X-API-SIGNATURE-NONCE" to "42192fcd-37ad-40a3-afa3-98767dd6e962",
            "X-TIMESTAMP" to "1797222293248",
            "X-DEVICE-ID" to "00000000-0000-4000-8000-000000000002",
        )
        val (sig, _) = LynkCoCrypto.buildGricSignature(
            method = "POST",
            url = "https://gric-api.geely.com/ms-midground-user/api/v1.0/user/auth/get/token",
            headers = headers,
            bodyJson = """{"authCode":"1000000000000000000","identityType":"1"}""",
        )
        assertEquals("HKJlxiGEolWkIq4qrgjS+wKC+NLIUQcxJjnQUejDMe8=", sig)
    }

    @Test
    fun gricGetWithQuerySignatureNormalizesQuery() {
        val headers = mapOf(
            "X-TENANT-ID" to "LYNKCO",
            "X-PLATFORM" to "Android",
            "X-SALES-PLATFORM" to "LYNKCO",
            "X-DEVICE-BRAND" to "xiaomi",
            "X-DEVICE-MODEL" to "24122RKC7C",
            "X-DEVICE-OS-VERSION" to "Android 15 (API 35)",
            "X-APP-VERSION" to "4.3.1",
            "X-APP-ID" to "GEELYCNCH001M0001",
            "ACCEPT" to "application/json; charset=UTF-8",
            "Content-Type" to "application/json; charset=UTF-8",
            "ACCEPT-LANGUAGE" to "zh_CN",
            "AUTHORIZATION" to "",
            "X-API-SIGNATURE-VERSION" to "2.1",
            "X-API-SIGNATURE-NONCE" to "9babaa88-5d84-4ae2-a03c-bb4967f399ad",
            "X-TIMESTAMP" to "1797222447957",
            "X-DEVICE-ID" to "00000000-0000-4000-8000-000000000002",
            "X-VEHICLE-IDENTIFIER" to "1pcfFzcUzGo/mjRlOuwYNhiWV+rO5JqoRqmf1o+YNYc=",
            "X-VEHICLE-BRAND" to "LYNKCO",
            "X-VEHICLE-SERIES" to "QlgxMS1CMQ==",
            "X-TSP-PLATFORM" to "2",
        )
        val (sig, sts) = LynkCoCrypto.buildGricSignature(
            method = "GET",
            url = "https://gric-hf-api.geely.com/ms-vehicle-status/api/v2.0/vehicle/status/latest?latest=&target=new",
            headers = headers,
            bodyJson = null,
        )
        assertTrue(sts.contains("latest=&target=new\nGET\n/ms-vehicle-status/api/v2.0/vehicle/status/latest"))
        assertTrue(sig.isNotBlank())
    }

    @Test
    fun uaaSignatureNormalizesQueryAndBlankPlaceholders() {
        val signed = LynkCoCrypto.buildUaaSignature(
            method = "GET",
            urlPath = "/up/api/v1/user/sign/day/info?b=2&a=1",
            timestampMs = "1700000000000",
            nonce = "nonce-1",
        )
        val expectedSts = listOf(
            "GET",
            "*/*",
            "",
            "application/json",
            "",
            "X-Ca-Key:204644386",
            "X-Ca-Nonce:nonce-1",
            "X-Ca-Signature-Method:HmacSHA256",
            "X-Ca-Timestamp:1700000000000",
            "/up/api/v1/user/sign/day/info?a=1&b=2",
        ).joinToString("\n")
        assertEquals(expectedSts, signed.stringToSign)
        assertEquals("X-Ca-Key,X-Ca-Timestamp,X-Ca-Nonce,X-Ca-Signature-Method", signed.headers["X-Ca-Signature-Headers"])
    }

    @Test
    fun aesEncryptLoginPasswordOutputsLowerHex() {
        val hex = LynkCoCrypto.encryptLoginPassword("TestPwd123")
        assertEquals(32, hex.length)
        assertTrue(hex.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun nativeUaaGetSignatureMatchesExpectedVector() {
        val signed = LynkCoCrypto.buildNativeUaaSignature(
            method = "GET",
            urlPath = "/up/api/v1/user/sign/day/info",
            token = "bearer00000000-0000-4000-8000-000000000001",
            bodyBytes = null,
            timestampMs = "1797222291841",
            nonce = "9d9cbc2c-c045-49a2-a4b1-2defd3c2aba5",
            rfc1123Date = "Mon, 14 Dec 2026 04:24:51 GMT",
        )
        assertEquals("i2fa8HI5f5Do8OLKwO1DL+2dIUvFSkYId/6mg5EZFE8=", signed.headers["X-Ca-Signature"])
    }

    @Test
    fun nativeUaaPostSignatureMatchesLiveCapture14() {
        val body = """{"ruleCode":"APPXSMS"}""".toByteArray(Charsets.UTF_8)
        val signed = LynkCoCrypto.buildNativeUaaSignature(
            method = "POST",
            urlPath = "/app/api/userwhite/isHitQuery",
            token = "",
            bodyBytes = body,
            timestampMs = "1797221326510",
            nonce = "4573488a-78f2-4356-9ef3-522e4a29e10a",
            rfc1123Date = "Mon, 14 Dec 2026 04:08:46 GMT",
        )
        assertEquals("ukYRayH5HLYck1iTDXf8DA==", signed.headers["Content-MD5"])
        assertEquals("3mjj3QKVN0peepF9qfXi/wMryuJ82NqdMb7u6yApeus=", signed.headers["X-Ca-Signature"])
    }

    @Test
    fun sceneSignatureMatchesKeyVaultUnicornVector() {
        val sig = LynkCoCrypto.buildSceneSignature(
            sceneCode = LynkCoCrypto.SIGN_IN_SCENE_CODE,
            timestampMs = "1797222291841",
            nonce = "9d9cbc2c-c045-49a2-a4b1-2defd3c2aba5",
            sceneParams = LynkCoCrypto.SIGN_IN_SCENE_PARAMS,
            dynamicSecret = "3ab54e5e3187b1024f89792f6291a20f",
        )
        assertEquals("d83701be408d3dcc17ba0c5c5de96edd034f56e613dc94412477c627f870d6ed", sig)
    }

    @Test
    fun buildSessionJsonContainsPythonCollectorKeys() {
        val sess = LynkCoSession(
            uaaToken = "bearer-u",
            uaaRefreshToken = "bearer-r",
            uaaExpireAt = 12345L,
            uaaDeviceId = "dev-u",
            accountId = "acc-1",
            gricAccessToken = "jwt-g",
            gricDeviceId = "dev-g",
            gricUserId = "uid-g",
        )
        val obj = JSONObject(buildSessionJson(sess))
        assertEquals("bearer-u", obj.getString("uaa_token"))
        assertEquals("bearer-r", obj.getString("uaa_refresh_token"))
        assertEquals(12345L, obj.getLong("uaa_expire_at"))
        assertEquals("jwt-g", obj.getString("gric_access_token"))
        assertEquals("dev-g", obj.getString("gric_device_id"))
        assertEquals("uid-g", obj.getString("gric_user_id"))
    }

    @Test
    fun parseValidExploreArticlesSkipsNullIdDynamics() {
        val raw = JSONArray(
            """
            [
              {"id":"2128813715481563136","title":"文章A","author":"车主A","authorId":"101","coverImage":"https://img/a.png"},
              {"id":null,"ugcId":"8421249882580452039","title":null,"authorId":"102"},
              {"id":"null","title":"无效占位"},
              {"id":"","title":"空ID"},
              {"id":"2129620379755556864","title":"文章B","author":"车主B","authorId":"103","coverImage":"https://img/b.png"}
            ]
            """.trimIndent(),
        )
        val parsed = LynkCoApiClient.parseValidExploreArticles(raw)
        assertEquals(2, parsed.size)
        assertEquals("2128813715481563136", parsed[0].id)
        assertEquals("文章A", parsed[0].title)
        assertEquals("2129620379755556864", parsed[1].id)
        assertEquals("文章B", parsed[1].title)
        assertTrue(LynkCoApiClient.DEFAULT_COMMENT_POOL.isNotEmpty())
        assertEquals(
            listOf("文案一", "文案二"),
            LynkCoApiClient.resolveCommentPool("  文案一 \n\n 文案二  "),
        )
        assertEquals(LynkCoApiClient.DEFAULT_COMMENT_POOL, LynkCoApiClient.resolveCommentPool("   \n  "))
    }
}
