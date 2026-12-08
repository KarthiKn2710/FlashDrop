package com.flashdrop.connectivity.nearby

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.flashdrop.connectivity.api.Advertisement
import com.flashdrop.connectivity.api.ListenEvent
import com.flashdrop.connectivity.api.TransferTransport
import com.flashdrop.connectivity.api.TransportCapabilities
import com.flashdrop.connectivity.tls.TlsEndpoint
import com.flashdrop.core.model.RemoteDevice
import com.flashdrop.core.model.TransportType
import com.flashdrop.protocol.FdtpLink
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.thread

/**
 * Nearby Connections transport (Google Play services): finds phones over Bluetooth and moves the
 * connection to the fastest radio both have (Wi-Fi Direct, hotspot or a shared Wi-Fi), with no
 * system prompt on either phone. It also works when Wi-Fi is off on one side.
 *
 * Nearby carries messages, not sockets, so a loopback bridge on each phone turns a TCP
 * connection into numbered byte payloads and back. The usual mutually authenticated TLS 1.3
 * session runs end to end through it: Nearby only ever sees encrypted bytes, and pairing works
 * exactly as on Wi-Fi.
 *
 *     sender TLS client <-> loopback <-> Nearby payloads <-> loopback <-> receiver TLS server
 *
 * Byte payloads rather than Nearby's stream payloads: a stream holds data back until a large
 * chunk fills, which stalls the few-hundred-byte TLS handshake.
 */
@Singleton
class NearbyTransport @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tls: TlsEndpoint,
) : TransferTransport {

    override val type = TransportType.NEARBY

    private val client: ConnectionsClient by lazy { Nearby.getConnectionsClient(context) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ownIds = ConcurrentHashMap.newKeySet<String>()

    /** Open Nearby connections by endpoint id, for both roles. */
    private val connections = ConcurrentHashMap<String, Bridge>()
    private val debug: Boolean get() = Log.isLoggable(TAG, Log.DEBUG)

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val bytes = payload.asBytes() ?: return
            connections[endpointId]?.receive(bytes)
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            connections[endpointId]?.transferUpdate(update)
        }
    }

    override fun capabilities() = TransportCapabilities(priority = 3, needsSharedNetwork = false, supportsManualAddress = false)

    override fun isAvailable(): Boolean {
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) return false
        if (requiredPermissions().any { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }) return false
        val bluetoothOn = context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        val wifiOn = context.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled == true
        return bluetoothOn || wifiOn
    }

    // ---- discovery -----------------------------------------------------------------------

    /**
     * Nearby allows one discovery per app at a time, so every collector shares this one; it runs
     * while anyone collects.
     */
    private val sharedDiscovery: Flow<List<RemoteDevice>> by lazy {
        callbackFlow {
            val found = LinkedHashMap<String, RemoteDevice>() // endpoint id -> device
            val callback = object : EndpointDiscoveryCallback() {
                override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
                    if (info.serviceId != SERVICE_ID) return
                    val device = parse(endpointId, info.endpointName) ?: return
                    if (device.id in ownIds) return
                    synchronized(found) {
                        found[endpointId] = device
                        trySend(found.values.toList())
                    }
                }

                override fun onEndpointLost(endpointId: String) {
                    synchronized(found) {
                        if (found.remove(endpointId) != null) trySend(found.values.toList())
                    }
                }
            }
            trySend(emptyList())
            try {
                client.stopDiscovery()
                client.startDiscovery(SERVICE_ID, callback, DiscoveryOptions.Builder().setStrategy(STRATEGY).build()).await()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Nearby discovery could not start: ${e.message}")
            }
            awaitClose { client.stopDiscovery() }
        }.shareIn(scope, SharingStarted.WhileSubscribed(), replay = 1)
    }

    override fun discover(): Flow<List<RemoteDevice>> = sharedDiscovery

    // ---- client --------------------------------------------------------------------------

    override suspend fun connect(device: RemoteDevice): FdtpLink {
        val endpointId = device.host
        // A stale connection to the same endpoint (a link that stalled) must go first, or Nearby
        // refuses the new one.
        connections[endpointId]?.let {
            it.shutdown()
            delay(STALE_DISCONNECT_MS)
        }
        val bridge = Bridge(endpointId)
        connections.put(endpointId, bridge)?.shutdown(disconnect = false)
        var server: ServerSocket? = null
        try {
            val lifecycle = object : ConnectionLifecycleCallback() {
                override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
                    // Both sides accept straight away: who is who is settled by TLS and pairing.
                    client.acceptConnection(endpointId, payloads)
                }

                override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
                    bridge.result.complete(resolution.status.isSuccess)
                }

                override fun onDisconnected(endpointId: String) {
                    bridge.shutdown()
                }
            }
            try {
                client.requestConnection(LOCAL_NAME, endpointId, lifecycle).await()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                throw IOException("Could not reach the other device over Nearby (${e.message})", e)
            }
            val connected = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { bridge.result.await() } == true
            if (!connected) throw IOException("The other device did not answer over Nearby")

            // The TLS client connects to this one-shot loopback listener, which feeds the bridge.
            val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
            server = listener
            thread(name = "nearby-accept", isDaemon = true) {
                try {
                    listener.soTimeout = BRIDGE_ACCEPT_TIMEOUT_MS
                    bridge.start(listener.accept())
                } catch (e: IOException) {
                    bridge.shutdown()
                } finally {
                    closeQuietly(listener)
                }
            }
            val link = tls.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), listener.localPort), null)
            return BridgedLink(link) {
                // The bridge closes itself once both sides have said goodbye; this is the backstop.
                scope.launch {
                    delay(CLOSE_GRACE_MS)
                    bridge.shutdown()
                }
            }
        } catch (e: Throwable) {
            server?.let(::closeQuietly)
            bridge.shutdown()
            throw e
        }
    }

    private class BridgedLink(private val link: FdtpLink, private val onClose: () -> Unit) : FdtpLink by link {
        override fun close() {
            link.close()
            onClose()
        }
    }

    // ---- server --------------------------------------------------------------------------

    override fun listen(advertisement: Advertisement): Flow<ListenEvent> = callbackFlow {
        val server = tls.openServer()
        val port = server.localPort
        ownIds.add(advertisement.ephemeralId)
        val mine = ConcurrentHashMap.newKeySet<String>()

        val lifecycle = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
                // Nearby only offers a connection from an endpoint once any earlier one is gone, so
                // a leftover bridge is just dropped: disconnecting would end this new connection.
                connections.put(endpointId, Bridge(endpointId))?.shutdown(disconnect = false)
                mine.add(endpointId)
                client.acceptConnection(endpointId, payloads)
            }

            override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
                val bridge = connections[endpointId] ?: return
                if (!resolution.status.isSuccess) {
                    bridge.shutdown()
                    return
                }
                bridge.result.complete(true)
                // Join the connection to a loopback socket into our own TLS server.
                launch(Dispatchers.IO) {
                    try {
                        bridge.start(Socket(InetAddress.getLoopbackAddress(), port))
                    } catch (e: IOException) {
                        bridge.shutdown()
                    }
                }
            }

            override fun onDisconnected(endpointId: String) {
                mine.remove(endpointId)
                connections[endpointId]?.shutdown()
            }
        }

        try {
            client.stopAdvertising()
            client.startAdvertising(
                encode(advertisement), SERVICE_ID, lifecycle, AdvertisingOptions.Builder().setStrategy(STRATEGY).build(),
            ).await()
            trySend(ListenEvent.Started(TransportType.NEARBY, emptyList(), port))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Nearby advertising could not start: ${e.message}")
        }
        launch(Dispatchers.IO) {
            tls.acceptLoop(server) { link -> trySend(ListenEvent.Incoming(TransportType.NEARBY, link)).isSuccess }
        }

        awaitClose {
            ownIds.remove(advertisement.ephemeralId)
            client.stopAdvertising()
            for (endpointId in mine) connections[endpointId]?.shutdown()
            closeQuietly(server)
        }
    }

    // ---- the bridge ----------------------------------------------------------------------

    /**
     * Joins one loopback socket to one Nearby connection. Each frame is a byte payload of at most
     * 32 KB: an 8-byte sequence number, a type byte (data or close) and the data. Frames are put
     * back in order on arrival, and only a limited number may be in flight, so a fast sender
     * cannot pile up memory in Play services.
     */
    private inner class Bridge(private val endpointId: String) {
        val result = CompletableDeferred<Boolean>()

        private val inbound = LinkedBlockingQueue<ByteArray>()
        private val early = TreeMap<Long, ByteArray>()
        private var nextIn = 0L
        private var nextOut = 0L
        private val permits = Semaphore(MAX_IN_FLIGHT)
        private val inFlight = ConcurrentHashMap.newKeySet<Long>()
        private val ended = AtomicBoolean()
        private val halvesOpen = AtomicInteger(2)
        @Volatile private var socket: Socket? = null

        /** Called with every payload from the peer, on a Play services thread. */
        fun receive(frame: ByteArray) {
            if (frame.size < HEADER_BYTES) return
            val header = ByteBuffer.wrap(frame, 0, HEADER_BYTES)
            val seq = header.long
            val body = if (frame[8] == FRAME_CLOSE) CLOSE else frame.copyOfRange(HEADER_BYTES, frame.size)
            if (debug) Log.d(TAG, "$endpointId in #$seq type=${frame[8]} ${frame.size - HEADER_BYTES} B (expecting #$nextIn)")
            synchronized(early) {
                if (seq < nextIn) return
                early[seq] = body
                while (true) {
                    val next = early.remove(nextIn) ?: break
                    inbound.put(next)
                    nextIn++
                }
            }
        }

        fun transferUpdate(update: PayloadTransferUpdate) {
            if (update.status != PayloadTransferUpdate.Status.IN_PROGRESS && inFlight.remove(update.payloadId)) permits.release()
        }

        /** Starts copying both ways; frames that arrived before this are already queued. */
        fun start(socket: Socket) {
            if (ended.get()) {
                closeQuietly(socket)
                return
            }
            this.socket = socket
            socket.tcpNoDelay = true
            thread(name = "nearby-in", isDaemon = true) {
                try {
                    val out = socket.getOutputStream()
                    while (true) {
                        val chunk = inbound.take()
                        if (chunk === CLOSE) break
                        out.write(chunk)
                        out.flush()
                    }
                    // The peer has sent everything: pass the end on to our side.
                    socket.shutdownOutput()
                    halfClosed()
                } catch (e: Exception) {
                    shutdown()
                }
            }
            thread(name = "nearby-out", isDaemon = true) {
                try {
                    val input = socket.getInputStream()
                    val buffer = ByteArray(MAX_FRAME_BYTES - HEADER_BYTES)
                    while (true) {
                        var filled = input.read(buffer)
                        if (filled < 0) break
                        // Fill the frame with whatever else is already waiting: fewer, fuller
                        // payloads are much faster (a TLS record is only 16 KB), and nothing
                        // waits for data that has not arrived yet.
                        while (filled < buffer.size && input.available() > 0) {
                            val more = input.read(buffer, filled, buffer.size - filled)
                            if (more <= 0) break
                            filled += more
                        }
                        if (filled > 0) send(FRAME_DATA, buffer, filled)
                    }
                    send(FRAME_CLOSE, buffer, 0)
                    // Let the last frames arrive before the connection can be dropped.
                    val deadline = System.currentTimeMillis() + CLOSE_GRACE_MS
                    while (inFlight.isNotEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50)
                    halfClosed()
                    // Our side is finished. If the peer never says goodbye (the link stalled), do
                    // not keep the connection: it would block the next one from this endpoint.
                    Thread.sleep(CLOSE_GRACE_MS)
                    shutdown()
                } catch (e: Exception) {
                    shutdown()
                }
            }
        }

        private fun send(type: Byte, data: ByteArray, length: Int) {
            if (!permits.tryAcquire(SEND_STALL_SECONDS, TimeUnit.SECONDS)) throw IOException("Nearby stalled")
            if (ended.get()) throw IOException("Closed")
            val frame = ByteBuffer.allocate(HEADER_BYTES + length).putLong(nextOut++).put(type).put(data, 0, length).array()
            val payload = Payload.fromBytes(frame)
            if (debug) Log.d(TAG, "$endpointId out #${nextOut - 1} type=$type $length B, in flight ${inFlight.size}")
            inFlight.add(payload.id)
            client.sendPayload(endpointId, payload).addOnFailureListener {
                if (inFlight.remove(payload.id)) permits.release()
                shutdown()
            }
        }

        private fun halfClosed() {
            if (halvesOpen.decrementAndGet() == 0) shutdown()
        }

        /**
         * Ends everything at once; safe to call more than once and from any thread. Without
         * [disconnect] the Nearby connection itself is left alone (it is already gone or reused).
         */
        fun shutdown(disconnect: Boolean = true) {
            if (!ended.compareAndSet(false, true)) return
            if (debug) Log.d(TAG, "$endpointId bridge shut down (disconnect=$disconnect)")
            result.complete(false)
            connections.remove(endpointId, this)
            socket?.let(::closeQuietly)
            inbound.offer(CLOSE)
            permits.release(MAX_IN_FLIGHT)
            if (disconnect) client.disconnectFromEndpoint(endpointId)
        }
    }

    // ---- helpers -------------------------------------------------------------------------

    private fun closeQuietly(closeable: java.io.Closeable) {
        try {
            closeable.close()
        } catch (_: IOException) {
        }
    }

    private fun requiredPermissions(): List<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.NEARBY_WIFI_DEVICES,
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> listOf(
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION,
        )
        else -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    /** Endpoint name: protocol version, ephemeral id and display name; nothing identifying. */
    private fun encode(advertisement: Advertisement): String =
        listOf(NAME_TAG, PROTOCOL_MAJOR.toString(), advertisement.ephemeralId.take(40), advertisement.displayName.take(40))
            .joinToString(SEPARATOR)

    private fun parse(endpointId: String, endpointName: String): RemoteDevice? {
        val parts = endpointName.split(SEPARATOR, limit = 4)
        if (parts.size < 3 || parts[0] != NAME_TAG) return null
        val major = parts[1].toIntOrNull() ?: return null
        val id = parts[2].takeIf { it.isNotEmpty() } ?: return null
        // Unauthenticated, display-only name; identity is established by pairing.
        val name = parts.getOrNull(3)?.take(64)?.ifBlank { null } ?: "FlashDrop device"
        return RemoteDevice(id, name, TransportType.NEARBY, host = endpointId, port = 0, protocolMajor = major)
    }

    private companion object {
        const val TAG = "NearbyTransport"
        const val SERVICE_ID = "com.flashdrop.transfer"
        const val NAME_TAG = "FD"
        const val SEPARATOR = "|"
        const val LOCAL_NAME = "FlashDrop"
        const val PROTOCOL_MAJOR = 1
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val BRIDGE_ACCEPT_TIMEOUT_MS = 15_000
        const val CLOSE_GRACE_MS = 5_000L
        const val STALE_DISCONNECT_MS = 500L
        const val SEND_STALL_SECONDS = 30L

        const val HEADER_BYTES = 9
        const val MAX_FRAME_BYTES = ConnectionsClient.MAX_BYTES_DATA_SIZE
        const val MAX_IN_FLIGHT = 256
        const val FRAME_DATA: Byte = 0
        const val FRAME_CLOSE: Byte = 1

        /** Marks the end of the peer's data in the inbound queue (compared by identity). */
        val CLOSE = ByteArray(0)

        /** One-to-one with high bandwidth: Nearby upgrades to Wi-Fi after connecting. */
        val STRATEGY: Strategy = Strategy.P2P_POINT_TO_POINT
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class NearbyModule {
    @Binds
    @IntoSet
    abstract fun bindNearbyTransport(transport: NearbyTransport): TransferTransport
}
