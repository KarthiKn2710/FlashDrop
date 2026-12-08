package com.flashdrop.core.model

enum class TransferDirection { SEND, RECEIVE }

enum class TransportType { LAN, WIFI_DIRECT, WIFI_AWARE, NEARBY }

/** FDTP session state machine (blueprint section 5.8). */
enum class TransferStatus {
    Idle, Discovering, Connecting, Authenticating, Negotiating, AwaitingApproval,
    Transferring, Verifying, Completed,
    Rejected, Paused, Interrupted, Reconnecting, Failed, Retrying, Cancelled;

    val isTerminal: Boolean
        get() = this == Completed || this == Rejected || this == Failed || this == Cancelled

    val isActive: Boolean get() = !isTerminal && this != Idle
}

enum class FileStatus { Pending, Transferring, Verifying, Completed, Failed }

/** A peer found by discovery. [id] is ephemeral and unauthenticated; never treat it as identity. */
data class RemoteDevice(
    val id: String,
    val displayName: String,
    val transport: TransportType,
    val host: String,
    val port: Int,
    val protocolMajor: Int = 1,
    /** From a scanned QR code: the key the device must present (hex), else empty. */
    val fingerprint: String = "",
    /** From a scanned QR code: the receiver's one-time token (hex), else empty. */
    val pairingToken: String = "",
    /** Every address to try, in order; empty means [host] only. */
    val hosts: List<String> = emptyList(),
    /**
     * Wi-Fi Direct only: the receiver's group name and passphrase. With them the sender joins
     * like any Wi-Fi network, and the receiving phone shows no system "connect" dialog.
     */
    val groupName: String = "",
    val groupPassphrase: String = "",
    /** Wi-Fi Direct device address of the receiver, also on entries reached over Wi-Fi. */
    val directHost: String = "",
    /**
     * The same receiver as found by other transports, in order of preference: tried when this
     * one cannot connect (for example Nearby when Wi-Fi Direct fails).
     */
    val alternatives: List<RemoteDevice> = emptyList(),
) {
    /** The receiver can be joined over Wi-Fi Direct without a prompt on its side. */
    val canJoinDirectly: Boolean get() = groupName.isNotEmpty() && groupPassphrase.isNotEmpty() && directHost.isNotEmpty()
}

/** One item picked for sending. [relativePath] includes the file name and uses '/' separators. */
data class SelectedItem(
    val uri: String,
    val name: String,
    val relativePath: String,
    val size: Long,
    val mimeType: String,
    val isDirectory: Boolean = false,
)

data class FileTransferState(
    val fileId: String,
    val name: String,
    val relativePath: String,
    val size: Long,
    val completedBytes: Long,
    val status: FileStatus,
    val isDirectory: Boolean = false,
    /** Where the file can be opened: the saved copy when received, the original when sent. */
    val uri: String? = null,
    val mimeType: String = "",
)

/** Shown on both devices; the users compare [code] before confirming. */
data class PairingPrompt(
    val peerName: String,
    val code: String,
    val fingerprint: String,
)

data class IncomingRequest(
    val peerName: String,
    val trusted: Boolean,
    val fileCount: Int,
    val folderCount: Int,
    val totalBytes: Long,
    val previewNames: List<String>,
    val destinationLabel: String,
)

/** Throttled, immutable view of the active session for the UI. */
data class TransferSnapshot(
    val sessionId: String,
    val direction: TransferDirection,
    val peerName: String,
    val transport: TransportType,
    val status: TransferStatus,
    val totalBytes: Long,
    val transferredBytes: Long,
    val speedBytesPerSecond: Long,
    val remainingSeconds: Long?,
    val files: List<FileTransferState>,
    val currentFile: String?,
    val pairing: PairingPrompt?,
    val incoming: IncomingRequest?,
    val message: String?,
    val failedFiles: Int,
    val averageSpeed: Long,
    val elapsedMillis: Long,
    val destinationLabel: String?,
    val destinationUri: String?,
    val canRetry: Boolean,
    /** False when the transfer is paused only because the other device paused it. */
    val pausedLocally: Boolean = false,
) {
    val canPause: Boolean get() = status == TransferStatus.Transferring
    val canResume: Boolean get() = status == TransferStatus.Paused && pausedLocally
    val canCancel: Boolean get() = !status.isTerminal
    val progress: Float
        get() = if (totalBytes <= 0L) 0f else (transferredBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
}

data class ReceiveState(
    val visible: Boolean = false,
    val deviceName: String = "",
    val addresses: List<String> = emptyList(),
    val port: Int = 0,
    val error: String? = null,
    /** Text of the QR code a sender can scan to connect, when reachable over a network. */
    val invite: String? = null,
)

data class TransferRecord(
    val sessionId: String,
    val peerName: String,
    val direction: TransferDirection,
    val transport: TransportType,
    val status: TransferStatus,
    val totalBytes: Long,
    val transferredBytes: Long,
    val totalFiles: Int,
    val averageSpeed: Long,
    val message: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

data class TransferRecordDetail(
    val record: TransferRecord,
    val files: List<FileTransferState>,
)

data class TrustedDeviceInfo(
    val deviceId: String,
    val displayName: String,
    val fingerprint: String,
    val trustedAt: Long,
    val lastSeenAt: Long,
)

data class AppSettings(
    val deviceName: String = "",
    val stayVisible: Boolean = false,
    val saveTreeUri: String? = null,
    val saveLabel: String = DEFAULT_SAVE_LABEL,
    val notificationsEnabled: Boolean = true,
    val autoAcceptTrusted: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val soundsEnabled: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.System,
    val connectionMode: ConnectionMode = ConnectionMode.Automatic,
) {
    companion object {
        const val DEFAULT_SAVE_LABEL = "Download/FlashDrop"
    }
}

/**
 * How a send reaches a receiver that is on the same Wi-Fi. A receiver that is only reachable
 * over Wi-Fi Direct (no shared network) always uses Wi-Fi Direct.
 */
enum class ConnectionMode(val label: String, val description: String) {
    Automatic("Automatic", "Wi-Fi Direct for 100 MB or more, Wi-Fi for smaller sends"),
    WifiDirect("Wi-Fi Direct", "Always connect phone to phone. Fastest, takes a few seconds to set up"),
    Wifi("Wi-Fi", "Always go through your router when both phones are on it"),
}

/** Light or dark colours; [System] follows the phone's dark theme setting. */
enum class ThemeMode(val label: String) { System("Same as phone"), Dark("Dark"), Light("Light") }

data class Diagnostics(
    val protocolVersion: String,
    val deviceFingerprint: String,
    val transports: List<TransportDiagnostic>,
)

data class TransportDiagnostic(val type: TransportType, val implemented: Boolean, val available: Boolean)
