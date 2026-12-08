package mv.engine.sign

import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** RSA key + self-signed certificate used to sign every clone. */
class SigningKey(val privateKey: PrivateKey, val certificate: X509Certificate) {
    val certificateDer: ByteArray get() = certificate.encoded
    val pkcs8: ByteArray get() = privateKey.encoded

    companion object {
        fun generate(commonName: String = "Multiverse", years: Int = 30): SigningKey {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val kp = kpg.generateKeyPair()
            return SigningKey(kp.private, selfSigned(kp, commonName, years))
        }

        fun fromEncoded(pkcs8: ByteArray, certDer: ByteArray): SigningKey {
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
            return SigningKey(key, parseCert(certDer))
        }

        fun parseCert(der: ByteArray): X509Certificate =
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

        private fun selfSigned(kp: KeyPair, cn: String, years: Int): X509Certificate {
            val now = System.currentTimeMillis()
            val notBefore = Date(now - 24L * 3600 * 1000)
            val notAfter = Date(now + years * 365L * 24 * 3600 * 1000)
            val serial = BigInteger(63, SecureRandom()).add(BigInteger.ONE)
            val name = Der.seq(Der.set(Der.seq(Der.oid(Der.OID_CN), Der.utf8(cn))))
            val alg = Der.seq(Der.oid(Der.OID_SHA256_RSA), Der.nul())
            val tbs = Der.seq(
                Der.explicit(0, Der.int(2)),
                Der.int(serial),
                alg,
                name,
                Der.seq(Der.time(notBefore), Der.time(notAfter)),
                name,
                kp.public.encoded,
            )
            val sig = Signature.getInstance("SHA256withRSA").run {
                initSign(kp.private)
                update(tbs)
                sign()
            }
            return parseCert(Der.seq(tbs, alg, Der.bits(sig)))
        }
    }
}

/** Password-protected export of a [SigningKey]: "MVK1" | salt(16) | iv(12) | AES-GCM(len|pkcs8|cert). */
object KeyBackup {
    private val MAGIC = "MVK1".toByteArray(Charsets.US_ASCII)
    private const val ITERATIONS = 20_000

    class WrongPasswordException : Exception("wrong password or damaged backup")

    fun export(key: SigningKey, password: CharArray): ByteArray {
        val rnd = SecureRandom()
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val pk = key.pkcs8
        val cert = key.certificateDer
        val plain = ByteArray(4 + pk.size + cert.size)
        plain[0] = (pk.size ushr 24).toByte(); plain[1] = (pk.size ushr 16).toByte()
        plain[2] = (pk.size ushr 8).toByte(); plain[3] = pk.size.toByte()
        System.arraycopy(pk, 0, plain, 4, pk.size)
        System.arraycopy(cert, 0, plain, 4 + pk.size, cert.size)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, aesKey(password, salt), GCMParameterSpec(128, iv))
        return MAGIC + salt + iv + c.doFinal(plain)
    }

    fun import(data: ByteArray, password: CharArray): SigningKey {
        if (data.size < 4 + 16 + 12 + 16 || !data.copyOfRange(0, 4).contentEquals(MAGIC)) throw WrongPasswordException()
        val salt = data.copyOfRange(4, 20)
        val iv = data.copyOfRange(20, 32)
        val plain = try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, aesKey(password, salt), GCMParameterSpec(128, iv))
            c.doFinal(data, 32, data.size - 32)
        } catch (e: AEADBadTagException) {
            throw WrongPasswordException()
        } catch (e: javax.crypto.BadPaddingException) {
            throw WrongPasswordException()
        }
        val n = ((plain[0].toInt() and 0xFF) shl 24) or ((plain[1].toInt() and 0xFF) shl 16) or
            ((plain[2].toInt() and 0xFF) shl 8) or (plain[3].toInt() and 0xFF)
        if (n <= 0 || 4 + n > plain.size) throw WrongPasswordException()
        return SigningKey.fromEncoded(plain.copyOfRange(4, 4 + n), plain.copyOfRange(4 + n, plain.size))
    }

    private fun aesKey(password: CharArray, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
        val k = f.generateSecret(PBEKeySpec(password, salt, ITERATIONS, 256)).encoded
        return SecretKeySpec(k, "AES")
    }
}
