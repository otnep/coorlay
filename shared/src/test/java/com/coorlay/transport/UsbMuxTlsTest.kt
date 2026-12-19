package com.coorlay.transport

import java.io.DataInputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.Date
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import org.bouncycastle.asn1.ASN1Encodable
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Put actual TLS handshake and application records through the USBMUX reader, including retransmissions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class UsbMuxTlsTest {
    @Test fun reorderedCiphertextAndOverlappingRetriesRoundTripOnce() {
        val record = testIdentity()
        val loopback = InetAddress.getLoopbackAddress()
        val context = LockdownTlsEngineFactory.createContext(record)
        val message = ByteArray(64 * 1024) { (it * 31 + 7).toByte() }
        for (protocol in listOf("TLSv1.2", "TLSv1.3")) {
            val server = context.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket
            server.use {
                server.soTimeout = 10_000
                server.enabledProtocols = arrayOf(protocol)
                server.needClientAuth = true
                val echo = FutureTask {
                    (server.accept() as SSLSocket).use { peer ->
                        peer.soTimeout = 10_000
                        val data = ByteArray(message.size)
                        DataInputStream(peer.inputStream).readFully(data)
                        assertArrayEquals(message, data)
                        peer.outputStream.write(data)
                        peer.outputStream.flush()
                    }
                }
                thread(isDaemon = true, name = "usbmux-test-phone") { echo.run() }
                val pipe = ReorderingPipe(Socket(loopback, server.localPort))
                Iap2UsbMuxHost.open(pipe, 100).use { host ->
                    TlsDuplexChannel.open(host.connect(), record, 10_000).use { tls ->
                        tls.send(message)
                        val actual = ByteArray(message.size)
                        var offset = 0
                        while (offset < actual.size) {
                            val bytes = checkNotNull(tls.recv(minOf(317, actual.size - offset), 10_000))
                            check(bytes.isNotEmpty())
                            bytes.copyInto(actual, offset)
                            offset += bytes.size
                        }
                        assertArrayEquals(protocol, message, actual)
                        assertTrue(pipe.reordered > 1)
                    }
                }
                echo.get(10, TimeUnit.SECONDS)
            }
        }
    }

    private class ReorderingPipe(private val socket: Socket) : UsbMuxIo {
        private val replies = LinkedBlockingQueue<ByteArray>()
        private var connected = false
        private var sequence = -500 // Cross the 32-bit boundary during the handshake.
        var reordered = 0

        override fun write(data: ByteArray, timeoutMillis: Int) {
            when (ByteBuffer.wrap(data).int) {
                0 -> replies.add(ByteBuffer.allocate(20).putInt(0).putInt(20).putInt(2).array())
                6 -> if (data[29].toInt() == 2) {
                    replies.add(frame(sequence++, ByteArray(0), 0x12))
                } else if (data.size > 36) {
                    socket.getOutputStream().write(data, 36, data.size - 36)
                }
            }
        }

        override fun read(timeoutMillis: Long): ByteArray? {
            if (!connected) {
                val reply = replies.poll(timeoutMillis, TimeUnit.MILLISECONDS) ?: return null
                connected = reply.size == 36
                return reply
            }
            socket.soTimeout = timeoutMillis.toInt()
            val data = ByteArray(2048)
            val count = try { socket.getInputStream().read(data) } catch (_: SocketTimeoutException) { return null }
            if (count < 0) {
                connected = false
                return frame(sequence, ByteArray(0), 0x11)
            }
            val start = sequence
            sequence += count
            if (count < 4) return frame(start, data.copyOf(count))
            val half = count / 2
            val tail = frame(start + half, data.copyOfRange(half, count))
            reordered++
            return tail + tail + frame(start, data.copyOf(half + 1))
        }

        private fun frame(seq: Int, bytes: ByteArray, flags: Int = 0x10): ByteArray =
            ByteBuffer.allocate(36 + bytes.size).apply {
                putInt(6).putInt(capacity()).putLong(0)
                putShort(Iap2UsbMuxHost.LOCKDOWN_PORT.toShort()).putShort(1)
                putInt(seq).putInt(1).put(0x50).put(flags.toByte()).putShort(512).putInt(0)
                put(bytes)
            }.array()

        override fun close() = socket.close()
    }

    // The JDK requires a non-empty issuer, unlike the device's Lockdown certificates.
    private fun testIdentity(): LockdownPairRecord {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val algorithm = AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption)
        val name = X500Name("CN=USBMUX loopback test")
        val tbs = V3TBSCertificateGenerator().apply {
            setSerialNumber(ASN1Integer(1L))
            setSignature(algorithm)
            setIssuer(name)
            setSubject(name)
            setStartDate(Time(Date(0)))
            setEndDate(Time(Date(4102444800000L)))
            setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(pair.public.encoded))
        }.generateTBSCertificate()
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(pair.private)
            update(tbs.encoded)
        }.sign()
        val der = DERSequence(arrayOf<ASN1Encodable>(tbs, algorithm, DERBitString(signature))).encoded
        fun pem(label: String, data: ByteArray) =
            "-----BEGIN $label-----\n${Base64.getEncoder().encodeToString(data)}\n-----END $label-----\n".toByteArray()
        val key = pem("PRIVATE KEY", pair.private.encoded)
        val cert = pem("CERTIFICATE", der)
        return LockdownPairRecord.restore("test", "test", "test", pair.public.encoded, cert, key, cert, key, cert)
    }
}
