package dev.williamcherry.lifetimeincome.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/** A text field for forms: full width, one line, with an error line when [error] is set. */
@Composable
fun FormField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    error: String? = null,
    hint: String? = null,
    placeholder: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    prefix: String? = null,
    suffix: String? = null,
    singleLine: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        prefix = prefix?.let { { Text(it) } },
        suffix = suffix?.let { { Text(it) } },
        isError = error != null,
        supportingText = (error ?: hint)?.let { { Text(it) } },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 3,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
    )
}

/** A number field; [error] is set when the text isn't a number (or is required and empty). */
class NumberDraft(initial: Double?, private val required: Boolean = true, private val range: ClosedFloatingPointRange<Double>? = null) {
    var text by mutableStateOf(initial?.let(::fieldText) ?: "")
    val value: Double? get() = parseNumber(text)
    val error: String?
        get() {
            if (text.isBlank()) return if (required) "Required" else null
            val v = value ?: return "Enter a number"
            if (range != null && v !in range) return "Between ${fieldText(range.start)} and ${fieldText(range.endInclusive)}"
            return null
        }
}

@Composable
fun NumberField(
    label: String, draft: NumberDraft, prefix: String? = null, suffix: String? = null, hint: String? = null,
    decimals: Boolean = true,
) = FormField(
    label, draft.text, { draft.text = it }, error = draft.error, hint = hint, prefix = prefix, suffix = suffix,
    keyboard = if (decimals) KeyboardType.Decimal else KeyboardType.Number,
)

/** A date typed as MM/DD/YYYY (or ISO). */
class DateDraft(initial: dev.williamcherry.lifetimeincome.engine.CalendarDate?, private val required: Boolean = true) {
    var text by mutableStateOf(initial?.entryText ?: "")
    val value get() = dev.williamcherry.lifetimeincome.engine.CalendarDate.parseUserInput(text)
    val error: String?
        get() = when {
            text.isBlank() -> if (required) "Required" else null
            value == null -> "Use MM/DD/YYYY"
            else -> null
        }
}

@Composable
fun DateField(label: String, draft: DateDraft, hint: String? = null) =
    FormField(label, draft.text, { draft.text = it }, error = draft.error, hint = hint, placeholder = "MM/DD/YYYY")

/** A read-only field that opens a menu of [options]. */
@Composable
fun <T> Picker(label: String, options: List<T>, selected: T, display: (T) -> String, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    // Screen readers hear one control, "Label: value", that opens the menu (the menu is its own window).
    Box(Modifier.fillMaxWidth().padding(vertical = 2.dp).clearAndSetSemantics {
        contentDescription = "$label: ${display(selected)}"
        role = Role.DropdownList
        onClick(label = "Change") { open = true; true }
    }) {
        OutlinedTextField(
            value = display(selected), onValueChange = {}, readOnly = true, label = { Text(label) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
            modifier = Modifier.fillMaxWidth(),
        )
        // The text field swallows taps; this layer opens the menu.
        Box(Modifier.matchParentSize().clickable { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (option in options) {
                DropdownMenuItem(text = { Text(display(option)) }, onClick = { onSelect(option); open = false })
            }
        }
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, detail: String? = null) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 16.dp, bottom = 4.dp),
    )
}

/** A labelled figure in a card, for the overview. */
@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, detail: String? = null, warn: Boolean = false) {
    Card(modifier, colors = CardDefaults.cardColors(
        containerColor = if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** A label and a value on one line, for detail lists. */
@Composable
fun ValueRow(label: String, value: String, emphasized: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
             color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = if (emphasized) FontWeight.SemiBold else null)
    }
}
