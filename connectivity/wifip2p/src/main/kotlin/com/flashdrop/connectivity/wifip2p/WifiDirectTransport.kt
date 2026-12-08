package com.flashdrop.connectivity.wifip2p

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.flashdrop.connectivity.api.Advertisement
import com.flashdrop.connectivity.api.ListenEvent
import com.flashdrop.connectivity.api.TransferTransport
import com.flashdrop.connectivity.api.TransportCapabilities
import com.flashdrop.connectivity.tls.LocalNetwork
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Wi-Fi Direct transport: the no-router path.
 *
 * The receiver forms a Wi-Fi Direct group as its owner and advertises a DNS-SD local service
 * carrying the same non-identifying fields as LAN discovery plus its TLS port. The sender finds
 * the service, joins the group and opens the usual mutually authenticated TLS 1.3 socket to the
 * group owner. From there on the FDTP session is identical to the LAN case.
 */
@Singleton
@SuppressLint("MissingPermission") // every entry point is gated by isAvailable()
class WifiDirectTransport @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tls: TlsEndpoint,
) : TransferTransport {

    override val type = TransportType.WIFI_DIRECT

    private val manager: WifiP2pManager? by lazy { context.getSystemService(WifiP2pManager::class.java) }
    private val channel: WifiP2pManager.Channel? by lazy { manager?.initialize(context, Looper.getMainLooper(), null) }
    private val ownIds = ConcurrentHashMap.newKeySet<String>()

    override fun capabilities() = TransportCapabilities(priority = 1, needsSharedNetwork = false, supportsManualAddress = false)

    /** Runtime capability detection: hardware, Wi-Fi radio and the nearby-devices permission. */
    override fun isAvailable(): Boolean {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) return false
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return false
        if (!wifi.isWifiEnabled) return false
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED &&
            manager != null && channel != null
    }

    // ---- discovery -----------------------------------------------------------------------

    override fun discover(): Flow<List<RemoteDevice>> = callbackFlow {
        val manager = this@WifiDirectTransport.manager ?: run { close(); awaitClose {}; return@callbackFlow }
        val channel = this@WifiDirectTransport.channel ?: run { close(); awaitClose {}; return@callbackFlow }
        val found = LinkedHashMap<String, RemoteDevice>() // peer MAC -> device

        manager.setDnsSdResponseListeners(
            channel,
            { _, _, _ -> },
            { fullDomainName, txt, source ->
                if (!fullDomainName.contains(SERVICE_TYPE)) return@setDnsSdResponseListeners
                val major = txt[TXT_VERSION]?.toIntOrNull() ?: return@setDnsSdResponseListeners
                val id = txt[TXT_ID]?.take(64) ?: return@setDnsSdResponseListeners
                val port = txt[TXT_PORT]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return@setDnsSdResponseListeners
                if (id in ownIds) return@setDnsSdResponseListeners
                // Unauthenticated, display-only name; identity is established by pairing.
                val name = txt[TXT_NAME]?.take(64)?.ifBlank { null } ?: "FlashDrop device"
                // A receiver on this phone's own Wi-Fi is reached through the router: no group to
                // join, so no prompt, and the radio stays on its network. Its TLS port listens
                // on every interface. Local discovery can miss such a receiver while it runs a
                // group, which is why the address is repeated here.
                // Testing aid: "adb shell setprop log.tag.FdForceWifiDirect DEBUG" ignores the shortcut.
                val forceDirect = Log.isLoggable(FORCE_DIRECT_TAG, Log.DEBUG)
                val lanHost = txt[TXT_ADDRESSES].orEmpty().split(',').map { it.trim() }.take(MAX_ADDRESSES)
                    .firstOrNull { !forceDirect && it.isNotEmpty() && LocalNetwork.isOnLocalSubnet(context, it) }
                val group = txt[TXT_GROUP]?.takeIf { it.startsWith("DIRECT-") && it.length <= 32 }.orEmpty()
                val key = txt[TXT_KEY]?.takeIf { it.length in 8..63 }.orEmpty()
                val credentials = group.isNotEmpty() && key.isNotEmpty()
                // Either way the group details are kept, so a large send can still switch to
                // Wi-Fi Direct, which is several times faster than going through the router.
                val device = RemoteDevice(
                    id, name,
                    if (lanHost != null) TransportType.LAN else TransportType.WIFI_DIRECT,
                    lanHost ?: source.deviceAddress, port, major,
                    groupName = if (credentials) group else "",
                    groupPassphrase = if (credentials) key else "",
                    directHost = source.deviceAddress,
                )
                synchronized(found) {
                    found[source.deviceAddress] = device
                    trySend(found.values.toList())
                }
            },
        )
        val request = WifiP2pDnsSdServiceRequest.newInstance()
        trySend(emptyList())
        launch {
            removeStaleGroup(manager, channel)
            await { manager.addServiceRequest(channel, request, it) }
            // A service search only runs for a limited time, so it is restarted periodically.
            while (isActive) {
                await { manager.discoverServices(channel, it) }
                delay(DISCOVERY_REFRESH_MS)
            }
        }
        awaitClose {
            manager.removeServiceRequest(channel, request, null)
            manager.stopPeerDiscovery(channel, null)
        }
    }.flowOn(Dispatchers.Main)

    // ---- client --------------------------------------------------------------------------

    override suspend fun connect(device: RemoteDevice): FdtpLink {
        val manager = manager ?: throw IOException("Wi-Fi Direct is not available")
        val channel = channel ?: throw IOException("Wi-Fi Direct is not available")

        // Leave any previous group first (e.g. when reconnecting to resume).
        if (connectionInfo(manager, channel)?.groupFormed == true) {
            await { manager.removeGroup(channel, it) }
            delay(500)
        }

        // With the group's name and passphrase the phone joins like any Wi-Fi network and the
        // receiver is not asked anything. Without them (an older FlashDrop) the receiver's system
        // shows a "connect" prompt that someone has to accept there.
        val credentialed = credentialConfig(device)
        val config = credentialed ?: WifiP2pConfig().apply {
            deviceAddress = device.host
            wps.setup = WpsInfo.PBC
            groupOwnerIntent = 0 // the receiver owns the group, so its address is always known
        }
        val info = try {
            withTimeoutOrNull(if (credentialed != null) CREDENTIAL_JOIN_TIMEOUT_MS else JOIN_TIMEOUT_MS) {
                groupUpdates(manager, channel) {
                    val failure = await { manager.connect(channel, config, it) }
                    if (failure != null) throw IOException("Wi-Fi Direct connection failed (${reason(failure)})")
                }.first { it.groupFormed }
            }
        } catch (e: CancellationException) {
            // The caller gave up (e.g. to fall back to Wi-Fi): do not leave a join pending.
            manager.cancelConnect(channel, null)
            manager.removeGroup(channel, null)
            throw e
        } ?: run {
            manager.cancelConnect(channel, null)
            throw IOException(
                if (credentialed != null) "Could not join the other device's Wi-Fi Direct group"
                else "The other device did not accept the Wi-Fi Direct connection",
            )
        }

        val owner = info.groupOwnerAddress?.hostAddress
        if (info.isGroupOwner || owner == null) {
            await { manager.removeGroup(channel, it) }
            throw IOException("Could not join the other device's Wi-Fi Direct group")
        }

        // The group interface needs a moment to get its address after the group forms.
        var last: IOException? = null
        repeat(SOCKET_ATTEMPTS) { attempt ->
            try {
                val link = tls.connect(owner, device.port)
                return GroupLink(link) { manager.removeGroup(channel, null) }
            } catch (e: IOException) {
                last = e
                delay(700L * (attempt + 1))
            }
        }
        await { manager.removeGroup(channel, it) }
        throw last ?: IOException("Wi-Fi Direct connection failed")
    }

    private fun credentialConfig(device: RemoteDevice): WifiP2pConfig? {
        if (device.groupName.isEmpty() || device.groupPassphrase.isEmpty()) return null
        return try {
            WifiP2pConfig.Builder()
                .setNetworkName(device.groupName)
                .setPassphrase(device.groupPassphrase)
                // No device address: some supplicants treat it as the group's BSSID, which differs
                // from the owner's device address, and then never find the network.
                .build()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unusable Wi-Fi Direct credentials: ${e.message}")
            null
        }
    }

    /** Closing the session's link also leaves the Wi-Fi Direct group. */
    private class GroupLink(private val link: FdtpLink, private val leave: () -> Unit) : FdtpLink by link {
        override fun close() {
            link.close()
            try {
                leave()
            } catch (_: Exception) {
            }
        }
    }

    // ---- server --------------------------------------------------------------------------

    override fun listen(advertisement: Advertisement): Flow<ListenEvent> = callbackFlow {
        val manager = this@WifiDirectTransport.manager ?: run { close(); awaitClose {}; return@callbackFlow }
        val channel = this@WifiDirectTransport.channel ?: run { close(); awaitClose {}; return@callbackFlow }
        val server = tls.openServer()
        val port = server.localPort

        ownIds.add(advertisement.ephemeralId)
        listening.incrementAndGet()
        var service: WifiP2pDnsSdServiceInfo? = null

        launch {
            // Let the local-network announcements go out first: creating a group can briefly
            // move the Wi-Fi radio, and a lost announcement delays senders on that network.
            delay(GROUP_START_DELAY_MS)
            // Own the group up front: senders can then join without role negotiation.
            val group = startGroup(manager, channel)

            // Advertised after the group exists, since the record carries its name and passphrase
            // (a random one per Receive screen). Anyone nearby could read them, which gives no
            // more than being on the same Wi-Fi: every connection still needs the pairing code.
            val txt = linkedMapOf(
                TXT_VERSION to PROTOCOL_MAJOR.toString(),
                TXT_ID to advertisement.ephemeralId,
                TXT_NAME to advertisement.displayName.take(40),
                TXT_PORT to port.toString(),
            )
            LocalNetwork.addresses(context).take(MAX_ADDRESSES).takeIf { it.isNotEmpty() }
                ?.let { txt[TXT_ADDRESSES] = it.joinToString(",") }
            if (group != null && group.name.isNotEmpty() && group.passphrase.isNotEmpty()) {
                txt[TXT_GROUP] = group.name
                txt[TXT_KEY] = group.passphrase
            }
            val info = WifiP2pDnsSdServiceInfo.newInstance("FlashDrop-${advertisement.ephemeralId}", SERVICE_TYPE, txt)
            service = info
            await { manager.clearLocalServices(channel, it) }
            val serviceFailure = await { manager.addLocalService(channel, info, it) }
            if (serviceFailure != null) Log.w(TAG, "Could not advertise over Wi-Fi Direct: ${reason(serviceFailure)}")
            trySend(ListenEvent.Started(TransportType.WIFI_DIRECT, emptyList(), port))

            // Without a group the device only answers service searches while it is itself scanning.
            while (isActive && group == null) {
                await { manager.discoverPeers(channel, it) }
                delay(LISTEN_REFRESH_MS)
            }
        }
        launch(Dispatchers.IO) {
            tls.acceptLoop(server) { link -> trySend(ListenEvent.Incoming(TransportType.WIFI_DIRECT, link)).isSuccess }
        }

        awaitClose {
            ownIds.remove(advertisement.ephemeralId)
            listening.decrementAndGet()
            service?.let { manager.removeLocalService(channel, it, null) }
            manager.stopPeerDiscovery(channel, null)
            manager.removeGroup(channel, null)
            try {
                server.close()
            } catch (_: IOException) {
            }
        }
    }.flowOn(Dispatchers.Main)

    private class Group(val name: String, val passphrase: String)

    /** Receive screens open in this process; their group must not be removed. */
    private val listening = java.util.concurrent.atomic.AtomicInteger()

    /**
     * A FlashDrop group that outlived its Receive screen (the app was killed while receiving)
     * keeps this phone's radio busy as a group owner, and service searches then find nothing.
     */
    private suspend fun removeStaleGroup(manager: WifiP2pManager, channel: WifiP2pManager.Channel) {
        if (listening.get() > 0) return
        val group = currentGroup(manager, channel) ?: return
        if (group.isGroupOwner && group.networkName.orEmpty().endsWith(GROUP_SUFFIX)) {
            Log.i(TAG, "Removing a leftover Wi-Fi Direct group")
            await { manager.removeGroup(channel, it) }
        }
    }

    /**
     * Creates the group this device owns. Preferred: a known name and passphrase, so senders can
     * join without a prompt, on the Wi-Fi channel already in use so the radio does not have to
     * switch between two channels. Each step falls back to a less specific one. Returns null when
     * no group could be created.
     */
    private suspend fun startGroup(manager: WifiP2pManager, channel: WifiP2pManager.Channel): Group? {
        val name = "DIRECT-" + randomText(2, ALPHANUMERIC) + GROUP_SUFFIX
        val passphrase = randomText(16, ALPHANUMERIC)
        val frequency = stationFrequency()
        val attempts = buildList<WifiP2pConfig?> {
            if (frequency > 0) groupConfig(name, passphrase, frequency)?.let(::add)
            groupConfig(name, passphrase, 0)?.let(::add)
            add(null) // the platform picks a name, passphrase and channel
        }
        for (config in attempts) {
            var failure = createGroup(manager, channel, config)
            if (failure == WifiP2pManager.BUSY) {
                await { manager.removeGroup(channel, it) }
                delay(500)
                failure = createGroup(manager, channel, config)
            }
            if (failure == null) {
                val info = groupInfo(manager, channel)
                return Group(info?.networkName.orEmpty(), info?.passphrase.orEmpty())
            }
            Log.w(TAG, "Could not create a Wi-Fi Direct group (${if (config == null) "default" else "configured"}): ${reason(failure)}")
        }
        return null
    }

    private fun groupConfig(name: String, passphrase: String, frequency: Int): WifiP2pConfig? = try {
        WifiP2pConfig.Builder()
            .setNetworkName(name)
            .setPassphrase(passphrase)
            .enablePersistentMode(false)
            .apply { if (frequency > 0) setGroupOperatingFrequency(frequency) }
            .build()
    } catch (e: RuntimeException) {
        null
    }

    private suspend fun createGroup(manager: WifiP2pManager, channel: WifiP2pManager.Channel, config: WifiP2pConfig?): Int? =
        if (config == null) await { manager.createGroup(channel, it) } else await { manager.createGroup(channel, config, it) }

    /** The group as the platform reports it; it can take a moment to appear after creation. */
    private suspend fun groupInfo(manager: WifiP2pManager, channel: WifiP2pManager.Channel): WifiP2pGroup? {
        repeat(10) {
            val group = currentGroup(manager, channel)
            if (group != null && group.isGroupOwner) return group
            delay(300)
        }
        return null
    }

    private suspend fun currentGroup(manager: WifiP2pManager, channel: WifiP2pManager.Channel): WifiP2pGroup? =
        withTimeoutOrNull(2_000) {
            suspendCancellableCoroutine<WifiP2pGroup?> { cont ->
                manager.requestGroupInfo(channel) { g -> if (cont.isActive) cont.resume(g) }
            }
        }

    @Suppress("DEPRECATION") // connectionInfo is still the only way to read the current frequency
    private fun stationFrequency(): Int = try {
        context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.frequency ?: 0
    } catch (e: RuntimeException) {
        0
    }.takeIf { it > 0 } ?: 0

    private fun randomText(length: Int, alphabet: String): String {
        val random = SecureRandom()
        return String(CharArray(length) { alphabet[random.nextInt(alphabet.length)] })
    }

    // ---- helpers -------------------------------------------------------------------------

    /** Runs a WifiP2pManager action; returns null on success or the platform failure code. */
    private suspend fun await(action: (WifiP2pManager.ActionListener) -> Unit): Int? = suspendCancellableCoroutine { cont ->
        action(object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                if (cont.isActive) cont.resume(null)
            }
            override fun onFailure(reason: Int) {
                if (cont.isActive) cont.resume(reason)
            }
        })
    }

    private suspend fun connectionInfo(manager: WifiP2pManager, channel: WifiP2pManager.Channel): WifiP2pInfo? =
        withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine { cont ->
                manager.requestConnectionInfo(channel) { info -> if (cont.isActive) cont.resume(info) }
            }
        }

    /** Emits group state on every connection change; [start] runs once the receiver is registered. */
    private fun groupUpdates(manager: WifiP2pManager, channel: WifiP2pManager.Channel, start: suspend () -> Unit): Flow<WifiP2pInfo> =
        callbackFlow {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    manager.requestConnectionInfo(channel) { info -> if (info != null) trySend(info) }
                }
            }
            ContextCompat.registerReceiver(
                context, receiver, IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            launch {
                try {
                    start()
                } catch (e: IOException) {
                    close(e)
                }
            }
            awaitClose { context.unregisterReceiver(receiver) }
        }

    private fun reason(code: Int): String = when (code) {
        WifiP2pManager.P2P_UNSUPPORTED -> "not supported on this device"
        WifiP2pManager.BUSY -> "Wi-Fi Direct is busy"
        WifiP2pManager.NO_SERVICE_REQUESTS -> "no service requests"
        else -> "error $code"
    }

    private companion object {
        const val TAG = "WifiDirectTransport"
        const val SERVICE_TYPE = "_flashdrop._tcp"
        const val PROTOCOL_MAJOR = 1
        const val TXT_VERSION = "v"
        const val TXT_ID = "id"
        const val TXT_NAME = "n"
        const val TXT_PORT = "p"
        const val GROUP_SUFFIX = "-FlashDrop"
        const val FORCE_DIRECT_TAG = "FdForceWifiDirect"
        const val TXT_ADDRESSES = "a"
        const val TXT_GROUP = "s"
        const val TXT_KEY = "k"
        const val MAX_ADDRESSES = 3
        const val ALPHANUMERIC = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        const val CREDENTIAL_JOIN_TIMEOUT_MS = 30_000L
        const val DISCOVERY_REFRESH_MS = 15_000L
        const val LISTEN_REFRESH_MS = 30_000L
        const val JOIN_TIMEOUT_MS = 60_000L
        const val SOCKET_ATTEMPTS = 4
        const val GROUP_START_DELAY_MS = 3_000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class WifiDirectModule {
    @Binds
    @IntoSet
    abstract fun bindWifiDirectTransport(transport: WifiDirectTransport): TransferTransport
}
