package com.irlstream.app.ingest

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import kotlin.random.Random

private const val TAG = "ingest"

enum class IngestCodec(val mime: String) { H264("video/avc"), H265("video/hevc") }

/** Receives what an RTMP publisher (camera, drone, OBS) sends. Called from the connection's thread. */
interface IngestSink {
    fun onPublishStart(remote: String, streamName: String)
    fun onPublishEnd()
    fun onMetadata(width: Int, height: Int, fps: Double)
    /** Codec config as Annex B parameter sets (SPS/PPS, or VPS/SPS/PPS for HEVC). */
    fun onVideoConfig(codec: IngestCodec, parameterSets: List<ByteArray>)
    fun onVideoFrame(dtsMs: Long, ptsMs: Long, keyframe: Boolean, annexB: ByteArray)
    fun onAudioConfig(audioSpecificConfig: ByteArray)
    fun onAudioFrame(ptsMs: Long, aac: ByteArray)
}

/**
 * RTMP server like Moblin's RTMP server ingest. Each camera publishes to rtmp://<phone ip>:<port>/live/<stream key>,
 * and each stream key has its own [IngestSink], so several cameras can send at once. Per key, a newer publisher
 * replaces the current one, so a camera that reconnects after a Wi-Fi drop takes over right away.
 */
class RtmpServer(
    private val port: Int,
    /** Stream key -> where that camera's media goes. Can change while running; only new publishers see it. */
    @Volatile var sinks: Map<String, IngestSink>,
) {
    @Volatile private var serverSocket: ServerSocket? = null
    private val publishers = HashMap<String, RtmpSession>()
    private val sessions = java.util.Collections.synchronizedSet(HashSet<RtmpSession>())

    fun start() {
        val socket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
        }
        serverSocket = socket
        Thread({
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (e: Exception) { break }
                val session = RtmpSession(client)
                sessions += session
                Thread({ session.run() }, "rtmp-session").start()
            }
        }, "rtmp-accept").start()
        Log.i(TAG, "RTMP server listening on $port")
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        synchronized(sessions) { sessions.toList() }.forEach { it.close() }
    }

    private fun claimPublisher(key: String, session: RtmpSession) {
        val old = synchronized(this) { publishers.put(key, session) }
        if (old !== session) old?.close()
    }

    private inner class RtmpSession(private val socket: Socket) {
        private val remote = socket.remoteSocketAddress.toString().removePrefix("/")
        private lateinit var input: DataInputStream
        private lateinit var output: OutputStream
        private val counter = CountingInputStream(BufferedInputStream(socket.getInputStream(), 65536))
        private var inChunkSize = 128
        private val outChunkSize = 4096
        private var peerWindow = 2_500_000L
        private var lastAck = 0L
        private val chunkStates = HashMap<Int, ChunkState>()
        private var publishing = false
        private var key = ""
        private var sink: IngestSink? = null
        private var nalLengthSize = 4
        @Volatile private var closed = false

        fun close() {
            closed = true
            runCatching { socket.close() }
        }

        fun run() {
            try {
                socket.tcpNoDelay = true
                socket.soTimeout = 15_000
                input = DataInputStream(counter)
                output = BufferedOutputStream(socket.getOutputStream(), 8192)
                handshake()
                Log.i(TAG, "Handshake done with $remote")
                sendControl(1, outChunkSize) // Set Chunk Size
                while (!closed) readChunk()
            } catch (e: Exception) {
                if (!closed && e !is EOFException && e !is SocketException) Log.w(TAG, "Session $remote ended", e)
            } finally {
                close()
                sessions -= this
                val wasPublisher = synchronized(this@RtmpServer) {
                    if (publishers[key] === this) { publishers.remove(key); true } else false
                }
                if (publishing && wasPublisher) sink?.onPublishEnd()
                Log.i(TAG, "Disconnected $remote")
            }
        }

        private fun handshake() {
            val c0 = input.readUnsignedByte()
            if (c0 != 3) throw IllegalStateException("Unsupported RTMP version $c0")
            val c1 = ByteArray(1536).also { input.readFully(it) }
            val s1 = ByteArray(1536)
            Random.nextBytes(s1)
            for (i in 0 until 8) s1[i] = 0 // time 0, zero version: plain (non-digest) handshake
            output.write(3)
            output.write(s1)
            output.write(c1) // S2 echoes C1
            output.flush()
            input.readFully(ByteArray(1536)) // C2
        }

        private fun readChunk() {
            val b0 = input.readUnsignedByte()
            val fmt = b0 shr 6
            val csid = when (val id = b0 and 0x3f) {
                0 -> 64 + input.readUnsignedByte()
                1 -> { val lo = input.readUnsignedByte(); 64 + lo + input.readUnsignedByte() * 256 }
                else -> id
            }
            val st = chunkStates.getOrPut(csid) { ChunkState() }
            val newMessage = st.received == 0
            when (fmt) {
                0 -> {
                    var ts = read24().toLong()
                    st.length = read24()
                    st.typeId = input.readUnsignedByte()
                    st.streamId = Integer.reverseBytes(input.readInt())
                    st.extended = ts == 0xFFFFFFL
                    if (st.extended) ts = input.readInt().toLong() and 0xffffffffL
                    st.timestamp = ts
                    st.delta = 0
                }
                1, 2 -> {
                    var delta = read24().toLong()
                    if (fmt == 1) {
                        st.length = read24()
                        st.typeId = input.readUnsignedByte()
                    }
                    st.extended = delta == 0xFFFFFFL
                    if (st.extended) delta = input.readInt().toLong() and 0xffffffffL
                    st.delta = delta
                    st.timestamp += delta
                }
                else -> {
                    if (st.extended) input.readInt()
                    if (newMessage) st.timestamp += st.delta
                }
            }
            if (newMessage) {
                if (st.buffer.size < st.length) st.buffer = ByteArray(st.length)
            }
            val n = minOf(inChunkSize, st.length - st.received)
            input.readFully(st.buffer, st.received, n)
            st.received += n
            if (st.received >= st.length) {
                st.received = 0
                handleMessage(st.typeId, st.timestamp, st.buffer.copyOf(st.length))
            }
            maybeAck()
        }

        private fun read24(): Int =
            (input.readUnsignedByte() shl 16) or (input.readUnsignedByte() shl 8) or input.readUnsignedByte()

        private fun maybeAck() {
            val total = counter.count
            if (total - lastAck >= peerWindow / 2) {
                lastAck = total
                sendControl(3, (total and 0xffffffffL).toInt())
            }
        }

        private fun handleMessage(type: Int, timestamp: Long, data: ByteArray) {
            when (type) {
                1 -> inChunkSize = (be32(data, 0) and 0x7fffffff).coerceAtLeast(1)
                5 -> peerWindow = (be32(data, 0).toLong() and 0xffffffffL).coerceAtLeast(4096)
                4 -> if (data.size >= 6 && be16(data, 0) == 6) {
                    sendMessage(2, 4, 0, 0, byteArrayOf(0, 7) + data.copyOfRange(2, 6)) // ping -> pong
                }
                20 -> handleCommand(Amf0.decodeAll(data))
                17 -> handleCommand(Amf0.decodeAll(data, 1))
                18 -> handleData(Amf0.decodeAll(data))
                15 -> handleData(Amf0.decodeAll(data, 1))
                8 -> if (publishing) handleAudio(timestamp, data)
                9 -> if (publishing) handleVideo(timestamp, data)
            }
        }

        private fun handleCommand(values: List<Any?>) {
            val name = values.getOrNull(0) as? String ?: return
            val txId = values.getOrNull(1) as? Double ?: 0.0
            when (name) {
                "connect" -> {
                    sendControl(5, 2_500_000) // Window Acknowledgement Size
                    sendMessage(2, 6, 0, 0, byteArrayOf(0, 0x26, 0x25, 0xA0.toByte(), 2)) // Peer bandwidth 2.5 MB, dynamic
                    sendCommand(3, 0, "_result", txId,
                        mapOf("fmsVer" to "FMS/3,0,1,123", "capabilities" to 31.0),
                        mapOf(
                            "level" to "status",
                            "code" to "NetConnection.Connect.Success",
                            "description" to "Connection succeeded.",
                            "objectEncoding" to 0.0,
                        ))
                }
                "releaseStream", "FCPublish" -> sendCommand(3, 0, "_result", txId, null, Amf0.Undefined)
                "createStream" -> sendCommand(3, 0, "_result", txId, null, 1.0)
                "publish" -> {
                    val streamName = (values.getOrNull(3) as? String).orEmpty()
                    val key = streamName.substringBefore('?')
                    val target = sinks[key]
                    if (target == null) {
                        Log.w(TAG, "Rejected publisher $remote: wrong stream key '$key'")
                        sendCommand(5, 1, "onStatus", 0.0, null, mapOf(
                            "level" to "error", "code" to "NetStream.Publish.BadName",
                            "description" to "Wrong stream key",
                        ))
                        close()
                        return
                    }
                    sendMessage(2, 4, 0, 0, byteArrayOf(0, 0, 0, 0, 0, 1)) // Stream Begin 1
                    sendCommand(5, 1, "onStatus", 0.0, null, mapOf(
                        "level" to "status", "code" to "NetStream.Publish.Start",
                        "description" to "Publishing $key",
                    ))
                    this.key = key
                    sink = target
                    claimPublisher(key, this)
                    publishing = true
                    Log.i(TAG, "Publishing from $remote as '$key'")
                    target.onPublishStart(remote, key)
                }
                "FCUnpublish", "deleteStream", "closeStream" -> close()
            }
        }

        private fun handleData(values: List<Any?>) {
            val meta = values.firstOrNull { it is Map<*, *> } as? Map<*, *> ?: return
            val w = (meta["width"] as? Double)?.toInt() ?: 0
            val h = (meta["height"] as? Double)?.toInt() ?: 0
            val fps = meta["framerate"] as? Double ?: meta["fps"] as? Double ?: 0.0
            sink?.onMetadata(w, h, fps)
        }

        private fun handleVideo(timestamp: Long, d: ByteArray) {
            if (d.size < 2) return
            val b0 = d[0].toInt() and 0xff
            val keyframe: Boolean
            val codec: IngestCodec
            val packetType: Int
            val cts: Int
            val payloadAt: Int
            if (b0 and 0x80 != 0) {
                // Enhanced RTMP: frame type, packet type and a FourCC.
                if (d.size < 5) return
                keyframe = (b0 shr 4) and 0x07 == 1
                val fourCc = String(d, 1, 4, Charsets.US_ASCII)
                codec = when (fourCc) {
                    "avc1" -> IngestCodec.H264
                    "hvc1" -> IngestCodec.H265
                    else -> { Log.w(TAG, "Unsupported video codec $fourCc"); return }
                }
                when (b0 and 0x0f) {
                    0 -> { packetType = 0; cts = 0; payloadAt = 5 }
                    1 -> { packetType = 1; cts = if (d.size >= 8) si24(d, 5) else 0; payloadAt = 8 }
                    3 -> { packetType = 1; cts = 0; payloadAt = 5 }
                    else -> return
                }
            } else {
                keyframe = b0 shr 4 == 1
                codec = when (b0 and 0x0f) {
                    7 -> IngestCodec.H264
                    12 -> IngestCodec.H265
                    else -> { Log.w(TAG, "Unsupported video codec id ${b0 and 0x0f}"); return }
                }
                if (d.size < 5) return
                packetType = d[1].toInt()
                cts = si24(d, 2)
                payloadAt = 5
            }
            if (payloadAt > d.size) return
            when (packetType) {
                0 -> {
                    val parsed = if (codec == IngestCodec.H264) parseAvcConfig(d, payloadAt) else parseHevcConfig(d, payloadAt)
                    if (parsed != null) {
                        nalLengthSize = parsed.first
                        sink?.onVideoConfig(codec, parsed.second)
                    }
                }
                1 -> {
                    val annexB = toAnnexB(d, payloadAt) ?: return
                    sink?.onVideoFrame(timestamp, timestamp + cts, keyframe, annexB)
                }
            }
        }

        private fun handleAudio(timestamp: Long, d: ByteArray) {
            if (d.size < 2) return
            val format = (d[0].toInt() and 0xff) shr 4
            if (format != 10) return // AAC only
            when (d[1].toInt()) {
                0 -> sink?.onAudioConfig(d.copyOfRange(2, d.size))
                1 -> sink?.onAudioFrame(timestamp, d.copyOfRange(2, d.size))
            }
        }

        private fun toAnnexB(d: ByteArray, start: Int): ByteArray? {
            val out = ByteArrayOutputStream(d.size + 16)
            var i = start
            while (i + nalLengthSize <= d.size) {
                var len = 0
                for (k in 0 until nalLengthSize) len = (len shl 8) or (d[i + k].toInt() and 0xff)
                i += nalLengthSize
                if (len <= 0 || i + len > d.size) break
                out.write(START_CODE)
                out.write(d, i, len)
                i += len
            }
            return if (out.size() > 0) out.toByteArray() else null
        }

        private fun sendControl(type: Int, value: Int) {
            sendMessage(2, type, 0, 0, byteArrayOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte()))
        }

        private fun sendCommand(csid: Int, streamId: Int, vararg values: Any?) {
            sendMessage(csid, 20, streamId, 0, Amf0.encode(*values))
        }

        @Synchronized
        private fun sendMessage(csid: Int, type: Int, streamId: Int, timestamp: Int, payload: ByteArray) {
            val o = output
            var offset = 0
            var first = true
            while (first || offset < payload.size) {
                if (first) {
                    o.write(csid and 0x3f) // fmt 0
                    write24(o, timestamp)
                    write24(o, payload.size)
                    o.write(type)
                    o.write(streamId and 0xff); o.write((streamId shr 8) and 0xff)
                    o.write((streamId shr 16) and 0xff); o.write((streamId shr 24) and 0xff)
                } else {
                    o.write(0xC0 or (csid and 0x3f)) // fmt 3
                }
                val n = minOf(outChunkSize, payload.size - offset)
                o.write(payload, offset, n)
                offset += n
                first = false
            }
            o.flush()
        }
    }

    private class ChunkState {
        var timestamp = 0L
        var delta = 0L
        var length = 0
        var typeId = 0
        var streamId = 0
        var extended = false
        var buffer = ByteArray(0)
        var received = 0
    }

    private class CountingInputStream(inner: InputStream) : FilterInputStream(inner) {
        @Volatile var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
    }

    companion object {
        val START_CODE = byteArrayOf(0, 0, 0, 1)

        private fun be16(d: ByteArray, i: Int) = ((d[i].toInt() and 0xff) shl 8) or (d[i + 1].toInt() and 0xff)
        private fun be32(d: ByteArray, i: Int) = (be16(d, i) shl 16) or be16(d, i + 2)
        private fun si24(d: ByteArray, i: Int): Int {
            val v = ((d[i].toInt() and 0xff) shl 16) or ((d[i + 1].toInt() and 0xff) shl 8) or (d[i + 2].toInt() and 0xff)
            return if (v and 0x800000 != 0) v or -0x1000000 else v
        }
        private fun write24(o: OutputStream, v: Int) { o.write((v shr 16) and 0xff); o.write((v shr 8) and 0xff); o.write(v and 0xff) }

        /** AVCDecoderConfigurationRecord -> (NAL length size, [SPS..., PPS...] with start codes). */
        fun parseAvcConfig(d: ByteArray, at: Int): Pair<Int, List<ByteArray>>? = runCatching {
            var i = at
            val lengthSize = (d[i + 4].toInt() and 0x03) + 1
            i += 5
            val out = ArrayList<ByteArray>()
            val spsCount = d[i++].toInt() and 0x1f
            repeat(spsCount) {
                val len = be16(d, i); i += 2
                out += START_CODE + d.copyOfRange(i, i + len); i += len
            }
            val ppsCount = d[i++].toInt() and 0xff
            repeat(ppsCount) {
                val len = be16(d, i); i += 2
                out += START_CODE + d.copyOfRange(i, i + len); i += len
            }
            lengthSize to out
        }.getOrNull()

        /** HEVCDecoderConfigurationRecord -> (NAL length size, [VPS, SPS, PPS...] with start codes). */
        fun parseHevcConfig(d: ByteArray, at: Int): Pair<Int, List<ByteArray>>? = runCatching {
            val lengthSize = (d[at + 21].toInt() and 0x03) + 1
            var i = at + 22
            val arrays = d[i++].toInt() and 0xff
            val out = ArrayList<ByteArray>()
            repeat(arrays) {
                i++ // NAL unit type
                val count = be16(d, i); i += 2
                repeat(count) {
                    val len = be16(d, i); i += 2
                    out += START_CODE + d.copyOfRange(i, i + len); i += len
                }
            }
            lengthSize to out
        }.getOrNull()
    }
}
