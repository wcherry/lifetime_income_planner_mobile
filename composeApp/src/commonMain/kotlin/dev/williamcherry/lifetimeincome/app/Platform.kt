package dev.williamcherry.lifetimeincome.app

import androidx.compose.runtime.Composable

/**
 * A plan file the user picked through the system's document picker: a content URI on Android, a
 * security-scoped URL on iOS. Files in Dropbox, Google Drive, iCloud Drive and other providers all come
 * through the same picker.
 */
class PlanFileRef(val displayName: String, internal val handle: Any)

/** Reads the whole file. Blocking: call off the main thread. */
expect fun readPlanFile(ref: PlanFileRef): ByteArray

/** Replaces the file's contents. Blocking: call off the main thread. */
expect fun writePlanFile(ref: PlanFileRef, bytes: ByteArray)

/** The system's document pickers, for opening a plan and for saving a new one. */
interface PlanFilePickers {
    /** Pick an existing plan; [onOpened] gets it. */
    fun open()

    /** Choose where to save a new plan named [suggestedName] holding [bytes]; [onCreated] gets the file. */
    fun create(suggestedName: String, bytes: ByteArray)
}

@Composable
expect fun rememberPlanFilePickers(
    onOpened: (PlanFileRef) -> Unit,
    onCreated: (PlanFileRef) -> Unit,
    onError: (String) -> Unit,
): PlanFilePickers

/** System back (Android); nothing on iOS, where screens have their own back buttons. */
@Composable
expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)
