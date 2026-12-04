package dev.williamcherry.lifetimeincome.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

internal class AndroidFile(val resolver: ContentResolver, val uri: Uri)

internal fun planFileRef(context: Context, uri: Uri): PlanFileRef {
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "Plan"
    return PlanFileRef(name, AndroidFile(context.contentResolver, uri))
}

actual fun readPlanFile(ref: PlanFileRef): ByteArray {
    val f = ref.handle as AndroidFile
    return f.resolver.openInputStream(f.uri)?.use { it.readBytes() } ?: error("Couldn't open ${ref.displayName}.")
}

actual fun writePlanFile(ref: PlanFileRef, bytes: ByteArray) {
    val f = ref.handle as AndroidFile
    // "rwt" truncates, so a shorter plan doesn't leave the old file's tail behind.
    val stream = runCatching { f.resolver.openOutputStream(f.uri, "rwt") }.getOrNull()
        ?: f.resolver.openOutputStream(f.uri, "w")
        ?: error("Couldn't write ${ref.displayName}.")
    stream.use { it.write(bytes) }
}

@Composable
actual fun rememberPlanFilePickers(
    onOpened: (PlanFileRef) -> Unit,
    onCreated: (PlanFileRef) -> Unit,
    onError: (String) -> Unit,
): PlanFilePickers {
    val context = LocalContext.current
    val opened = rememberUpdatedState(onOpened)
    val created = rememberUpdatedState(onCreated)
    val error = rememberUpdatedState(onError)
    val pending = remember { arrayOfNulls<ByteArray>(1) }

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // Keep access across launches where the provider allows it.
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        opened.value(planFileRef(context, uri))
    }
    val createLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val bytes = pending[0]
        pending[0] = null
        if (uri == null || bytes == null) return@rememberLauncherForActivityResult
        val ref = planFileRef(context, uri)
        runCatching { writePlanFile(ref, bytes) }
            .onSuccess { created.value(ref) }
            .onFailure { error.value(it.message ?: "Couldn't save the plan.") }
    }
    return remember {
        object : PlanFilePickers {
            override fun open() = openLauncher.launch(arrayOf("*/*"))
            override fun create(suggestedName: String, bytes: ByteArray) {
                pending[0] = bytes
                createLauncher.launch(suggestedName)
            }
        }
    }
}

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) = BackHandler(enabled, onBack)
