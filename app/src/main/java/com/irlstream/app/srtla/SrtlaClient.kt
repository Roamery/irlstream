package com.irlstream.app.srtla

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val TAG = "srtla"
private const val SERVER_SILENCE_NANOS = 5_000_000_000L

data class LinkStats(val name: String, val kbps: Long, val rttMs: Int, val inFlight: Int, val active: Boolean)

interface SrtlaClientListener {
    /** The bonded tunnel is ready: point the SRT sender at srt://127.0.0.1:[localPort]. */
    fun onSrtlaReady(localPort: Int)
    fun onSrtlaError(message: String)
}

/**
 * SRTLA bonding client, ported from Moblin (MIT, Erik Moqvist). SRTLA was designed by
 * rationalsa for BELABOX.
 *
 * The SRT sender talks to a UDP socket on localhost. Every packet it sends is forwarded over the
 * best-scoring network (cellular, Wi-Fi, Ethernet), and replies from the server are sent back to
 * the SRT sender. With [passThrough] = true it is a plain SRT relay over the default network, which
 * is still useful because it exposes RTT and packets-in-flight for adaptive bitrate.
 */
class SrtlaClient(
    context: Context,
    private val passThrough: Boolean,
    private val listener: SrtlaClientListener,
) : RemoteConnectionListener {
    private enum class State { IDLE, WAIT_FOR_SOCKET, WAIT_FOR_PROBE, WAIT_FOR_GROUP_ID, WAIT_FOR_REGISTERED, RUNNING }

    // Network callbacks, socket threads and timers can still hand in work after stop(). Once the executor is
    // shut down that work is dropped quietly (a plain executor throws RejectedExecutionException on those
    // threads and the app crashes), and timers still waiting are cancelled.
    private val executor = ScheduledThreadPoolExecutor(1, { Thread(it, "srtla-client") }, ThreadPoolExecutor.DiscardPolicy())
        .apply {
            executeExistingDelayedTasksAfterShutdownPolicy = false
            continueExistingPeriodicTasksAfterShutdownPolicy = false
        }
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val networkCallbacks = mutableListOf<ConnectivityManager.NetworkCallback>()
    private val connections = mutableListOf<RemoteConnection>()
    private val networksByConnection = HashMap<RemoteConnection, Network>()
    private var state = State.IDLE
    private var host = ""
    private var port = 0
    private var groupId: ByteArray? = null
    private var localSocket: DatagramSocket? = null
    private var localPeer: InetSocketAddress? = null
    private var connectTimeout: ScheduledFuture<*>? = null
    private val priorities = mutableMapOf("Cellular" to 1f, "WiFi" to 1f, "Ethernet" to 1f)

    @Volatile private var latestSrtRttMs = 0.0
    @Volatile private var totalInFlight = 0
    @Volatile private var linkStats: List<LinkStats> = emptyList()
    private var lastStatsNanos = System.nanoTime()
    /** When the server last sent something; 0 = not yet. A live SRT receiver answers many times a second. */
    private var lastFromServerNanos = 0L

    fun start(host: String, port: Int) = executor.execute {
        this.host = host
        this.port = port
        state = State.WAIT_FOR_SOCKET
        startLocalListener()
        if (passThrough) {
            addConnection("Default", null)
        } else {
            requestNetwork("Cellular", NetworkCapabilities.TRANSPORT_CELLULAR)
            requestNetwork("WiFi", NetworkCapabilities.TRANSPORT_WIFI)
            requestNetwork("Ethernet", NetworkCapabilities.TRANSPORT_ETHERNET)
        }
        connectTimeout = executor.schedule({
            if (state != State.RUNNING) fail("Could not connect to $host:$port")
        }, 12, TimeUnit.SECONDS)
        executor.scheduleWithFixedDelay({ updateStats() }, 1, 1, TimeUnit.SECONDS)
    }

    fun stop() {
        executor.execute {
            for (callback in networkCallbacks) {
                try {
                    connectivity.unregisterNetworkCallback(callback)
                } catch (_: Exception) {
                }
            }
            networkCallbacks.clear()
            connections.forEach { it.stop("Stopping stream") }
            connections.clear()
            networksByConnection.clear()
            localSocket?.close()
            localSocket = null
            state = State.IDLE
        }
        executor.shutdown()
    }

    fun setPriority(name: String, priority: Float) = executor.execute {
        priorities[name] = priority
        connections.filter { it.name == name }.forEach { it.priority = priority }
    }

    /** Smoothed values for adaptive bitrate: RTT from SRT ACKs and total packets in flight. */
    fun rttMs(): Double = latestSrtRttMs
    fun packetsInFlight(): Int = totalInFlight
    fun links(): List<LinkStats> = linkStats

    private fun requestNetwork(name: String, transport: Int) {
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(transport)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                executor.execute { if (state != State.IDLE) addConnection(name, network) }
            }

            override fun onLost(network: Network) {
                executor.execute { removeConnection(network) }
            }
        }
        try {
            connectivity.requestNetwork(request, callback)
            networkCallbacks.add(callback)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot request $name network: ${e.message}")
        }
    }

    private fun addConnection(name: String, network: Network?) {
        if (state == State.IDLE) return
        if (network != null && networksByConnection.values.contains(network)) return
        val connection = RemoteConnection(name, network, passThrough, priorities[name] ?: 1f, executor, this)
        connections.add(connection)
        if (network != null) networksByConnection[connection] = network
        Log.i(TAG, "Adding link $name")
        connection.start(host, port)
        groupId?.let { connection.register(it) }
    }

    private fun removeConnection(network: Network) {
        val connection = networksByConnection.entries.firstOrNull { it.value == network }?.key ?: return
        Log.i(TAG, "Removing link ${connection.name}")
        connection.stop("Network lost")
        connections.remove(connection)
        networksByConnection.remove(connection)
    }

    private fun startLocalListener() {
        // IPv4 on purpose: the sender is pointed at 127.0.0.1, and getLoopbackAddress() is ::1 on Android.
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        localSocket = socket
        thread(name = "srtla-local", isDaemon = true) {
            val buffer = ByteArray(2048)
            while (true) {
                val datagram = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(datagram)
                } catch (e: Exception) {
                    return@thread
                }
                val packet = buffer.copyOf(datagram.length)
                val from = InetSocketAddress(datagram.address, datagram.port)
                executor.execute {
                    localPeer = from
                    handleLocalPacket(packet)
                }
            }
        }
    }

    private fun handleLocalPacket(packet: ByteArray) {
        if (packet.size < SRT_HEADER_SIZE) return
        val best = connections.maxByOrNull { it.score() } ?: return
        if (best.score() < 0) return
        best.sendSrtPacket(packet)
        countInFlight()
    }

    /** Kept current with every packet, because adaptive bitrate looks at it five times a second. */
    private fun countInFlight() {
        var count = 0
        for (connection in connections) count += connection.inFlightCount
        totalInFlight = count
    }

    private fun fail(message: String) {
        if (state == State.IDLE) return
        Log.w(TAG, "Failed: $message")
        listener.onSrtlaError(message)
    }

    private fun becomeReady() {
        state = State.RUNNING
        connectTimeout?.cancel(false)
        listener.onSrtlaReady(localSocket?.localPort ?: 0)
    }

    private fun updateStats() {
        val now = System.nanoTime()
        val seconds = ((now - lastStatsNanos) / 1e9).coerceAtLeast(0.001)
        lastStatsNanos = now
        countInFlight()
        linkStats = connections.map {
            LinkStats(it.name, (it.pollBytesSent() * 8 / 1000 / seconds).toLong(), it.rttMs, it.inFlightCount, it.isRegistered)
        }
        // The sender never notices a dead receiver by itself: after a dropout the server has closed the session and
        // ignores what still arrives, so only a new connection gets the stream back.
        if (state == State.RUNNING && lastFromServerNanos != 0L && now - lastFromServerNanos > SERVER_SILENCE_NANOS) {
            lastFromServerNanos = 0
            fail("Connection lost")
        }
    }

    override fun onSocketConnected(connection: RemoteConnection) {
        if (state != State.WAIT_FOR_SOCKET && state != State.WAIT_FOR_PROBE) return
        if (passThrough) {
            becomeReady()
        } else {
            connection.probe()
            state = State.WAIT_FOR_PROBE
        }
    }

    override fun onRegNgp(connection: RemoteConnection) {
        if (state != State.WAIT_FOR_PROBE) return
        connection.sendReg1()
        state = State.WAIT_FOR_GROUP_ID
    }

    override fun onReg2(groupId: ByteArray) {
        if (state != State.WAIT_FOR_GROUP_ID) return
        this.groupId = groupId
        connections.forEach { it.register(groupId) }
        state = State.WAIT_FOR_REGISTERED
    }

    override fun onRegistered() {
        if (state == State.WAIT_FOR_REGISTERED) becomeReady()
    }

    override fun onPacketFromServer(packet: ByteArray) {
        lastFromServerNanos = System.nanoTime()
        val socket = localSocket ?: return
        val peer = localPeer ?: return
        try {
            socket.send(DatagramPacket(packet, packet.size, peer))
        } catch (_: Exception) {
        }
    }

    override fun onSrtAck(sn: Long, rttUs: Long?) {
        if (rttUs != null) latestSrtRttMs = rttUs / 1000.0
        connections.forEach { it.handleSrtAckSn(sn) }
        countInFlight()
    }

    override fun onSrtNak(sn: Long) {
        connections.forEach { it.handleSrtNakSn(sn) }
    }

    override fun onSrtlaAck(sn: Long) {
        connections.forEach { it.handleSrtlaAckSn(sn) }
        countInFlight()
    }
}
