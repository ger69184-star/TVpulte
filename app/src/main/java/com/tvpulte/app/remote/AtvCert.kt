package com.tvpulte.app.remote

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Клиентский сертификат для Android TV Remote v2.
 *
 * Протокол требует mutual TLS: клиент приходит со своим самоподписанным
 * RSA-2048 сертификатом, а секрет сопряжения считается из SHA-256 от
 * модулей и экспонент клиентского и серверного публичных ключей. Поэтому
 * пара «ключ + сертификат» генерируется один раз на телевизор и хранится
 * в профиле (Base64 PKCS#8 / DER).
 *
 * Сертификат собираем вручную в DER: BouncyCastle в APK не тянем, а
 * структура нужна самая простая (v3, CN + SAN, basicConstraints CA:true —
 * ровно как в референсной реализации tronikos/androidtvremote2).
 */
object AtvCert {

    class Identity(val privateKey: PrivateKey, val certificate: X509Certificate) {
        /** DER сертификата — им пиним сервер после сопряжения и считаем publicly. */
        fun certificateDer(): ByteArray = certificate.encoded

        fun modulus(): BigInteger = (certificate.publicKey as RSAPublicKey).modulus
        fun exponent(): BigInteger = (certificate.publicKey as RSAPublicKey).publicExponent
    }

    /** Сгенерировать новую пару RSA-2048 + самоподписанный сертификат. */
    fun generate(commonName: String = "tvpulte"): Identity {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val publicKey = kp.public
        val privateKey = kp.private

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 3600 * 1000)
        val notAfter = Date(now + 10L * 365 * 24 * 3600 * 1000)

        val name = distinguishedName(commonName)
        val sha256WithRsa = algorithmIdentifier(OID_SHA256_WITH_RSA)

        // subjectPublicKeyInfo берём готовым из JDK (DER уже валиден).
        val spki = publicKey.encoded

        val extensions = sequenceOf(
            // basicConstraints CA:true, pathLen 0
            sequenceOf(
                oid(OID_BASIC_CONSTRAINTS),
                octetString(sequenceOf(bitStringBooleanTrueAndInt0()))
            ),
            // subjectAltName: DNS:commonName
            sequenceOf(
                oid(OID_SUBJECT_ALT_NAME),
                octetString(sequenceOf(byteArrayOf(0x82.toByte()) + length(commonName.length) + commonName.toByteArray(Charsets.US_ASCII)))
            )
        )

        val tbs = sequenceOf(
            explicit(0, integer(BigInteger.valueOf(2))), // version v3
            integer(BigInteger.valueOf(1000)),           // serial
            sha256WithRsa,                               // signature в TBS
            name,                                        // issuer
            sequenceOf(utcTime(notBefore), utcTime(notAfter)), // validity
            name,                                        // subject
            spki,                                        // subjectPublicKeyInfo (целый готовый DER)
            explicit(3, extensions)                      // extensions [3]
        )

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(privateKey)
        signer.update(tbs)
        val signature = signer.sign()

        val certDer = sequenceOf(tbs, sha256WithRsa, bitString(signature))
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        return Identity(privateKey, cert)
    }

    // OID в DER-байтах (без тэга и длины — их добавляет oid()).
    private val OID_SHA256_WITH_RSA = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)
    private val OID_CN = byteArrayOf(0x55, 0x04, 0x03)
    private val OID_BASIC_CONSTRAINTS = byteArrayOf(0x55, 0x1D, 0x13)
    private val OID_SUBJECT_ALT_NAME = byteArrayOf(0x55, 0x1D, 0x11)
    private val OID_RSA_ENCRYPTION = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x01)

    private fun length(len: Int): ByteArray {
        return when {
            len < 0x80 -> byteArrayOf(len.toByte())
            len < 0x100 -> byteArrayOf(0x81.toByte(), len.toByte())
            len < 0x10000 -> byteArrayOf(0x82.toByte(), (len shr 8).toByte(), len.toByte())
            else -> byteArrayOf(0x83.toByte(), (len shr 16).toByte(), (len shr 8).toByte(), len.toByte())
        }
    }

    private fun tlv(tag: Int, content: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            write(tag)
            write(length(content.size))
            write(content)
        }.toByteArray()

    private fun sequenceOf(vararg parts: ByteArray): ByteArray =
        tlv(0x30, parts.fold(ByteArray(0)) { acc, p -> acc + p })

    private fun oid(content: ByteArray): ByteArray = tlv(0x06, content)

    private fun integer(value: BigInteger): ByteArray = tlv(0x02, value.toByteArray())

    private fun octetString(content: ByteArray): ByteArray = tlv(0x04, content)

    private fun bitString(data: ByteArray): ByteArray = tlv(0x03, byteArrayOf(0) + data)

    private fun explicit(tag: Int, content: ByteArray): ByteArray = tlv(0xA0 + tag, content)

    private fun algorithmIdentifier(oidBytes: ByteArray): ByteArray =
        sequenceOf(oid(oidBytes), tlv(0x05, ByteArray(0))) // NULL params

    private fun distinguishedName(cn: String): ByteArray =
        sequenceOf(
            tlv(0x31, sequenceOf(oid(OID_CN), tlv(0x0C, cn.toByteArray(Charsets.UTF_8)))) // SET { SEQ { OID, UTF8String } }
        )

    /** SEQUENCE { BOOLEAN TRUE, INTEGER 0 } — содержимое basicConstraints. */
    private fun bitStringBooleanTrueAndInt0(): ByteArray =
        sequenceOf(tlv(0x01, byteArrayOf(0xFF.toByte())), integer(BigInteger.ZERO))

    private fun utcTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return tlv(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
    }

    // ---- Восстановление и SSL-контекст ----

    /** Восстановить пару из сохранённых Base64-строк профиля. */
    fun fromStored(privateKeyBase64: String, certBase64: String): Identity? = runCatching {
        val keyBytes = decodeBase64(privateKeyBase64)
        val certBytes = decodeBase64(certBase64)
        val privateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate
        Identity(privateKey, cert)
    }.getOrNull()

    fun encodeBase64(data: ByteArray): String =
        android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP)

    fun decodeBase64(text: String): ByteArray =
        android.util.Base64.decode(text, android.util.Base64.NO_WRAP)

    /** BigInteger → минимальные big-endian байты (как _int_to_bytes у tronikos). */
    fun intToBytes(value: BigInteger): ByteArray {
        var bytes = value.toByteArray()
        if (bytes.size > 1 && bytes[0] == 0.toByte()) {
            bytes = bytes.copyOfRange(1, bytes.size)
        }
        return bytes
    }

    /**
     * SSLContext для Android TV Remote v2.
     *
     * [pinnedServerDer] — null во время первого pairing (принимаем любой
     * сертификат и запоминаем его после хендшейка по peerCertificates),
     * либо DER запиненного сертификата ТВ после сопряжения.
     */
    fun sslContext(identity: Identity, pinnedServerDer: ByteArray?): SSLContext {
        val password = "tvpulte".toCharArray()
        val ks = java.security.KeyStore.getInstance("PKCS12")
        ks.load(null, password)
        ks.setKeyEntry(ALIAS, identity.privateKey, password, arrayOf(identity.certificate))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, password)
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit

            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                if (pinnedServerDer != null && chain.isNotEmpty()) {
                    val der = chain[0].encoded
                    if (!der.contentEquals(pinnedServerDer)) {
                        throw java.security.cert.CertificateException("Сертификат ТВ изменился — нужно сопряжение заново")
                    }
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, arrayOf<TrustManager>(trustManager), java.security.SecureRandom())
        }
    }

    private const val ALIAS = "tvpulte-client"
}
