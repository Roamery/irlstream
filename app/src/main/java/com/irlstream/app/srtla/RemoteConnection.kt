package com.irlstream.app.srtla

import android.net.Network
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val TAG = "srtla"

private const val WINDOW_DEFAULT = 20
private const val WINDOW_MINIMUM = 1
private const val WINDOW_MAXIMUM = 60
private const val WINDOW_STABLE_MINIMUM = 10
private const val WINDOW_STABLE_MAXIMUM = 20
private const val WINDOW_MULTIPLY = 1000
private const val WINDOW_DECREMENT = 100
private const val WINDOW_INCREMENT = 30

interface RemoteConnectionListener {
    fun onSocketConnected(connection: RemoteConnection)
    fun onRegNgp(connection: RemoteConnection)
    fun onReg2(groupId: ByteArray)
    fun onRegistered()
    fun onPacketFromServer(packet: ByteArray)
    fun onSrtAck(sn: Long, rttUs: Long?)
    fun onSrtNak(sn: Long)
    fun onSrtlaAck(sn: Long)
}

/**
 * One network path (cellular, Wi-Fi, Ethernet, or the default route in plain SRT mode) to the
 * SRTLA/SRT server. All methods except the socket threads run on [executor].
 */
class RemoteConnection(
    val name: String,
    private val network: Network?,
    private val passThrough: Boolean,
    @Volatile var priority: Float,
    private val executor: ScheduledExecutorService,
    private val listener: RemoteConnectionListener,
) {
    private enum class State { IDLE, CONNECTING, SHOULD_SEND_REGISTER, WAIT_FOR_REGISTER, REGISTERED }

    private var state = State.IDLE
    private var socket: DatagramSocket? = null
    private var generation = 0
    private var host = ""
    private var port = 0
    private var groupId = ByteArray(0)
    private var hasFullGroupId = false
    private val packetsInFlight = HashSet<Long>()
    private var windowSize = 0
    private var latestReceivedNanos = System.nanoTime()
    private val keepaliveBaseNanos = System.nanoTime()
    private var connectTimer: ScheduledFuture<*>? = null
    private var keepaliveTimer: ScheduledFuture<*>? = null

    var rttMs = 0
        private set
    private var bytesSentSinceLastPoll = 0L

    val inFlightCount: Int get() = packetsInFlight.size
    val isRegistered: Boolean get() = state == State.REGISTERED

    fun start(host: String, port: Int) {
        this.host = host
        this.port = port
        startInternal()
    }

    private fun startInternal() {
        if (state != State.IDLE) return
        state = State.CONNECTING
        val myGeneration = ++generation
        thread(name = "srtla-$name", isDaemon = true) { socketThread(myGeneration) }
    }

    private fun socketThread(myGeneration: Int) {
        val newSocket: DatagramSocket
        try {
            val addresses: Array<InetAddress> = network?.getAllByName(host) ?: InetAddress.getAllByName(host)
            val address = addresses.firstOrNull { it is Inet4Address } ?: addresses.first()
            newSocket = DatagramSocket()
            network?.bindSocket(newSocket)
            newSocket.connect(address, port)
        } catch (e: Exception) {
            Log.i(TAG, "$name: connect failed: ${e.message}")
            executor.execute {
                if (generation == myGeneration) {
                    state = State.IDLE
                    executor.schedule({ if (generation == myGeneration) startInternal() }, 2, TimeUnit.SECONDS)
                }
            }
            return
        }
        executor.execute {
            if (generation != myGeneration) {
                newSocket.close()
            } else {
                socket = newSocket
                handleSocketReady()
            }
        }
        val buffer = ByteArray(2048)
        while (true) {
            val datagram = DatagramPacket(buffer, buffer.size)
            try {
                newSocket.receive(datagram)
            } catch (e: Exception) {
                return
            }
            if (datagram.length < 2) continue
            val packet = buffer.copyOf(datagram.length)
            executor.execute {
                if (generation == myGeneration) handlePacketFromServer(packet)
            }
        }
    }

    fun stop(reason: String) {
        Log.d(TAG, "$name: stop ($reason)")
        generation++
        socket?.close()
        socket = null
        connectTimer?.cancel(false)
        keepaliveTimer?.cancel(false)
        state = State.IDLE
    }

    private fun reconnect(reason: String) {
        stop(reason)
        startInternal()
    }

    /** Higher is better. Moblin's link scheduler: free window per packet in flight, scaled by priority. */
    fun score(): Int {
        if (state != State.REGISTERED) return -1
        if (passThrough) return 1
        if (priority == 0f) return -1
        val score = windowSize / (packetsInFlight.size + 1)
        return when {
            windowSize > WINDOW_STABLE_MAXIMUM * WINDOW_MULTIPLY -> (score * priority).toInt()
            windowSize > WINDOW_STABLE_MINIMUM * WINDOW_MULTIPLY -> {
                val factor = (windowSize - WINDOW_STABLE_MINIMUM * WINDOW_MULTIPLY).toFloat() /
                    ((WINDOW_STABLE_MAXIMUM - WINDOW_STABLE_MINIMUM) * WINDOW_MULTIPLY)
                (score * (1 + (priority - 1) * factor)).toInt()
            }
            else -> score
        }
    }

    fun pollBytesSent(): Long {
        val value = bytesSentSinceLastPoll
        bytesSentSinceLastPoll = 0
        return value
    }

    fun sendSrtPacket(packet: ByteArray) {
        if (isSrtDataPacket(packet)) {
            packetsInFlight.add(srtSequenceNumber(packet))
        }
        send(packet)
    }

    fun probe() {
        groupId = randomBytes(256)
        sendReg2()
    }

    fun register(groupId: ByteArray) {
        this.groupId = groupId
        hasFullGroupId = true
        if (state == State.SHOULD_SEND_REGISTER) {
            sendReg2()
            state = State.WAIT_FOR_REGISTER
        }
    }

    fun sendReg1() {
        groupId = randomBytes(256)
        val packet = createSrtlaPacket(SrtlaType.REG1, 2 + groupId.size)
        groupId.copyInto(packet, 2)
        send(packet)
    }

    fun handleSrtAckSn(ackSn: Long) {
        packetsInFlight.removeAll { isSrtSnAcked(it, ackSn) }
    }

    fun handleSrtNakSn(sn: Long) {
        if (!packetsInFlight.remove(sn)) return
        windowSize = maxOf(windowSize - WINDOW_DECREMENT, WINDOW_MINIMUM * WINDOW_MULTIPLY)
    }

    fun handleSrtlaAckSn(sn: Long) {
        if (packetsInFlight.remove(sn) && packetsInFlight.size * WINDOW_MULTIPLY > windowSize) {
            windowSize += WINDOW_INCREMENT - 1
        }
        windowSize = minOf(windowSize + 1, WINDOW_MAXIMUM * WINDOW_MULTIPLY)
    }

    private fun handleSocketReady() {
        connectTimer?.cancel(false)
        val myGeneration = generation
        connectTimer = executor.schedule({
            if (generation == myGeneration && state != State.REGISTERED) reconnect("Connection timeout")
        }, 5, TimeUnit.SECONDS)
        latestReceivedNanos = System.nanoTime()
        packetsInFlight.clear()
        windowSize = WINDOW_DEFAULT * WINDOW_MULTIPLY
        if (passThrough) {
            state = State.REGISTERED
            connectTimer?.cancel(false)
        } else if (state == State.SHOULD_SEND_REGISTER || hasFullGroupId) {
            sendReg2()
            state = State.WAIT_FOR_REGISTER
        } else {
            state = State.SHOULD_SEND_REGISTER
        }
        listener.onSocketConnected(this)
    }

    private fun send(packet: ByteArray) {
        val s = socket ?: return
        try {
            s.send(DatagramPacket(packet, packet.size))
            bytesSentSinceLastPoll += packet.size
        } catch (e: Exception) {
            Log.d(TAG, "$name: send failed: ${e.message}")
        }
    }

    private fun sendReg2() {
        val packet = createSrtlaPacket(SrtlaType.REG2, 2 + groupId.size)
        groupId.copyInto(packet, 2)
        send(packet)
    }

    private fun keepaliveTimeMs() = (System.nanoTime() - keepaliveBaseNanos) / 1_000_000

    private fun sendKeepalive() {
        val packet = createSrtlaPacket(SrtlaType.KEEPALIVE, 2 + 8)
        packet.putI64(2, keepaliveTimeMs())
        send(packet)
    }

    private fun handlePacketFromServer(packet: ByteArray) {
        latestReceivedNanos = System.nanoTime()
        if (isSrtDataPacket(packet)) {
            listener.onPacketFromServer(packet)
            return
        }
        val type = srtControlType(packet)
        if (!passThrough && SrtlaType.isSrtla(type)) {
            handleSrtlaControl(type, packet)
            return
        }
        if (packet.size >= SRT_HEADER_SIZE) {
            when (type) {
                SrtType.ACK -> if (packet.size >= 20) {
                    val rttUs = if (packet.size >= 24) packet.u32(20) else null
                    listener.onSrtAck(packet.u32(16), rttUs)
                }
                SrtType.NAK -> processSrtNak(packet) { listener.onSrtNak(it) }
            }
        }
        listener.onPacketFromServer(packet)
    }

    private fun handleSrtlaControl(type: Int, packet: ByteArray) {
        when (type) {
            SrtlaType.KEEPALIVE -> if (packet.size >= 10) {
                rttMs = (keepaliveTimeMs() - packet.i64(2)).coerceIn(0, 10_000).toInt()
            }
            SrtlaType.ACK -> {
                var offset = 4
                while (offset + 4 <= packet.size) {
                    listener.onSrtlaAck(packet.u32(offset))
                    offset += 4
                }
            }
            SrtlaType.REG2 -> {
                if (packet.size != 258 || groupId.size != 256) return
                for (i in 0 until 128) {
                    if (packet[2 + i] != groupId[i]) {
                        Log.i(TAG, "$name: wrong group id in reg2")
                        return
                    }
                }
                listener.onReg2(packet.copyOfRange(2, 258))
            }
            SrtlaType.REG3 -> {
                if (state != State.WAIT_FOR_REGISTER) return
                state = State.REGISTERED
                connectTimer?.cancel(false)
                Log.i(TAG, "$name: registered")
                listener.onRegistered()
                val myGeneration = generation
                keepaliveTimer = executor.scheduleWithFixedDelay({
                    if (generation != myGeneration) return@scheduleWithFixedDelay
                    sendKeepalive()
                    if (System.nanoTime() - latestReceivedNanos > 5_000_000_000L) {
                        reconnect("No packet received in 5 seconds")
                    }
                }, 1, 1, TimeUnit.SECONDS)
            }
            SrtlaType.REG_NGP -> listener.onRegNgp(this)
            SrtlaType.REG_ERR, SrtlaType.REG_NAK -> Log.i(TAG, "$name: register rejected ($type)")
        }
    }

    companion object {
        private val random = SecureRandom()
        fun randomBytes(count: Int) = ByteArray(count).also { random.nextBytes(it) }
    }
}
