package com.lynkco.assistant

import com.lynkco.assistant.crypto.GitHubSealedBox
import com.lynkco.assistant.data.LynkCoSession
import com.lynkco.assistant.network.GitHubSecretsClient
import org.bouncycastle.math.ec.rfc7748.X25519
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64

class GitHubSealedBoxTest {

    @Test
    fun decryptsRealPyNaClSealedBoxVector() {
        val sk = Base64.getDecoder().decode("AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=")
        val pk = Base64.getDecoder().decode("B6N8vBQgk8i3VdwbEOhstCY3StFqqFPtC9/AsrhtHHw=")
        val ct = Base64.getDecoder().decode(
            "Bzov2rC+I4UMRxvQWZq4+2DP6KG+OWaTweUgl80sa3jVkMCqcLshzRGl/MrIDawW4TEinBK6lCCRffQXwRa70CjCY9aBH0CZThyQAjFYytSzSy59GAhXVcLI3zZv",
        )

        val plain = String(GitHubSealedBox.open(ct, sk, pk), StandardCharsets.UTF_8)
        assertEquals("""{"uaa_token":"bearer-123456","note":"lynkco"}""", plain)
    }

    @Test
    fun roundTripSealAndOpenWithUtf8Json() {
        val sk = ByteArray(32)
        val pk = ByteArray(32)
        X25519.generatePrivateKey(SecureRandom(), sk)
        X25519.generatePublicKey(sk, 0, pk, 0)

        val msg = """{"uaa_token":"bearer-abc","name":"领克车主测试","expire":1797222291841}"""
        val pkB64 = Base64.getEncoder().encodeToString(pk)
        val sealedB64 = GitHubSealedBox.sealBase64(msg, pkB64)
        val sealedBytes = Base64.getDecoder().decode(sealedB64)

        assertEquals(msg.toByteArray(StandardCharsets.UTF_8).size + GitHubSealedBox.SEAL_OVERHEAD_BYTES, sealedBytes.size)
        val opened = String(GitHubSealedBox.open(sealedBytes, sk, pk), StandardCharsets.UTF_8)
        assertEquals(msg, opened)
    }

    @Test
    fun tamperedCiphertextFailsPoly1305Verification() {
        val sk = ByteArray(32) { (it + 7).toByte() }
        val pk = ByteArray(32)
        X25519.generatePublicKey(sk, 0, pk, 0)

        val sealed = GitHubSealedBox.seal("secret-token".toByteArray(StandardCharsets.UTF_8), pk)
        sealed[sealed.lastIndex] = (sealed[sealed.lastIndex].toInt() xor 0x01).toByte()

        assertThrows(IllegalArgumentException::class.java) {
            GitHubSealedBox.open(sealed, sk, pk)
        }
    }

    @Test
    fun normalizeRepoHandlesUrlsAndShortNames() {
        assertEquals("alice/lynkco-auto", GitHubSecretsClient.normalizeRepo("alice/lynkco-auto"))
        assertEquals("alice/lynkco-auto", GitHubSecretsClient.normalizeRepo("https://github.com/alice/lynkco-auto.git"))
        assertEquals("alice/lynkco-auto", GitHubSecretsClient.normalizeRepo("https://github.com/alice/lynkco-auto/actions"))
        assertEquals("alice/lynkco-auto", GitHubSecretsClient.normalizeRepo("github.com/alice/lynkco-auto/"))
    }

    @Test
    fun buildNotifySecretsMapsChannelsCorrectly() {
        val none = GitHubSecretsClient.buildNotifySecrets(LynkCoSession(notifyChannel = "NONE", notifyTarget = "abc"))
        assertEquals(emptyList<Pair<String, String>>(), none)

        val pushPlus = GitHubSecretsClient.buildNotifySecrets(
            LynkCoSession(notifyChannel = "PUSHPLUS", notifyTarget = "pp_tok_123"),
        )
        assertEquals(listOf("PUSHPLUS_TOKEN" to "pp_tok_123"), pushPlus)

        val ntfy = GitHubSecretsClient.buildNotifySecrets(
            LynkCoSession(notifyChannel = "NTFY", notifyTarget = "https://ntfy.sh/my-topic", notifyExtra = "tk_99"),
        )
        assertEquals(listOf("NTFY_URL" to "https://ntfy.sh/my-topic", "NTFY_TOKEN" to "tk_99"), ntfy)

        val tg = GitHubSecretsClient.buildNotifySecrets(
            LynkCoSession(notifyChannel = "TELEGRAM", notifyTarget = "123:ABC", notifyExtra = "987654"),
        )
        assertEquals(listOf("TG_BOT_TOKEN" to "123:ABC", "TG_CHAT_ID" to "987654"), tg)
    }

    @Test
    fun beijingTimeToUtcCronHandlesWrapAround() {
        assertEquals("15 0 * * *", GitHubSecretsClient.beijingTimeToUtcCron(8, 15))
        assertEquals("15 12 * * *", GitHubSecretsClient.beijingTimeToUtcCron(20, 15))
        assertEquals("30 16 * * *", GitHubSecretsClient.beijingTimeToUtcCron(0, 30))
        assertEquals("5 23 * * *", GitHubSecretsClient.beijingTimeToUtcCron(7, 5))
        assertEquals("59 15 * * *", GitHubSecretsClient.beijingTimeToUtcCron(23, 59))
    }

    @Test
    fun renderWorkflowYamlReplacesScheduleBlock() {
        val tpl = """
            on:
              schedule:
                # SCHEDULE_START
                - cron: '15 0 * * *'
                # SCHEDULE_END
              workflow_dispatch:
        """.trimIndent()

        val single = GitHubSecretsClient.renderWorkflowYaml(
            tpl,
            LynkCoSession(githubPrimaryHour = 7, githubPrimaryMinute = 30, githubBackupEnabled = false),
        )
        assertEquals(true, single.contains("- cron: '30 23 * * *'"))
        assertEquals(false, single.contains("15 12 * * *"))

        val dual = GitHubSecretsClient.renderWorkflowYaml(
            tpl,
            LynkCoSession(
                githubPrimaryHour = 9,
                githubPrimaryMinute = 5,
                githubBackupEnabled = true,
                githubBackupHour = 21,
                githubBackupMinute = 40,
            ),
        )
        assertEquals(true, dual.contains("- cron: '5 1 * * *'"))
        assertEquals(true, dual.contains("- cron: '40 13 * * *'"))
    }

    @Test
    fun defaultCloudScheduleAvoidsGitHubPeakWindows() {
        val defaultSession = LynkCoSession()
        assertEquals(9, defaultSession.githubPrimaryHour)
        assertEquals(17, defaultSession.githubPrimaryMinute)
        assertEquals(21, defaultSession.githubBackupHour)
        assertEquals(23, defaultSession.githubBackupMinute)
        assertEquals("17 1 * * *", GitHubSecretsClient.beijingTimeToUtcCron(defaultSession.githubPrimaryHour, defaultSession.githubPrimaryMinute))
        assertEquals("23 13 * * *", GitHubSecretsClient.beijingTimeToUtcCron(defaultSession.githubBackupHour, defaultSession.githubBackupMinute))
        assertEquals(false, GitHubSecretsClient.isGitHubSchedulePeak(defaultSession.githubPrimaryHour, defaultSession.githubPrimaryMinute))
        assertEquals(false, GitHubSecretsClient.isGitHubSchedulePeak(defaultSession.githubBackupHour, defaultSession.githubBackupMinute))
        assertEquals(true, GitHubSecretsClient.isGitHubSchedulePeak(8, 15))
        assertEquals(true, GitHubSecretsClient.isGitHubSchedulePeak(8, 37))
        assertEquals(true, GitHubSecretsClient.isGitHubSchedulePeak(20, 15))
        assertEquals(true, GitHubSecretsClient.isGitHubSchedulePeak(9, 15))
    }

    @Test
    fun renderWorkflowYamlWritesConfigurableCommentBlock() {
        val tpl = """
            on:
              schedule:
                # SCHEDULE_START
                - cron: '17 1 * * *'
                # SCHEDULE_END
            jobs:
              daily-tasks:
                steps:
                  - env:
                      # COMMENT_CONFIG_START
                      ENABLE_COMMENT: 'false'
                      COMMENT_CONTENT_B64: ''
                      # COMMENT_CONFIG_END
        """.trimIndent()

        val disabled = GitHubSecretsClient.renderWorkflowYaml(
            tpl,
            LynkCoSession(autoCommentEnabled = false),
        )
        assertEquals(true, disabled.contains("|| 'false' }}"))
        assertEquals(true, disabled.contains("COMMENT_CONTENT_B64: ''"))

        val enabled = GitHubSecretsClient.renderWorkflowYaml(
            tpl,
            LynkCoSession(
                githubPrimaryHour = 9,
                githubPrimaryMinute = 17,
                autoCommentEnabled = true,
                autoCommentLines = "第一条文案\n\n第二条文案",
            ),
        )
        val expectedB64 = Base64.getEncoder().encodeToString("第一条文案\n第二条文案".toByteArray(StandardCharsets.UTF_8))
        assertEquals(true, enabled.contains("|| 'true' }}"))
        assertEquals(true, enabled.contains("COMMENT_CONTENT_B64: '$expectedB64'"))
        assertEquals(true, enabled.contains("COMMENT_PRIMARY_CRON: '17 1 * * *'"))
    }
}
