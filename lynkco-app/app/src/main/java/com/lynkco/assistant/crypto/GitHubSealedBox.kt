package com.lynkco.assistant.crypto

import org.bouncycastle.crypto.digests.Blake2bDigest
import org.bouncycastle.crypto.engines.XSalsa20Engine
import org.bouncycastle.crypto.macs.Poly1305
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.math.ec.rfc7748.X25519
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Pure-JVM implementation of libsodium `crypto_box_seal` / `crypto_box_seal_open`
 * (X25519 + BLAKE2b-192 nonce + HSalsa20 + XSalsa20-Poly1305)
 * required by GitHub Actions Secrets API (`PUT /repos/{owner}/{repo}/actions/secrets/{secret_name}`).
 */
object GitHubSealedBox {
    const val PUBLIC_KEY_BYTES = 32
    const val PRIVATE_KEY_BYTES = 32
    const val NONCE_BYTES = 24
    const val MAC_BYTES = 16
    const val SEAL_OVERHEAD_BYTES = PUBLIC_KEY_BYTES + MAC_BYTES // 48

    private val secureRandom = SecureRandom()

    fun sealBase64(plainText: String, recipientPublicKeyBase64: String): String {
        val pkBytes = Base64.getDecoder().decode(recipientPublicKeyBase64.trim())
        val sealed = seal(plainText.toByteArray(StandardCharsets.UTF_8), pkBytes)
        return Base64.getEncoder().encodeToString(sealed)
    }

    fun seal(
        message: ByteArray,
        recipientPublicKey: ByteArray,
        ephemeralPrivateKey: ByteArray? = null,
    ): ByteArray {
        require(recipientPublicKey.size == PUBLIC_KEY_BYTES) {
            "Recipient public key must be 32 bytes, got ${recipientPublicKey.size}"
        }
        val epkPriv = if (ephemeralPrivateKey != null) {
            require(ephemeralPrivateKey.size == PRIVATE_KEY_BYTES) {
                "Ephemeral private key must be 32 bytes"
            }
            ephemeralPrivateKey.copyOf()
        } else {
            ByteArray(PRIVATE_KEY_BYTES).also { X25519.generatePrivateKey(secureRandom, it) }
        }

        val epkPub = ByteArray(PUBLIC_KEY_BYTES)
        X25519.generatePublicKey(epkPriv, 0, epkPub, 0)

        val nonce = blake2bNonce(epkPub, recipientPublicKey)
        val sharedKey = boxBeforeNm(epkPriv, recipientPublicKey)
        val macAndCipher = secretBoxSeal(message, nonce, sharedKey)

        val out = ByteArray(PUBLIC_KEY_BYTES + macAndCipher.size)
        System.arraycopy(epkPub, 0, out, 0, PUBLIC_KEY_BYTES)
        System.arraycopy(macAndCipher, 0, out, PUBLIC_KEY_BYTES, macAndCipher.size)
        return out
    }

    fun open(
        sealedBox: ByteArray,
        recipientPrivateKey: ByteArray,
        recipientPublicKey: ByteArray,
    ): ByteArray {
        require(sealedBox.size >= SEAL_OVERHEAD_BYTES) { "Sealed box too short" }
        require(recipientPrivateKey.size == PRIVATE_KEY_BYTES) { "Private key must be 32 bytes" }
        require(recipientPublicKey.size == PUBLIC_KEY_BYTES) { "Public key must be 32 bytes" }

        val epkPub = sealedBox.copyOfRange(0, PUBLIC_KEY_BYTES)
        val mac = sealedBox.copyOfRange(PUBLIC_KEY_BYTES, SEAL_OVERHEAD_BYTES)
        val ciphertext = sealedBox.copyOfRange(SEAL_OVERHEAD_BYTES, sealedBox.size)

        val nonce = blake2bNonce(epkPub, recipientPublicKey)
        val sharedKey = boxBeforeNm(recipientPrivateKey, epkPub)

        val engine = XSalsa20Engine()
        engine.init(false, ParametersWithIV(KeyParameter(sharedKey), nonce))

        val polyKey = ByteArray(32)
        engine.processBytes(ByteArray(32), 0, 32, polyKey, 0)

        val expectedMac = ByteArray(MAC_BYTES)
        val poly = Poly1305()
        poly.init(KeyParameter(polyKey))
        poly.update(ciphertext, 0, ciphertext.size)
        poly.doFinal(expectedMac, 0)

        if (!MessageDigest.isEqual(mac, expectedMac)) {
            throw IllegalArgumentException("SealedBox Poly1305 MAC verification failed")
        }

        val plain = ByteArray(ciphertext.size)
        engine.processBytes(ciphertext, 0, ciphertext.size, plain, 0)
        return plain
    }

    private fun blake2bNonce(epkPub: ByteArray, recipientPub: ByteArray): ByteArray {
        val digest = Blake2bDigest(NONCE_BYTES * 8) // 192-bit = 24 bytes
        digest.update(epkPub, 0, epkPub.size)
        digest.update(recipientPub, 0, recipientPub.size)
        val nonce = ByteArray(NONCE_BYTES)
        digest.doFinal(nonce, 0)
        return nonce
    }

    private fun boxBeforeNm(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        val shared = ByteArray(32)
        val ok = X25519.calculateAgreement(privateKey, 0, publicKey, 0, shared, 0)
        require(ok) { "X25519 shared secret calculation failed (low-order point)" }
        return hsalsa20(shared, ByteArray(16))
    }

    private fun secretBoxSeal(message: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray {
        val engine = XSalsa20Engine()
        engine.init(true, ParametersWithIV(KeyParameter(key), nonce))

        val polyKey = ByteArray(32)
        engine.processBytes(ByteArray(32), 0, 32, polyKey, 0)

        val ciphertext = ByteArray(message.size)
        engine.processBytes(message, 0, message.size, ciphertext, 0)

        val mac = ByteArray(MAC_BYTES)
        val poly = Poly1305()
        poly.init(KeyParameter(polyKey))
        poly.update(ciphertext, 0, ciphertext.size)
        poly.doFinal(mac, 0)

        val out = ByteArray(MAC_BYTES + ciphertext.size)
        System.arraycopy(mac, 0, out, 0, MAC_BYTES)
        System.arraycopy(ciphertext, 0, out, MAC_BYTES, ciphertext.size)
        return out
    }

    /**
     * Exact NaCl `crypto_core_hsalsa20` with standard sigma "expand 32-byte k".
     */
    internal fun hsalsa20(key32: ByteArray, in16: ByteArray): ByteArray {
        val x = IntArray(16)
        x[0] = 0x61707865 // "expa"
        x[1] = le32(key32, 0)
        x[2] = le32(key32, 4)
        x[3] = le32(key32, 8)
        x[4] = le32(key32, 12)
        x[5] = 0x3320646e // "nd 3"
        x[6] = le32(in16, 0)
        x[7] = le32(in16, 4)
        x[8] = le32(in16, 8)
        x[9] = le32(in16, 12)
        x[10] = 0x79622d32 // "2-by"
        x[11] = le32(key32, 16)
        x[12] = le32(key32, 20)
        x[13] = le32(key32, 24)
        x[14] = le32(key32, 28)
        x[15] = 0x6b206574 // "te k"

        repeat(10) {
            // Column rounds
            x[4] = x[4] xor Integer.rotateLeft(x[0] + x[12], 7)
            x[8] = x[8] xor Integer.rotateLeft(x[4] + x[0], 9)
            x[12] = x[12] xor Integer.rotateLeft(x[8] + x[4], 13)
            x[0] = x[0] xor Integer.rotateLeft(x[12] + x[8], 18)

            x[9] = x[9] xor Integer.rotateLeft(x[5] + x[1], 7)
            x[13] = x[13] xor Integer.rotateLeft(x[9] + x[5], 9)
            x[1] = x[1] xor Integer.rotateLeft(x[13] + x[9], 13)
            x[5] = x[5] xor Integer.rotateLeft(x[1] + x[13], 18)

            x[14] = x[14] xor Integer.rotateLeft(x[10] + x[6], 7)
            x[2] = x[2] xor Integer.rotateLeft(x[14] + x[10], 9)
            x[6] = x[6] xor Integer.rotateLeft(x[2] + x[14], 13)
            x[10] = x[10] xor Integer.rotateLeft(x[6] + x[2], 18)

            x[3] = x[3] xor Integer.rotateLeft(x[15] + x[11], 7)
            x[7] = x[7] xor Integer.rotateLeft(x[3] + x[15], 9)
            x[11] = x[11] xor Integer.rotateLeft(x[7] + x[3], 13)
            x[15] = x[15] xor Integer.rotateLeft(x[11] + x[7], 18)

            // Row rounds
            x[1] = x[1] xor Integer.rotateLeft(x[0] + x[3], 7)
            x[2] = x[2] xor Integer.rotateLeft(x[1] + x[0], 9)
            x[3] = x[3] xor Integer.rotateLeft(x[2] + x[1], 13)
            x[0] = x[0] xor Integer.rotateLeft(x[3] + x[2], 18)

            x[6] = x[6] xor Integer.rotateLeft(x[5] + x[4], 7)
            x[7] = x[7] xor Integer.rotateLeft(x[6] + x[5], 9)
            x[4] = x[4] xor Integer.rotateLeft(x[7] + x[6], 13)
            x[5] = x[5] xor Integer.rotateLeft(x[4] + x[7], 18)

            x[11] = x[11] xor Integer.rotateLeft(x[10] + x[9], 7)
            x[8] = x[8] xor Integer.rotateLeft(x[11] + x[10], 9)
            x[9] = x[9] xor Integer.rotateLeft(x[8] + x[11], 13)
            x[10] = x[10] xor Integer.rotateLeft(x[9] + x[8], 18)

            x[12] = x[12] xor Integer.rotateLeft(x[15] + x[14], 7)
            x[13] = x[13] xor Integer.rotateLeft(x[12] + x[15], 9)
            x[14] = x[14] xor Integer.rotateLeft(x[13] + x[12], 13)
            x[15] = x[15] xor Integer.rotateLeft(x[14] + x[13], 18)
        }

        val out = ByteArray(32)
        putLe32(out, 0, x[0])
        putLe32(out, 4, x[5])
        putLe32(out, 8, x[10])
        putLe32(out, 12, x[15])
        putLe32(out, 16, x[6])
        putLe32(out, 20, x[7])
        putLe32(out, 24, x[8])
        putLe32(out, 28, x[9])
        return out
    }

    private fun le32(b: ByteArray, off: Int): Int {
        return (b[off].toInt() and 0xff) or
            ((b[off + 1].toInt() and 0xff) shl 8) or
            ((b[off + 2].toInt() and 0xff) shl 16) or
            ((b[off + 3].toInt() and 0xff) shl 24)
    }

    private fun putLe32(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xff).toByte()
        b[off + 1] = ((v ushr 8) and 0xff).toByte()
        b[off + 2] = ((v ushr 16) and 0xff).toByte()
        b[off + 3] = ((v ushr 24) and 0xff).toByte()
    }
}
