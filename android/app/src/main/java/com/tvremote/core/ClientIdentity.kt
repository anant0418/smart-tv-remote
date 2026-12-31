package com.tvremote.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * This phone's remote-control identity for Android TV: an RSA key and a self-signed certificate.
 * The TV remembers the certificate when you pair, so it is made once and kept in
 * `client-identity.p12` in the app's private folder. Making a new one means pairing again.
 */
class ClientIdentity private constructor(
    val certificate: X509Certificate,
    private val privateKey: PrivateKey,
    /** True when this identity was just made (so any earlier pairing is gone). */
    val isNew: Boolean,
) {
    val modulus: ByteArray get() = stripZeros((certificate.publicKey as RSAPublicKey).modulus.toByteArray())
    val exponent: ByteArray get() = stripZeros((certificate.publicKey as RSAPublicKey).publicExponent.toByteArray())

    /** A TLS context that presents this identity and accepts the TV's self-signed certificate. */
    fun sslContext(onServerCertificate: (X509Certificate?) -> Unit): SSLContext {
        val store = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(ALIAS, privateKey, PASSWORD, arrayOf(certificate))
        }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, PASSWORD) }
        // TVs use self-signed certificates: trust comes from pairing, not from a certificate authority.
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                onServerCertificate(chain?.firstOrNull())
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, arrayOf<TrustManager>(trustAll), SecureRandom()) }
    }

    companion object {
        const val FILE_NAME = "client-identity.p12"
        private const val ALIAS = "tvremote"
        private val PASSWORD = "tvremote-local".toCharArray()

        /** Loads the identity from [folder], or makes and saves one if there is none (or it can't be read). */
        fun loadOrCreate(folder: File): ClientIdentity {
            val file = File(folder, FILE_NAME)
            if (file.exists()) {
                try {
                    val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASSWORD) } }
                    val key = store.getKey(ALIAS, PASSWORD) as PrivateKey
                    val cert = store.getCertificate(ALIAS) as X509Certificate
                    return ClientIdentity(cert, key, isNew = false)
                } catch (e: Exception) {
                    Log.d("Identity: couldn't read ${file.name} (${e.message}); making a new one")
                }
            }
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val cert = selfSigned(pair.public.encoded, pair.private, "atvremote")
            val store = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry(ALIAS, pair.private, PASSWORD, arrayOf(cert))
            }
            folder.mkdirs()
            val temp = File(folder, "$FILE_NAME.tmp")
            temp.outputStream().use { store.store(it, PASSWORD) }
            if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
            return ClientIdentity(cert, pair.private, isNew = true)
        }

        fun publicKeyOf(cert: X509Certificate): Pair<ByteArray, ByteArray>? {
            val key = cert.publicKey as? RSAPublicKey ?: return null
            return stripZeros(key.modulus.toByteArray()) to stripZeros(key.publicExponent.toByteArray())
        }

        fun stripZeros(bytes: ByteArray): ByteArray {
            var i = 0
            while (i < bytes.size - 1 && bytes[i] == 0.toByte()) i++
            return bytes.copyOfRange(i, bytes.size)
        }

        // MARK: a self-signed X.509 v3 certificate, written in DER by hand (no extra libraries)

        internal fun selfSigned(subjectPublicKeyInfo: ByteArray, key: PrivateKey, commonName: String): X509Certificate {
            val sha256WithRsa = seq(oid(1, 2, 840, 113549, 1, 1, 11), byteArrayOf(0x05, 0x00))
            val name = seq(set(seq(oid(2, 5, 4, 3), tlv(0x0C, commonName.toByteArray(Charsets.UTF_8)))))
            val now = System.currentTimeMillis()
            val validity = seq(utcTime(Date(now - 24L * 3600_000)), utcTime(Date(now + 20L * 365 * 24 * 3600_000)))
            val serial = BigInteger(63, SecureRandom()).add(BigInteger.ONE)
            val tbs = seq(
                tlv(0xA0, integer(BigInteger.valueOf(2))),   // version 3
                integer(serial),
                sha256WithRsa,
                name,
                validity,
                name,
                subjectPublicKeyInfo,
            )
            val signature = Signature.getInstance("SHA256withRSA").run {
                initSign(key)
                update(tbs)
                sign()
            }
            val der = seq(tbs, sha256WithRsa, tlv(0x03, byteArrayOf(0) + signature))
            return CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
        }

        private fun tlv(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            val n = content.size
            when {
                n < 0x80 -> out.write(n)
                n < 0x100 -> { out.write(0x81); out.write(n) }
                n < 0x10000 -> { out.write(0x82); out.write(n shr 8); out.write(n and 0xFF) }
                else -> { out.write(0x83); out.write(n shr 16); out.write((n shr 8) and 0xFF); out.write(n and 0xFF) }
            }
            out.write(content)
            return out.toByteArray()
        }

        private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
        private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { a, b -> a + b })
        private fun integer(value: BigInteger) = tlv(0x02, value.toByteArray())

        private fun utcTime(date: Date): ByteArray {
            val format = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            return tlv(0x17, format.format(date).toByteArray(Charsets.US_ASCII))
        }

        private fun oid(vararg arcs: Long): ByteArray {
            val out = ByteArrayOutputStream()
            out.write((arcs[0] * 40 + arcs[1]).toInt())
            for (arc in arcs.drop(2)) {
                val chunks = ArrayList<Int>()
                var v = arc
                do { chunks.add((v and 0x7F).toInt()); v = v shr 7 } while (v > 0)
                for (i in chunks.indices.reversed()) out.write(chunks[i] or if (i > 0) 0x80 else 0)
            }
            return tlv(0x06, out.toByteArray())
        }
    }
}
