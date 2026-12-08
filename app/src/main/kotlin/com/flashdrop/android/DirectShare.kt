package com.flashdrop.android

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.flashdrop.core.model.TransferDirection
import com.flashdrop.core.model.TransferStatus
import com.flashdrop.domain.repository.HistoryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Direct Share: the devices files were most recently sent to appear in the system share sheet.
 * Picking one opens FlashDrop with the shared files and connects to that device when it is found.
 */
@Singleton
class DirectShare @Inject constructor(
    @ApplicationContext private val context: Context,
    private val history: HistoryRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun attach() {
        scope.launch {
            history.records()
                .map { records ->
                    records.asSequence()
                        .filter { it.direction == TransferDirection.SEND && it.status == TransferStatus.Completed }
                        .sortedByDescending { it.createdAt }
                        .map { it.peerName }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .take(MAX_DEVICES)
                        .toList()
                }
                .distinctUntilChanged()
                .collect(::publish)
        }
    }

    private fun publish(names: List<String>) {
        val shortcuts = names.mapIndexed { rank, name ->
            ShortcutInfoCompat.Builder(context, ID_PREFIX + name)
                .setShortLabel(name)
                .setLongLabel("Send to $name")
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_device))
                .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
                .setLongLived(true)
                .setRank(rank)
                .setCategories(setOf(CATEGORY))
                .build()
        }
        try {
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
            // The share sheet ranks direct-share targets by reported use, and a target that was
            // never reported is pushed out by other apps' contacts. Report them oldest first so
            // the device sent to most recently counts as the most recent use.
            shortcuts.asReversed().forEach { ShortcutManagerCompat.reportShortcutUsed(context, it.id) }
        } catch (e: Exception) {
            // Rate limiting or a launcher without shortcut support: nothing to do.
            Log.w("DirectShare", "Could not publish share targets", e)
        }
    }

    companion object {
        private const val ID_PREFIX = "send-to:"
        private const val CATEGORY = "com.flashdrop.android.SEND_TO_DEVICE"
        private const val MAX_DEVICES = 4

        /** The device a share was addressed to, when the user picked one in the share sheet. */
        fun targetOf(intent: Intent): String? =
            intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
                ?.takeIf { it.startsWith(ID_PREFIX) }
                ?.removePrefix(ID_PREFIX)
                ?.takeIf { it.isNotBlank() }
    }
}
