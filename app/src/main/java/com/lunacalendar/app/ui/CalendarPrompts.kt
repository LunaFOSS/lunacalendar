@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.lunacalendar.app.ui

import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.Prompt
import java.time.LocalDate

private const val DAY_MILLIS = 86_400_000L

private fun DatePickerState.navigationDate(): LocalDate? {
    val selected = selectedDateMillis?.let { LocalDate.ofEpochDay(it / DAY_MILLIS) }
    if (displayMode == DisplayMode.Input) return selected
    val month = LocalDate.ofEpochDay(displayedMonthMillis / DAY_MILLIS)
    return if (selected?.withDayOfMonth(1) == month) selected else month
}

@Composable
internal fun CalendarPrompt(
    action: Prompt, state: CalendarState, model: CalendarViewModel, onPermission: () -> Unit,
) {
    val dismiss = { model.prompt(null) }
    when (action) {
        Prompt.PERMISSION -> AlertDialog(onDismissRequest = dismiss,
            title = { Text("Calendar access") },
            text = { Text("System events need calendar access. Private and Encrypted events work without it.") },
            confirmButton = { TextButton(onPermission) { Text("Settings") } },
            dismissButton = { TextButton(dismiss) { Text("Cancel") } })
        Prompt.DATE -> GoToDatePrompt(state.date, model::select, dismiss)
        else -> Unit
    }
}

@Composable
internal fun GoToDatePrompt(date: LocalDate, select: (LocalDate) -> Unit, dismiss: () -> Unit) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = date.toEpochDay() * DAY_MILLIS)
    // Material keeps the last selected date when only the displayed year or month changes.
    LaunchedEffect(picker.displayedMonthMillis, picker.displayMode) {
        if (picker.displayMode == DisplayMode.Picker) {
            picker.selectedDateMillis = picker.navigationDate()?.toEpochDay()?.times(DAY_MILLIS)
        }
    }
    DatePickerDialog(onDismissRequest = dismiss,
        confirmButton = {
            TextButton({ picker.navigationDate()?.let(select) }, enabled = picker.navigationDate() != null) { Text("Go") }
        }, dismissButton = { TextButton(dismiss) { Text("Cancel") } }) {
        CalendarDatePicker(picker)
    }
}

@Composable
internal fun CalendarDatePicker(state: DatePickerState) {
    // With no title, Material keeps 12 dp below the date and mode toggle but none above.
    DatePicker(state, Modifier.verticalScroll(rememberScrollState()).padding(top = 12.dp), title = null)
}

@Composable
internal fun PasswordField(
    value: String, label: String, enabled: Boolean, onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier, imeAction: ImeAction = ImeAction.Next, onDone: () -> Unit = {},
) {
    var shown by remember(label, enabled) { mutableStateOf(false) }
    OutlinedTextField(value, onValueChange, modifier.fillMaxWidth(),
        enabled = enabled, singleLine = true, label = { Text(label) },
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false,
            imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        trailingIcon = {
            val field = if (label == "Confirm password") "password confirmation" else label.lowercase()
            IconButton({ shown = !shown }, enabled = enabled) {
                Icon(if (shown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    if (shown) "Hide $field" else "Show $field", Modifier.size(22.dp))
            }
        })
}

@Composable
internal fun PasswordPrompt(action: Prompt, state: CalendarState, model: CalendarViewModel) {
    val dismiss = { model.prompt(null) }
    var save by remember { mutableStateOf(false) }
    val change = action == Prompt.CHANGE
    val unlock = action == Prompt.UNLOCK
    val credential = action == Prompt.SAVE_CREDENTIAL
    val single = unlock || credential
    var password by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var issue by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val enabled = !state.working && password.isNotEmpty()
    fun submit() {
        if (!enabled) return
        val next = if (change) replacement else password
        issue = when {
            !single && next.length < 8 -> "Use at least 8 characters"
            !single && next != confirmation -> "Passwords differ"
            else -> null
        }
        if (issue != null) return
        model.authenticate(password.toCharArray(), if (change) replacement.toCharArray() else null, remember = credential || save)
        save = false
        password = ""
        replacement = ""
        confirmation = ""
    }
    BackHandler { dismiss() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.Lock, null)
                Text(when {
                    change -> "Change password"
                    unlock -> "Unlock encrypted events"
                    credential -> "Save password with device credential"
                    else -> "Set encryption password"
                }, style = MaterialTheme.typography.titleLarge.copy(lineBreak = LineBreak.Heading))
            }
            @Composable fun field(value: String, label: String, last: Boolean, modifier: Modifier = Modifier,
                update: (String) -> Unit) {
                PasswordField(value, label, !state.working, { issue = null; update(it) }, modifier,
                    if (last) ImeAction.Done else ImeAction.Next, ::submit)
            }
            field(password, if (change) "Current password" else "Password", single,
                Modifier.focusRequester(focus)) { password = it }
            if (change) field(replacement, "New password", false) { replacement = it }
            if (!single) field(confirmation, "Confirm password", true) { confirmation = it }
            if (!change && !credential && (!state.passwordSaved || !unlock || state.error != null)) {
                val enabled = !state.working && state.deviceSecure
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(save, enabled, Role.Checkbox) { save = it },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Checkbox(save, onCheckedChange = null, enabled = enabled)
                    Text("Save password with device credential", Modifier.weight(1f))
                }
                if (!state.deviceSecure) Text("Set a PIN, pattern or password in Settings.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (unlock && state.passwordSaved && state.deviceSecure) {
                TextButton({ model.requestCredential() }, enabled = !state.working) { Text("Use device credential") }
            }
            if (action == Prompt.CREATE) Text("Forgotten passwords can’t be recovered.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            (issue ?: state.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.working) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(dismiss, enabled = !state.working) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(::submit, enabled = enabled) {
                    Text(if (unlock) "Unlock" else if (change || credential) "Save" else "Set password")
                }
            }
        }
    }
    LaunchedEffect(state.working) { if (!state.working) focus.requestFocus() }
}
