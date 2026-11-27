package com.flashdrop.core.designsystem

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.flashdrop.core.model.FileStatus
import com.flashdrop.core.model.FileTransferState

/** Opens or shares a transferred file with whichever app the user picks. */
class FileActions internal constructor(private val context: Context) {

    /** Only finished files with a known location can be opened. */
    fun canOpen(file: FileTransferState): Boolean =
        file.status == FileStatus.Completed && !file.isDirectory && file.uri?.contains('#') == false

    fun open(file: FileTransferState) {
        val uri = Uri.parse(file.uri ?: return)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, typeOf(file, uri))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        launch(Intent.createChooser(intent, null), "No app on this phone can open ${file.name}")
    }

    fun share(file: FileTransferState) {
        val uri = Uri.parse(file.uri ?: return)
        val intent = Intent(Intent.ACTION_SEND).setType(typeOf(file, uri))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // ClipData carries the read grant through the chooser to the app the user picks.
        intent.clipData = ClipData.newRawUri(file.name, uri)
        launch(Intent.createChooser(intent, null), "This file cannot be shared")
    }

    private fun typeOf(file: FileTransferState, uri: Uri): String =
        file.mimeType.ifBlank { null }
            ?: runCatching { context.contentResolver.getType(uri) }.getOrNull()
            ?: "application/octet-stream"

    private fun launch(intent: Intent, failure: String) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, failure, Toast.LENGTH_SHORT).show()
        } catch (e: SecurityException) {
            // A sent file shared in from another app is readable only while FlashDrop has access.
            Toast.makeText(context, "This file is no longer available", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
fun rememberFileActions(): FileActions {
    val context = LocalContext.current
    return remember(context) { FileActions(context) }
}
