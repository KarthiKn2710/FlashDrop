package com.flashdrop.connectivity.aware

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySession
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareNetworkInfo
import android.net.wifi.aware.WifiAwareNetworkSpecifier
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.system.OsConstants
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
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Wi-Fi Aware (Neighbor Awareness Networking) transport: phone to phone without a router and
 * without forming a Wi-Fi Direct group, so the phones stay on their Wi-Fi networks.
 *
 * The receiver publishes a "flashdrop" service whose info carries the same non-identifying fields
 * as LAN discovery. A sender subscribes, finds it and asks for a connection with a short message.
 * The receiver then offers a data path for that sender, secured with a random passphrase it sends
 * back, on which its TLS port listens. The sender requests the same data path and opens the usual
 * mutually authenticated TLS 1.3 socket over it. From there the FDTP session is the same as on LAN.
 */
@Singleton
@SuppressLint("MissingPermission") // every entry point is gated by isAvailable()
class WifiAwareTransport @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tls: TlsEndpoint,
) : TransferTransport {

    override val type = TransportType.WIFI_AWARE

    private val hasHardware: Boolean by lazy {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)
    }
    private val manager: WifiAwareManager? by lazy {
        if (hasHardware) context.getSystemService(WifiAwareManager::class.java) else null
    }
    private val connectivity: ConnectivityManager by lazy { context.getSystemService(ConnectivityManager::class.java) }
    private val handler = Handler(Looper.getMainLooper())
    private val ownIds = ConcurrentHashMap.newKeySet<String>()

    override fun capabilities() = TransportCapabilities(priority = 2, needsSharedNetwork = false, supportsManualAddress = false)

    /** Hardware present, Aware usable right now (Wi-Fi on, not blocked by another mode), permission. */
    override fun isAvailable(): Boolean {
        val manager = manager ?: return false
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED &&
            manager.isAvailable
    }

    // ---- discovery -----------------------------------------------------------------------

    override fun discover(): Flow<List<RemoteDevice>> = callbackFlow {
        trySend(emptyList())
        if (!waitForTurn()) {
            awaitClose {}
            return@callbackFlow
        }
        val session = try {
            attach()
        } catch (e: IOException) {
            Log.i(TAG, "Wi-Fi Aware discovery unavailable: ${e.message}")
            close()
            awaitClose {}
            return@callbackFlow
        }
        val found = LinkedHashMap<String, RemoteDevice>()
        val events = SessionEvents<SubscribeDiscoverySession>()
        session.subscribe(SubscribeConfig.Builder().setServiceName(SERVICE_NAME).build(), events, handler)
        launch {
            for ((_, info) in events.discovered) {
                val device = parse(info) ?: continue
                if (device.id in ownIds) continue
                found[device.id] = device
                trySend(found.values.toList())
            }
        }
        awaitClose {
            events.session?.close()
            session.close()
        }
    }.flowOn(Dispatchers.Main)

    // ---- client --------------------------------------------------------------------------

    override suspend fun connect(device: RemoteDevice): FdtpLink = withContext(Dispatchers.Main) {
        val session = attach()
        val events = SessionEvents<SubscribeDiscoverySession>()
        var callback: ConnectivityManager.NetworkCallback? = null
        try {
            // A fresh subscription: discovery may have ended, and a peer handle only lives as long
            // as the session that found it.
            session.subscribe(SubscribeConfig.Builder().setServiceName(SERVICE_NAME).build(), events, handler)
            val subscription = withTimeoutOrNull(START_TIMEOUT_MS) { events.started.await() }
                ?: throw IOException("Wi-Fi Aware did not start")
            val peer = withTimeoutOrNull(LOOKUP_TIMEOUT_MS) {
                var match: PeerHandle? = null
                for ((handle, info) in events.discovered) {
                    if (parse(info)?.id == device.id) {
                        match = handle
                        break
                    }
                }
                match
            } ?: throw IOException("The other device is not reachable over Wi-Fi Aware")

            // Ask for a data path; the receiver answers with the passphrase that secures it.
            val passphrase = withTimeoutOrNull(REPLY_TIMEOUT_MS) {
                var reply: String? = null
                var attempt = 0
                while (reply == null) {
                    subscription.sendMessage(peer, attempt++, CONNECT_MESSAGE)
                    reply = withTimeoutOrNull(MESSAGE_RETRY_MS) {
                        var key: String? = null
                        for ((from, bytes) in events.messages) {
                            val text = bytes.decodeToString()
                            if (from == peer && text.startsWith(KEY_PREFIX)) {
                                key = text.removePrefix(KEY_PREFIX)
                                break
                            }
                        }
                        key
                    }
                }
                reply
            }?.takeIf { it.length in 8..63 } ?: throw IOException("The other device did not answer over Wi-Fi Aware")

            val specifier = WifiAwareNetworkSpecifier.Builder(subscription, peer).setPskPassphrase(passphrase).build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
                .setNetworkSpecifier(specifier)
                .build()
            val path = CompletableDeferred<Pair<Network, WifiAwareNetworkInfo>>()
            val networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    val info = capabilities.transportInfo as? WifiAwareNetworkInfo ?: return
                    if (info.peerIpv6Addr != null && info.port > 0) path.complete(network to info)
                }

                override fun onUnavailable() {
                    path.completeExceptionally(IOException("Could not set up a Wi-Fi Aware link"))
                }
            }
            callback = networkCallback
            connectivity.requestNetwork(request, networkCallback, DATA_PATH_TIMEOUT_MS)
            val (network, info) = withTimeoutOrNull(DATA_PATH_TIMEOUT_MS.toLong() + 1_000) { path.await() }
                ?: throw IOException("Could not set up a Wi-Fi Aware link")

            // The link-local address may need a moment before it accepts connections.
            var last: IOException? = null
            repeat(SOCKET_ATTEMPTS) { attempt ->
                try {
                    val link = tls.connect(InetSocketAddress(info.peerIpv6Addr, info.port), network.socketFactory)
                    val release = callback
                    return@withContext ReleasingLink(link) {
                        release?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
                        subscription.close()
                        session.close()
                    }
                } catch (e: IOException) {
                    last = e
                    delay(500L * (attempt + 1))
                }
            }
            throw last ?: IOException("Wi-Fi Aware connection failed")
        } catch (e: Throwable) {
            callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
            events.session?.close()
            session.close()
            throw e
        }
    }

    /** Closing the session's link also tears down the data path and the Aware session. */
    private class ReleasingLink(private val link: FdtpLink, private val release: () -> Unit) : FdtpLink by link {
        override fun close() {
            link.close()
            Handler(Looper.getMainLooper()).post { runCatching(release) }
        }
    }

    // ---- server --------------------------------------------------------------------------

    override fun listen(advertisement: Advertisement): Flow<ListenEvent> = callbackFlow {
        if (!waitForTurn()) {
            awaitClose {}
            return@callbackFlow
        }
        val session = try {
            attach()
        } catch (e: IOException) {
            Log.i(TAG, "Wi-Fi Aware receive unavailable: ${e.message}")
            close()
            awaitClose {}
            return@callbackFlow
        }
        val server = tls.openServer()
        val port = server.localPort
        ownIds.add(advertisement.ephemeralId)
        val events = SessionEvents<PublishDiscoverySession>()
        // One data path per sender; only the most recent few are kept.
        val paths = ArrayDeque<ConnectivityManager.NetworkCallback>()

        val info = encode(advertisement)
        session.publish(PublishConfig.Builder().setServiceName(SERVICE_NAME).setServiceSpecificInfo(info).build(), events, handler)
        launch {
            val publication = withTimeoutOrNull(START_TIMEOUT_MS) { events.started.await() }
            if (publication == null) {
                Log.w(TAG, "Could not publish over Wi-Fi Aware")
                return@launch
            }
            trySend(ListenEvent.Started(TransportType.WIFI_AWARE, emptyList(), port))
            var messageId = 0
            val answered = HashMap<PeerHandle, String>()
            for ((peer, bytes) in events.messages) {
                if (!bytes.contentEquals(CONNECT_MESSAGE)) continue
                // A sender retries its request until it hears back: answer each one, but set up
                // the data path only once per sender.
                val passphrase = answered.getOrPut(peer) {
                    val key = randomText(PASSPHRASE_LENGTH)
                    val specifier = WifiAwareNetworkSpecifier.Builder(publication, peer)
                        .setPskPassphrase(key)
                        .setPort(port)
                        .setTransportProtocol(OsConstants.IPPROTO_TCP)
                        .build()
                    val request = NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
                        .setNetworkSpecifier(specifier)
                        .build()
                    val callback = object : ConnectivityManager.NetworkCallback() {}
                    connectivity.requestNetwork(request, callback)
                    paths.addLast(callback)
                    while (paths.size > MAX_DATA_PATHS) runCatching { connectivity.unregisterNetworkCallback(paths.removeFirst()) }
                    key
                }
                publication.sendMessage(peer, messageId++, (KEY_PREFIX + passphrase).toByteArray())
            }
        }
        launch(Dispatchers.IO) {
            tls.acceptLoop(server) { link -> trySend(ListenEvent.Incoming(TransportType.WIFI_AWARE, link)).isSuccess }
        }

        awaitClose {
            ownIds.remove(advertisement.ephemeralId)
            for (callback in paths) runCatching { connectivity.unregisterNetworkCallback(callback) }
            events.session?.close()
            session.close()
            try {
                server.close()
            } catch (_: IOException) {
            }
        }
    }.flowOn(Dispatchers.Main)

    // ---- helpers -------------------------------------------------------------------------

    /**
     * Many phones (the Pixel 8a among them) cannot run Wi-Fi Aware and a Wi-Fi Direct group at
     * the same time, and Wi-Fi Direct is the proven fast path. So Aware starts a little after the
     * other transports and only if the radio is still free; where both can run, both are used.
     */
    private suspend fun waitForTurn(): Boolean {
        delay(START_DELAY_MS)
        val free = manager?.isAvailable == true
        if (!free) Log.i(TAG, "Wi-Fi Aware not used: the radio is busy with another Wi-Fi mode")
        return free
    }

    private suspend fun attach(): WifiAwareSession {
        val manager = manager ?: throw IOException("Wi-Fi Aware is not supported on this phone")
        return withContext(Dispatchers.Main) {
            withTimeoutOrNull(START_TIMEOUT_MS) {
                suspendCancellableCoroutine<WifiAwareSession?> { cont ->
                    manager.attach(object : AttachCallback() {
                        override fun onAttached(session: WifiAwareSession) {
                            if (cont.isActive) cont.resume(session) else session.close()
                        }

                        override fun onAttachFailed() {
                            if (cont.isActive) cont.resume(null)
                        }
                    }, handler)
                }
            } ?: throw IOException("Wi-Fi Aware is not available right now")
        }
    }

    /** Session callbacks as channels, so the flows above can read them in order. */
    private class SessionEvents<S : DiscoverySession> : DiscoverySessionCallback() {
        val started = CompletableDeferred<S>()
        val discovered = Channel<Pair<PeerHandle, ByteArray>>(Channel.UNLIMITED)
        val messages = Channel<Pair<PeerHandle, ByteArray>>(Channel.UNLIMITED)
        @Volatile
        var session: DiscoverySession? = null

        @Suppress("UNCHECKED_CAST")
        override fun onPublishStarted(session: PublishDiscoverySession) {
            this.session = session
            started.complete(session as S)
        }

        @Suppress("UNCHECKED_CAST")
        override fun onSubscribeStarted(session: SubscribeDiscoverySession) {
            this.session = session
            started.complete(session as S)
        }

        override fun onSessionConfigFailed() {
            started.completeExceptionally(IOException("Wi-Fi Aware could not start"))
        }

        override fun onSessionTerminated() {
            discovered.close()
            messages.close()
        }

        override fun onServiceDiscovered(peerHandle: PeerHandle, serviceSpecificInfo: ByteArray?, matchFilter: MutableList<ByteArray>?) {
            discovered.trySend(peerHandle to (serviceSpecificInfo ?: ByteArray(0)))
        }

        override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray) {
            messages.trySend(peerHandle to message)
        }
    }

    /** Same non-identifying fields as LAN discovery: protocol version, ephemeral id, display name. */
    private fun encode(advertisement: Advertisement): ByteArray {
        val text = listOf(INFO_TAG, PROTOCOL_MAJOR.toString(), advertisement.ephemeralId.take(64), advertisement.displayName.take(40))
            .joinToString(SEPARATOR)
        // Service info is limited to 255 bytes on most chips.
        val bytes = text.toByteArray()
        return if (bytes.size <= MAX_INFO_BYTES) bytes else bytes.copyOf(MAX_INFO_BYTES)
    }

    private fun parse(info: ByteArray): RemoteDevice? {
        val parts = info.decodeToString().split(SEPARATOR, limit = 4)
        if (parts.size < 3 || parts[0] != INFO_TAG) return null
        val major = parts[1].toIntOrNull() ?: return null
        val id = parts[2].takeIf { it.isNotEmpty() }?.take(64) ?: return null
        // Unauthenticated, display-only name; identity is established by pairing.
        val name = parts.getOrNull(3)?.take(64)?.ifBlank { null } ?: "FlashDrop device"
        return RemoteDevice(id, name, TransportType.WIFI_AWARE, host = AWARE_HOST, port = 0, protocolMajor = major)
    }

    private fun randomText(length: Int): String {
        val random = SecureRandom()
        return String(CharArray(length) { ALPHANUMERIC[random.nextInt(ALPHANUMERIC.length)] })
    }

    private companion object {
        const val TAG = "WifiAwareTransport"
        const val SERVICE_NAME = "flashdrop"
        const val INFO_TAG = "FD"
        const val SEPARATOR = "\n"
        const val PROTOCOL_MAJOR = 1
        const val MAX_INFO_BYTES = 255
        const val AWARE_HOST = "wifi-aware"
        const val KEY_PREFIX = "k:"
        val CONNECT_MESSAGE = "connect".toByteArray()
        const val PASSPHRASE_LENGTH = 24
        const val ALPHANUMERIC = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        const val MAX_DATA_PATHS = 3
        const val START_DELAY_MS = 8_000L
        const val START_TIMEOUT_MS = 5_000L
        const val LOOKUP_TIMEOUT_MS = 10_000L
        const val REPLY_TIMEOUT_MS = 8_000L
        const val MESSAGE_RETRY_MS = 1_500L
        const val DATA_PATH_TIMEOUT_MS = 15_000
        const val SOCKET_ATTEMPTS = 4
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class WifiAwareModule {
    @Binds
    @IntoSet
    abstract fun bindWifiAwareTransport(transport: WifiAwareTransport): TransferTransport
}
