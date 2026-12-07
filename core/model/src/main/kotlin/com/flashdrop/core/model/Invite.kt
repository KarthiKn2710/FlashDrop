package com.flashdrop.core.model

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What a receiver's QR code carries: where to connect, which key the receiver must present, and
 * a one-time token the sender hands back. Scanning the code therefore authenticates both sides,
 * and no pairing code has to be compared.
 */
data class Invite(
    val hosts: List<String>,
    val port: Int,
    /** SHA-256 fingerprint of the receiver's certificate, lowercase hex. */
    val fingerprint: String,
    /** Random per receive session, lowercase hex. */
    val token: String,
    val name: String,
) {
    fun encode(): String =
        "$PREFIX?h=${hosts.joinToString(",") { enc(it) }}&p=$port&k=$fingerprint&t=$token&n=${enc(name)}"

    /** A device to send to; [RemoteDevice.hosts] lists every address to try. */
    fun toDevice(): RemoteDevice = RemoteDevice(
        id = "qr-${fingerprint.take(16)}",
        displayName = name.ifBlank { "Device from QR code" },
        transport = TransportType.LAN,
        host = hosts.first(),
        port = port,
        fingerprint = fingerprint,
        pairingToken = token,
        hosts = hosts,
    )

    companion object {
        const val PREFIX = "flashdrop://connect"

        private val HEX_KEY = Regex("[0-9a-f]{64}")
        private val HEX_TOKEN = Regex("[0-9a-f]{32}")
        private val HOST = Regex("[0-9A-Za-z.:%_-]{1,64}")

        /** Parses a scanned or pasted invite; null when it is not a valid FlashDrop code. */
        fun parse(text: String): Invite? {
            val trimmed = text.trim()
            if (!trimmed.startsWith("$PREFIX?")) return null
            val params = trimmed.substringAfter('?').split('&').mapNotNull { pair ->
                val key = pair.substringBefore('=', "")
                if (key.isEmpty()) null else key to pair.substringAfter('=')
            }.toMap()
            val hosts = params["h"]?.split(',')?.map { dec(it) }?.filter { HOST.matches(it) }?.take(8).orEmpty()
            val port = params["p"]?.toIntOrNull() ?: return null
            val key = params["k"]?.lowercase() ?: return null
            val token = params["t"]?.lowercase() ?: return null
            if (hosts.isEmpty() || port !in 1..65535 || !HEX_KEY.matches(key) || !HEX_TOKEN.matches(token)) return null
            return Invite(hosts, port, key, token, dec(params["n"].orEmpty()).take(64))
        }

        private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
        private fun dec(value: String) = try {
            URLDecoder.decode(value, "UTF-8")
        } catch (e: IllegalArgumentException) {
            ""
        }
    }
}
