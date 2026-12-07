package dev.williamcherry.lifetimeincome.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.williamcherry.lifetimeincome.engine.CashAnalysis
import dev.williamcherry.lifetimeincome.engine.CalendarDate
import dev.williamcherry.lifetimeincome.engine.MonteCarlo
import dev.williamcherry.lifetimeincome.engine.MonteCarloResult
import dev.williamcherry.lifetimeincome.engine.PlanTask
import dev.williamcherry.lifetimeincome.engine.ProjectionEngine
import dev.williamcherry.lifetimeincome.engine.ProjectionInputs
import dev.williamcherry.lifetimeincome.engine.ProjectionResponse
import dev.williamcherry.lifetimeincome.store.PlanDocument
import dev.williamcherry.lifetimeincome.store.PlanFile
import dev.williamcherry.lifetimeincome.store.PlanFileError
import dev.williamcherry.lifetimeincome.store.PlanKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the projection screens show for the open plan. */
data class Results(
    val inputs: ProjectionInputs,
    val projection: ProjectionResponse,
    val tasks: List<PlanTask>,
    /** The Cash screen's read-out, for the saved cash plan. */
    val cash: CashAnalysis,
)

/** A plan file waiting for its PIN. */
class PendingPin(val file: PlanFileRef, val bytes: ByteArray)

/**
 * The open plan: its document, the file it came from (null until a new plan is first saved), its PIN key,
 * and the results derived from it. All edits go through [edit], which recomputes the projection.
 */
class PlanSession(private val scope: CoroutineScope) {
    var document by mutableStateOf<PlanDocument?>(null)
        private set
    var file by mutableStateOf<PlanFileRef?>(null)
        private set
    var key by mutableStateOf<PlanKey?>(null)
        private set
    var hasUnsavedChanges by mutableStateOf(false)
        private set
    var results by mutableStateOf<Results?>(null)
        private set
    var monteCarlo by mutableStateOf<MonteCarloResult?>(null)
        private set
    var monteCarloRunning by mutableStateOf(false)
        private set
    var pendingPin by mutableStateOf<PendingPin?>(null)
        private set
    /** A slow step (key derivation, reading a file) is under way. */
    var busy by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)

    val today: CalendarDate get() = PlanDocument.today()
    val title: String get() = file?.displayName?.removeSuffix(".${PlanFile.FILE_EXTENSION}") ?: "New plan"

    private var recompute: Job? = null

    // MARK: Opening

    fun open(ref: PlanFileRef) {
        scope.launch {
            busy = "Opening ${ref.displayName}…"
            try {
                val bytes = withContext(Dispatchers.Default) { readPlanFile(ref) }
                if (!PlanFile.isPlanFile(bytes)) throw PlanFileError.NotAPlanFile
                if (PlanFile.needsPin(bytes)) {
                    pendingPin = PendingPin(ref, bytes)
                } else {
                    load(ref, bytes, null)
                }
            } catch (e: Exception) {
                message = e.message ?: "Couldn't open ${ref.displayName}."
            } finally {
                busy = null
            }
        }
    }

    /** Try [pin] on the pending file; returns an error to show, or null once it's open. */
    suspend fun unlock(pin: String): String? {
        val pending = pendingPin ?: return null
        busy = "Unlocking…"
        return try {
            load(pending.file, pending.bytes, pin)
            pendingPin = null
            null
        } catch (e: PlanFileError.WrongPin) {
            e.message
        } catch (e: Exception) {
            pendingPin = null
            message = e.message ?: "Couldn't open the plan."
            null
        } finally {
            busy = null
        }
    }

    fun cancelPin() {
        pendingPin = null
    }

    private suspend fun load(ref: PlanFileRef, bytes: ByteArray, pin: String?) {
        val (doc, key) = withContext(Dispatchers.Default) {
            val (json, key) = PlanFile.decode(bytes, pin)
            PlanDocument.parse(json) to key
        }
        this.file = ref
        this.key = key
        this.hasUnsavedChanges = false
        show(doc)
    }

    fun newPlan() {
        file = null
        key = null
        hasUnsavedChanges = true
        show(PlanDocument.empty())
    }

    fun close() {
        recompute?.cancel()
        document = null
        file = null
        key = null
        results = null
        monteCarlo = null
        hasUnsavedChanges = false
    }

    // MARK: Editing

    fun edit(change: (PlanDocument) -> PlanDocument) {
        val doc = document ?: return
        val updated = try {
            change(doc)
        } catch (e: IllegalArgumentException) {
            message = e.message
            return
        }
        if (updated === doc) return
        hasUnsavedChanges = true
        show(updated)
    }

    private fun show(doc: PlanDocument) {
        document = doc
        monteCarlo = null
        recompute?.cancel()
        recompute = scope.launch {
            val today = today
            results = withContext(Dispatchers.Default) {
                val inputs = doc.projectionInputs(today.year) ?: return@withContext null
                val projection = ProjectionEngine.run(inputs)
                Results(inputs, projection, doc.tasks(today, inputs, projection),
                        CashAnalysis.build(inputs, projection, doc.cashPlan, today))
            }
        }
    }

    fun runMonteCarlo(simulations: Int, volatility: Double) {
        val inputs = results?.inputs ?: return
        scope.launch {
            monteCarloRunning = true
            try {
                monteCarlo = MonteCarlo.run(inputs, simulations, volatility)
            } finally {
                monteCarloRunning = false
            }
        }
    }

    // MARK: Saving

    /** Save back to the file; a new plan needs [saveAs] first. Returns false if it needs a location. */
    fun save(): Boolean {
        val doc = document ?: return true
        val ref = file ?: return false
        scope.launch {
            busy = "Saving…"
            try {
                withContext(Dispatchers.Default) { writePlanFile(ref, PlanFile.encode(doc.encode(), key)) }
                if (document === doc) hasUnsavedChanges = false
                message = "Saved."
            } catch (e: Exception) {
                message = "Couldn't save to ${ref.displayName}: ${e.message ?: "the file can't be written"}. " +
                    "Use Save As to save a copy somewhere else."
            } finally {
                busy = null
            }
        }
        return true
    }

    /** The bytes for a new file, for the save picker. */
    fun encoded(): ByteArray? = document?.let { PlanFile.encode(it.encode(), key) }

    fun savedAs(ref: PlanFileRef) {
        file = ref
        hasUnsavedChanges = false
        message = "Saved to ${ref.displayName}."
    }

    /** Protect the plan with [pin] (or remove protection with null); takes effect at the next save. */
    fun setPin(pin: String?) {
        if (pin == null) {
            key = null
            hasUnsavedChanges = true
            return
        }
        scope.launch {
            busy = "Protecting the plan…"
            try {
                key = withContext(Dispatchers.Default) { PlanFile.newKey(pin) }
                hasUnsavedChanges = true
            } catch (e: PlanFileError) {
                message = e.message
            } finally {
                busy = null
            }
        }
    }
}
