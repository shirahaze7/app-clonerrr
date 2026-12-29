package com.shirahaze.appcloner.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Generates and stores the self-signed key used to sign cloned APKs.
 * The certificate is built with a minimal DER writer so no extra
 * crypto library is needed.
 */
object CertGen {

    class SigningKey(val privateKey: PrivateKey, val certificate: X509Certificate)

    // 保存済みの署名鍵があれば読み込み、なければ生成して保存する。
    fun loadOrCreate(dir: File): SigningKey {
        val keyFile = File(dir, "clone-signing-key.pkcs8")
        val certFile = File(dir, "clone-signing-cert.der")
        if (keyFile.exists() && certFile.exists()) {
            try {
                val privateKey = KeyFactory.getInstance("RSA")
                    .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                val certificate = CertificateFactory.getInstance("X.509")
                    .generateCertificate(
                        ByteArrayInputStream(certFile.readBytes())
                    ) as X509Certificate
                return SigningKey(privateKey, certificate)
            } catch (e: Exception) {
                // 鍵ファイルが壊れている場合は作り直す。
                // （旧い鍵で署名した複製アプリは上書き更新できなくなる）
            }
        }
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
            .generateKeyPair()
        val certDer = buildSelfSignedCertificate(keyPair, "clonerrr")
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        dir.mkdirs()
        keyFile.writeBytes(keyPair.private.encoded)
        certFile.writeBytes(certDer)
        return SigningKey(keyPair.private, certificate)
    }

    // 自己署名証明書（X.509）をDER形式で組み立てる。
    private fun buildSelfSignedCertificate(keyPair: KeyPair, commonName: String): ByteArray {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 60 * 60 * 1000)
        val notAfter = Date(now + 30L * 365 * 24 * 60 * 60 * 1000)
        val name = derName(commonName)
        val algorithm = derSequence(derOid(SHA256_WITH_RSA), derNull())

        val tbs = derSequence(
            derExplicit(0, derInteger(BigInteger.valueOf(2))), // version v3
            derInteger(BigInteger.valueOf(now)), // serial
            algorithm,
            name, // issuer
            derSequence(derGeneralizedTime(notBefore), derGeneralizedTime(notAfter)),
            name, // subject
            keyPair.public.encoded // SubjectPublicKeyInfo, already DER
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keyPair.private)
            update(tbs)
            sign()
        }
        return derSequence(tbs, algorithm, derBitString(signature))
    }

    private val SHA256_WITH_RSA = intArrayOf(1, 2, 840, 113549, 1, 1, 11)

    // 証明書の発行者名・主体者名（CNのみ）を組み立てる。
    private fun derName(commonName: String): ByteArray {
        // RDNSequence: SEQUENCE OF SET OF SEQUENCE { OID 2.5.4.3, UTF8String }
        val attribute = derSequence(derOid(intArrayOf(2, 5, 4, 3)), derUtf8(commonName))
        return derSequence(derSet(attribute))
    }

    private fun derLength(out: ByteArrayOutputStream, length: Int) {
        if (length < 0x80) {
            out.write(length)
        } else {
            val bytes = mutableListOf<Int>()
            var rest = length
            while (rest > 0) {
                bytes.add(0, rest and 0xFF)
                rest = rest shr 8
            }
            out.write(0x80 or bytes.size)
            bytes.forEach { out.write(it) }
        }
    }

    private fun der(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        derLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun derSequence(vararg parts: ByteArray): ByteArray {
        val content = ByteArrayOutputStream()
        parts.forEach { content.write(it) }
        return der(0x30, content.toByteArray())
    }

    private fun derSet(part: ByteArray): ByteArray = der(0x31, part)

    private fun derExplicit(number: Int, content: ByteArray): ByteArray =
        der(0xA0 or number, content)

    private fun derInteger(value: BigInteger): ByteArray = der(0x02, value.toByteArray())

    private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)

    private fun derUtf8(value: String): ByteArray = der(0x0C, value.toByteArray(Charsets.UTF_8))

    private fun derBitString(bytes: ByteArray): ByteArray =
        der(0x03, byteArrayOf(0) + bytes)

    private fun derGeneralizedTime(date: Date): ByteArray {
        val format = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return der(0x18, format.format(date).toByteArray(Charsets.US_ASCII))
    }

    // OIDをDERの可変長エンコーディングで書き出す。
    private fun derOid(arcs: IntArray): ByteArray {
        val content = ByteArrayOutputStream()
        content.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var value = arcs[i]
            val encoded = mutableListOf<Int>()
            encoded.add(value and 0x7F)
            value = value shr 7
            while (value > 0) {
                encoded.add(0, 0x80 or (value and 0x7F))
                value = value shr 7
            }
            // All but the last byte need the continuation bit.
            for (j in 0 until encoded.size - 1) {
                encoded[j] = encoded[j] or 0x80
            }
            encoded.forEach { content.write(it) }
        }
        return der(0x06, content.toByteArray())
    }
}
