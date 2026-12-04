package dev.williamcherry.lifetimeincome.app

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.window.ComposeUIViewController
import platform.Foundation.NSURL
import platform.UIKit.UIViewController

/** A plan opened from another app ("Open in Income Planner"), set by the iOS app delegate. */
private val incoming = mutableStateOf<PlanFileRef?>(null)

/** Called by the Swift app when the system hands it a plan file. */
fun openIncomingPlan(url: NSURL) {
    incoming.value = planFileRef(url)
}

fun MainViewController(): UIViewController = ComposeUIViewController {
    App(incomingFile = incoming.value, onIncomingHandled = { incoming.value = null })
}
