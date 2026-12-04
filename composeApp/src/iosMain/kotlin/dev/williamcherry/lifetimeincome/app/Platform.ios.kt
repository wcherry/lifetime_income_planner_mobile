package dev.williamcherry.lifetimeincome.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileCoordinatorReadingWithoutChanges
import platform.Foundation.NSFileCoordinatorWritingForReplacing
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.writeToURL
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeData
import platform.darwin.NSObject
import platform.posix.memcpy

/** The plan file type the Mac app exports, imported in the iOS app's Info.plist. */
private const val PLAN_TYPE = "com.wcherry.lifetimeincomeplanner.plan"

internal fun planFileRef(url: NSURL): PlanFileRef = PlanFileRef(url.lastPathComponent ?: "Plan", url)

/** Runs [block] with access to a security-scoped URL from the picker. */
private fun <T> scoped(url: NSURL, block: () -> T): T {
    val started = url.startAccessingSecurityScopedResource()
    try {
        return block()
    } finally {
        if (started) url.stopAccessingSecurityScopedResource()
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun readPlanFile(ref: PlanFileRef): ByteArray {
    val url = ref.handle as NSURL
    return scoped(url) {
        var data: NSData? = null
        memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            NSFileCoordinator(filePresenter = null).coordinateReadingItemAtURL(
                url, NSFileCoordinatorReadingWithoutChanges, error.ptr,
            ) { readUrl -> data = readUrl?.let { NSData.dataWithContentsOfURL(it) } }
            error.value?.let { throw IllegalStateException(it.localizedDescription) }
        }
        val d = data ?: error("Couldn't open ${ref.displayName}.")
        ByteArray(d.length.toInt()).also { bytes ->
            if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), d.bytes, d.length) }
        }
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

@OptIn(ExperimentalForeignApi::class)
actual fun writePlanFile(ref: PlanFileRef, bytes: ByteArray) {
    val url = ref.handle as NSURL
    val data = bytes.toNSData()
    scoped(url) {
        var ok = false
        memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            NSFileCoordinator(filePresenter = null).coordinateWritingItemAtURL(
                url, NSFileCoordinatorWritingForReplacing, error.ptr,
            ) { writeUrl -> ok = writeUrl != null && data.writeToURL(writeUrl, atomically = true) }
            error.value?.let { throw IllegalStateException(it.localizedDescription) }
        }
        if (!ok) error("Couldn't save ${ref.displayName}.")
    }
}

private fun topViewController(): UIViewController? {
    var vc = UIApplication.sharedApplication.keyWindow?.rootViewController
    while (vc?.presentedViewController != null) vc = vc.presentedViewController
    return vc
}

/** Receives the picker's result; kept alive by the composable that presents it. */
private class PickerDelegate(private val onPicked: (NSURL?) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        onPicked(didPickDocumentsAtURLs.firstOrNull() as? NSURL)
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = onPicked(null)
}

@Composable
actual fun rememberPlanFilePickers(
    onOpened: (PlanFileRef) -> Unit,
    onCreated: (PlanFileRef) -> Unit,
    onError: (String) -> Unit,
): PlanFilePickers {
    val opened = rememberUpdatedState(onOpened)
    val created = rememberUpdatedState(onCreated)
    val error = rememberUpdatedState(onError)
    return remember {
        object : PlanFilePickers {
            // The picker holds its delegate weakly.
            var delegate: PickerDelegate? = null

            override fun open() {
                val types = listOfNotNull(UTType.typeWithIdentifier(PLAN_TYPE) ?: UTTypeData)
                val picker = UIDocumentPickerViewController(forOpeningContentTypes = types, asCopy = false)
                delegate = PickerDelegate { url -> delegate = null; url?.let { opened.value(planFileRef(it)) } }
                picker.delegate = delegate
                picker.allowsMultipleSelection = false
                topViewController()?.presentViewController(picker, animated = true, completion = null)
            }

            override fun create(suggestedName: String, bytes: ByteArray) {
                // Write to a temporary file, then let the user move it where they like.
                val temp = NSURL.fileURLWithPath(NSTemporaryDirectory() + suggestedName)
                if (!bytes.toNSData().writeToURL(temp, atomically = true)) {
                    error.value("Couldn't prepare the plan for saving.")
                    return
                }
                val picker = UIDocumentPickerViewController(forExportingURLs = listOf(temp), asCopy = false)
                delegate = PickerDelegate { url -> delegate = null; url?.let { created.value(planFileRef(it)) } }
                picker.delegate = delegate
                topViewController()?.presentViewController(picker, animated = true, completion = null)
            }
        }
    }
}

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {}
