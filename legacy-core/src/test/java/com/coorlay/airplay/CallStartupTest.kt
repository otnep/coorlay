package com.coorlay.airplay

import com.coorlay.media.AndroidMediaSink
import com.coorlay.media.SoftwareOpusDecoder
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class CallStartupTest {
    private val host = InetAddress.getLoopbackAddress()
    private val session by lazy {
        makeSession(object : Socket() {
            override fun getRemoteSocketAddress() = InetSocketAddress(host, 1234)
        }, object : AirPlayMediaHandler {})
    }
    private fun makeSession(socket: Socket, engine: AirPlayMediaHandler) = AirPlaySession(
        socket = socket,
        config = AirPlayConfig(
            deviceName = "test", deviceId = "02:00:00:00:00:02", btMac = "02:00:00:00:00:01",
            sourceVersion = "1.0", main = AirPlayDisplayConfig(widthPixels = 800, heightPixels = 480),
        ),
        identity = AirPlayIdentity.generate(), pairings = PairingStore(), mfi = null,
        listener = object : AirPlaySessionListener {}, media = engine,
    ).also {
        it.pairVerify.javaClass.getDeclaredField("sharedSecret").apply { isAccessible = true }
            .set(it.pairVerify, ByteArray(32) { n -> n.toByte() })
    }

    private fun setup(port: Int) = mapOf(
        "audioType" to "telephony", "audioFormat" to 0x10000000L, "streamConnectionID" to 42L,
        "input" to true, "dataPort" to port,
    )

    private fun key(direction: String) = AirPlayCrypto.hkdfSha512(
        session.sharedSecret!!, "DataStream-Salt42".toByteArray(), "DataStream-${direction}-Encryption-Key".toByteArray(),
    )

    @Test fun noDownlinkForThreeSeconds() = call(3000)
    @Test fun downlinkStartsWithSilence() = call(0)

    @Test fun rtspSetupAloneStartsInputAndControlDisconnectStopsIt() {
        val events = LinkedBlockingQueue<String>()
        val engine = CarPlayMediaEngine(object : MediaSink {
            override fun onMicrophoneStarted(id: AudioStreamId, config: MicrophoneConfig) { events.add("start") }
            override fun onMicrophoneStopped(id: AudioStreamId) { events.add("stop") }
        }, microphoneEnabled = true)
        ServerSocket(0, 1, host).use { server ->
            Socket(host, server.localPort).use { phone ->
                phone.soTimeout = 3000
                val control = makeSession(server.accept(), engine)
                try {
                    control.start()
                    val body = BplistCodec.encode(mapOf("streams" to listOf(setup(1234) + ("type" to 100))))
                    val header = "SETUP /test RTSP/1.0\r\nCSeq: 1\r\nContent-Length: ${body.size}\r\n\r\n"
                    phone.getOutputStream().apply { write(header.toByteArray() + body); flush() }
                    assertTrue(phone.getInputStream().bufferedReader().readLine().contains("200"))
                    assertEquals("start", events.poll(3, TimeUnit.SECONDS))
                    phone.shutdownOutput()
                    assertEquals("stop", events.poll(3, TimeUnit.SECONDS))
                } finally {
                    control.close()
                }
            }
        }
    }

    @Test fun setupDoesNotOpenUnrequestedOrDisabledInput() {
        val sink = object : MediaSink {
            override fun onMicrophoneStarted(id: AudioStreamId, config: MicrophoneConfig) = fail("Unexpected input")
        }
        try {
            for (enabled in listOf(false, true)) {
                val engine = CarPlayMediaEngine(sink, microphoneEnabled = enabled)
                try {
                    val streams = if (!enabled) listOf(setup(1234)) else listOf(
                        setup(0), setup(1234) + ("input" to false), setup(1234) - "input",
                        setup(1234) + ("audioType" to "speechrecognition"), setup(1234) + ("audioType" to "media"),
                    )
                    for (stream in streams) {
                        assertNotNull(engine.onAudio(session, 100, stream))
                        engine.onSetupResponseSent(session)
                    }
                } finally {
                    engine.onSessionClosed(session)
                }
            }
        } finally {
            session.close()
        }
    }

    @Test fun teardownReplacementAndSessionCloseCancelEarlyInputWithoutRtp() {
        val events = mutableListOf<String>()
        val engine = CarPlayMediaEngine(object : MediaSink {
            override fun onMicrophoneStarted(id: AudioStreamId, config: MicrophoneConfig) { events.add("start ${config.port}") }
            override fun onMicrophoneStopped(id: AudioStreamId) { events.add("stop") }
        }, microphoneEnabled = true)
        try {
            engine.onAudio(session, 100, setup(1001))
            engine.onTeardown(session, 100)
            engine.onSetupResponseSent(session)
            assertTrue(events.isEmpty())
            engine.onAudio(session, 100, setup(1002))
            assertTrue(events.isEmpty())
            engine.onSetupResponseSent(session)
            engine.onAudio(session, 100, setup(1003))
            engine.onSetupResponseSent(session)
            engine.onTeardown(session, 100)
            engine.onSetupResponseSent(session)
            engine.onAudio(session, 100, setup(1004))
            engine.onSetupResponseSent(session)
            engine.onSessionClosed(session)
            engine.onSetupResponseSent(session)
            assertEquals(listOf("start 1002", "stop", "start 1003", "stop", "start 1004", "stop"), events)
        } finally {
            engine.onSessionClosed(session)
            session.close()
        }
    }

    private fun call(delayMs: Long) {
        ShadowAudioRecord.setSourceProvider {
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInByteArray(data: ByteArray, offset: Int, size: Int, blocking: Boolean): Int {
                    Thread.sleep(20)
                    // 500 Hz mono tone at the test recorder's 48 kHz, little-endian PCM16.
                    for (i in 0 until size / 2) {
                        val value = (10_000 * kotlin.math.sin(2 * Math.PI * i / 96)).toInt()
                        data[offset + 2 * i] = value.toByte()
                        data[offset + 2 * i + 1] = (value shr 8).toByte()
                    }
                    return size
                }
            }
        }
        val reports = CopyOnWriteArrayList<String>()
        val sink = AndroidMediaSink(RuntimeEnvironment.getApplication(), report = { reports.add(it) })
        val engine = CarPlayMediaEngine(sink, microphoneEnabled = true)
        try {
            DatagramSocket(0, host).use { phone ->
                val port = engine.onAudio(session, 100, setup(phone.localPort))!!["dataPort"] as Int
                val downlink = key("Output")
                val counters = MicrophoneCounters()
                val start = System.nanoTime()
                fun elapsed() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                phone.soTimeout = 5500
                val receiver = FutureTask {
                    List(8) {
                        val packet = DatagramPacket(ByteArray(4096), 4096)
                        phone.receive(packet)
                        elapsed() to packet
                    }
                }
                Thread(receiver, "phone").start()
                engine.onSetupResponseSent(session)
                engine.onSetupResponseSent(session) // Further control responses must not restart capture.
                Thread.sleep(delayMs)
                assertFalse(engine.onFeedback(session).toString().contains("sampleTime"))
                repeat(15) {
                    val wire = MicrophonePacketizer.sealPacket(downlink, 100, counters, byteArrayOf(-8, -1, -2), 320)
                    phone.send(DatagramPacket(wire, wire.size, host, port))
                    Thread.sleep(20)
                }
                val packets = receiver.get(6, TimeUnit.SECONDS)
                val first = packets.first().first
                val uplink = key("Input")
                // Match the mock recorder's 48 kHz. The RTP clock of this call is 16 kHz.
                val peaks = SoftwareOpusDecoder(48_000, 1).use { decoder ->
                    packets.map { (ms, packet) ->
                        val end = packet.length - MicrophonePacketizer.NONCE_LEN
                        val nonce = packet.data.copyInto(ByteArray(12), 4, end, packet.length)
                        val body = AirPlayCrypto.chachaOpen(uplink, nonce, packet.data.copyOfRange(12, end),
                            packet.data.copyOfRange(4, 12))
                        val size = decoder.decode(body, 0, body.size)
                        assertEquals(1920, size)
                        val pcm = decoder.output
                        ms to (0 until size step 2).maxOf { i ->
                            kotlin.math.abs((pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8))
                        }
                    }
                }
                val audible = peaks.firstOrNull { it.second > 1000 }?.first
                println("Downlink delay=${delayMs}ms first uplink=${first}ms tone=${audible}ms peaks=$peaks $reports")
                assertTrue("No timely audio: $peaks, $reports", audible != null && audible < 2000)
                assertEquals(1, reports.count { it.startsWith("CALL microphone startup") })
                assertEquals(1, reports.count { it.startsWith("CALL residual echo requested=") })
                if (delayMs > 0) assertTrue(reports.any { "playback=timed out" in it })
                assertTrue(reports.any { it.startsWith("CALL platform AEC: enabled=true") })
                assertTrue(engine.onFeedback(session).toString().contains("sampleTime"))
            }
        } finally {
            engine.onSessionClosed(session)
            session.close()
            sink.close()
            ShadowAudioRecord.clearSource()
        }
    }
}
