package dev.williamcherry.lifetimeincome.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.williamcherry.lifetimeincome.store.PlanFile
import kotlinx.coroutines.launch

private val lightColors = lightColorScheme(
    primary = Color(0xFF1F5FA8), onPrimary = Color.White,
    primaryContainer = Color(0xFFD4E3FF), onPrimaryContainer = Color(0xFF001C3A),
    secondary = Color(0xFF3F6B4F), tertiary = Color(0xFF8A5A00),
)
private val darkColors = darkColorScheme(
    primary = Color(0xFFA5C8FF), onPrimary = Color(0xFF00315E),
    primaryContainer = Color(0xFF004786), onPrimaryContainer = Color(0xFFD4E3FF),
    secondary = Color(0xFFA4D2B2), tertiary = Color(0xFFFFB951),
)

enum class Tab(val title: String, val icon: ImageVector) {
    Overview("Overview", Icons.Filled.Home),
    Projection("Projection", Icons.Filled.ShowChart),
    MonteCarlo("Simulate", Icons.Filled.Casino),
    Tasks("Tasks", Icons.Filled.Checklist),
    Plan("Plan", Icons.Filled.Edit),
}

/** A screen pushed over the tabs. */
sealed interface Screen {
    data object Profile : Screen
    data object Assumptions : Screen
    data object Accounts : Screen
    data class AccountEditor(val id: String?) : Screen
    data object Income : Screen
    data class IncomeEditor(val id: String?) : Screen
    data object Spending : Screen
    data class SpendingEditor(val id: String?) : Screen
    data object SpendingStrategy : Screen
    data object LifeEvents : Screen
    data class LifeEventEditor(val id: String?) : Screen
    data object Cash : Screen
    data object CashStatus : Screen
    data class YearDetail(val year: Int) : Screen
}

/** Pushes and pops the screens over the tabs. */
class Navigator {
    var stack by mutableStateOf(listOf<Screen>())
        private set

    fun push(screen: Screen) {
        stack = stack + screen
    }

    fun pop() {
        stack = stack.dropLast(1)
    }

    fun reset() {
        stack = emptyList()
    }
}

@Composable
fun App(incomingFile: PlanFileRef? = null, onIncomingHandled: () -> Unit = {}) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColors else lightColors) {
        Surface(Modifier.fillMaxSize()) {
            val scope = rememberCoroutineScope()
            val session = remember { PlanSession(scope) }
            val nav = remember { Navigator() }
            val snackbar = remember { SnackbarHostState() }
            var confirmClose by remember { mutableStateOf<(() -> Unit)?>(null) }

            val pickers = rememberPlanFilePickers(
                onOpened = { nav.reset(); session.open(it) },
                onCreated = { session.savedAs(it) },
                onError = { session.message = it },
            )

            /** Runs [then] once unsaved changes are saved or discarded. */
            fun guard(then: () -> Unit) {
                if (session.document != null && session.hasUnsavedChanges) confirmClose = then else then()
            }

            fun saveAs() {
                val bytes = session.encoded() ?: return
                pickers.create("${session.title}.${PlanFile.FILE_EXTENSION}", bytes)
            }

            LaunchedEffect(incomingFile) {
                val file = incomingFile ?: return@LaunchedEffect
                onIncomingHandled()
                guard { nav.reset(); session.open(file) }
            }
            LaunchedEffect(session.message) {
                val text = session.message ?: return@LaunchedEffect
                session.message = null
                snackbar.showSnackbar(text)
            }

            Box(Modifier.fillMaxSize()) {
                if (session.document == null) {
                    StartScreen(onOpen = pickers::open, onNew = { nav.reset(); session.newPlan() }, snackbar = snackbar)
                } else {
                    PlanScreen(
                        session, nav, snackbar,
                        onSave = { if (!session.save()) saveAs() },
                        onSaveAs = ::saveAs,
                        onOpen = { guard { pickers.open() } },
                        onClose = { guard { nav.reset(); session.close() } },
                    )
                }
                session.pendingPin?.let { pending -> UnlockDialog(session, pending.file.displayName) }
                session.busy?.let { BusyOverlay(it) }
            }

            confirmClose?.let { then ->
                AlertDialog(
                    onDismissRequest = { confirmClose = null },
                    title = { Text("Save changes to ${session.title}?") },
                    text = { Text("Your changes will be lost if you don't save them.") },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmClose = null
                            if (session.save()) then() else saveAs()
                        }) { Text("Save") }
                    },
                    dismissButton = {
                        Row {
                            TextButton(onClick = { confirmClose = null; then() }) { Text("Don't save") }
                            TextButton(onClick = { confirmClose = null }) { Text("Cancel") }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun StartScreen(onOpen: () -> Unit, onNew: () -> Unit, snackbar: SnackbarHostState) {
    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Lifetime Income Planner", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                "Open a plan saved by the Mac app, from Files, iCloud Drive, Dropbox, Google Drive or any other " +
                    "storage on this device, or start a new one.",
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(max = 420.dp),
            )
            Spacer(Modifier.height(28.dp))
            Button(onClick = onOpen, modifier = Modifier.widthIn(min = 220.dp)) { Text("Open a plan…") }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onNew, modifier = Modifier.widthIn(min = 220.dp)) { Text("New plan") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlanScreen(
    session: PlanSession, nav: Navigator, snackbar: SnackbarHostState,
    onSave: () -> Unit, onSaveAs: () -> Unit, onOpen: () -> Unit, onClose: () -> Unit,
) {
    var tab by remember { mutableStateOf(Tab.Overview) }
    var menu by remember { mutableStateOf(false) }
    var pinDialog by remember { mutableStateOf(false) }
    val top = nav.stack.lastOrNull()
    PlatformBackHandler(enabled = top != null) { nav.pop() }

    if (top != null) {
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
            Box(Modifier.padding(padding)) { ScreenContent(top, session, nav) }
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(session.title + if (session.hasUnsavedChanges) " •" else "", maxLines = 1) },
                actions = {
                    IconButton(onClick = onSave, enabled = session.hasUnsavedChanges) {
                        Icon(Icons.Filled.Save, contentDescription = "Save")
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Save As…") }, onClick = { menu = false; onSaveAs() })
                            DropdownMenuItem(
                                text = { Text(if (session.key == null) "Protect with a PIN…" else "Change PIN…") },
                                onClick = { menu = false; pinDialog = true },
                            )
                            if (session.key != null) {
                                DropdownMenuItem(text = { Text("Remove PIN") }, onClick = { menu = false; session.setPin(null) })
                            }
                            DropdownMenuItem(text = { Text("Open Another Plan…") }, onClick = { menu = false; onOpen() })
                            DropdownMenuItem(text = { Text("Close Plan") }, onClick = { menu = false; onClose() })
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                for (t in Tab.entries) {
                    NavigationBarItem(
                        selected = tab == t, onClick = { tab = t },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.title, maxLines = 1) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                Tab.Overview -> OverviewTab(session, nav, onShowTasks = { tab = Tab.Tasks })
                Tab.Projection -> ProjectionTab(session, nav)
                Tab.MonteCarlo -> MonteCarloTab(session)
                Tab.Tasks -> TasksTab(session)
                Tab.Plan -> PlanTab(session, nav)
            }
        }
    }

    if (pinDialog) SetPinDialog(onDismiss = { pinDialog = false }, onSet = { pinDialog = false; session.setPin(it) })
}

@Composable
private fun ScreenContent(screen: Screen, session: PlanSession, nav: Navigator) {
    when (screen) {
        Screen.Profile -> ProfileEditor(session, nav)
        Screen.Assumptions -> AssumptionsEditor(session, nav)
        Screen.Accounts -> AccountsList(session, nav)
        is Screen.AccountEditor -> AccountEditor(session, nav, screen.id)
        Screen.Income -> IncomeList(session, nav)
        is Screen.IncomeEditor -> IncomeEditor(session, nav, screen.id)
        Screen.Spending -> SpendingList(session, nav)
        is Screen.SpendingEditor -> SpendingEditor(session, nav, screen.id)
        Screen.SpendingStrategy -> SpendingStrategyEditor(session, nav)
        Screen.LifeEvents -> LifeEventsList(session, nav)
        is Screen.LifeEventEditor -> LifeEventEditor(session, nav, screen.id)
        Screen.Cash -> CashEditor(session, nav)
        Screen.CashStatus -> CashStatus(session, nav)
        is Screen.YearDetail -> YearDetail(session, nav, screen.year)
    }
}

/** A pushed screen's frame: a back button, a title, and optional actions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubScreen(
    title: String,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = { actions() },
            )
        },
        content = content,
    )
}

@Composable
private fun UnlockDialog(session: PlanSession, name: String) {
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    fun submit() {
        scope.launch { error = session.unlock(pin) }
    }
    AlertDialog(
        onDismissRequest = { session.cancelPin() },
        title = { Text("Enter the PIN") },
        text = {
            Column {
                Text("$name is protected by a PIN.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = pin, onValueChange = { pin = it; error = null }, label = { Text("PIN") },
                    singleLine = true, isError = error != null, supportingText = error?.let { { Text(it) } },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = pin.isNotEmpty() && session.busy == null) { Text("Open") } },
        dismissButton = { TextButton(onClick = { session.cancelPin() }) { Text("Cancel") } },
    )
}

@Composable
private fun SetPinDialog(onDismiss: () -> Unit, onSet: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val tooShort = pin.length < PlanFile.MINIMUM_PIN_LENGTH
    val mismatch = confirm.isNotEmpty() && confirm != pin
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Protect with a PIN") },
        text = {
            Column {
                Text(
                    "The plan file is encrypted with this PIN. Use at least ${PlanFile.MINIMUM_PIN_LENGTH} characters; " +
                        "longer is stronger. There's no way to recover a forgotten PIN.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = pin, onValueChange = { pin = it }, label = { Text("PIN") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                OutlinedTextField(
                    value = confirm, onValueChange = { confirm = it }, label = { Text("Confirm PIN") }, singleLine = true,
                    isError = mismatch, supportingText = if (mismatch) { { Text("The PINs don't match") } } else null,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSet(pin) }, enabled = !tooShort && confirm == pin) { Text("Set PIN") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun BusyOverlay(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Surface(tonalElevation = 6.dp, shadowElevation = 6.dp, shape = MaterialTheme.shapes.large) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                Spacer(Modifier.size(16.dp))
                Text(text)
            }
        }
    }
}

/** Content padding for scrolling screens. */
val screenPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)

@Composable
fun EmptyState(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action != null) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onAction) { Text(action) }
        }
    }
}
