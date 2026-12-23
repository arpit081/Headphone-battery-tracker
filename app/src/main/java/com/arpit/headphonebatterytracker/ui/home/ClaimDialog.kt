package com.arpit.headphonebatterytracker.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.arpit.headphonebatterytracker.headphones.TrackingMode

/** Hours typed by the user ("8", "7.5" or "7,5"), or null if it isn't a believable battery life. */
internal fun parseHours(text: String): Double? =
    text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.5..200.0 }

/** Lets the user type the battery life printed on the box. Saving with both fields empty goes back to the built-in list. */
@Composable
internal fun ClaimDialog(
    current: Map<TrackingMode, Double>,
    onDismiss: () -> Unit,
    onSave: (Map<TrackingMode, Double>) -> Unit,
) {
    fun shown(mode: TrackingMode) = current[mode]?.toString()?.removeSuffix(".0").orEmpty()
    var anc by rememberSaveable { mutableStateOf(shown(TrackingMode.ANC)) }
    var normal by rememberSaveable { mutableStateOf(shown(TrackingMode.NORMAL)) }
    fun valid(text: String) = text.isBlank() || parseHours(text) != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Claimed battery life") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Enter the hours from the box or the company's website. For earbuds, use the earbuds alone, not the total with the case.")
                HoursField("Hours with ANC on", anc, valid(anc)) { anc = it }
                HoursField("Hours with ANC off, or no ANC", normal, valid(normal)) { normal = it }
                Text("Leave a field empty if you don't know it. Clear both to use the app's own list.")
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid(anc) && valid(normal),
                onClick = {
                    onSave(
                        buildMap {
                            parseHours(anc)?.let { put(TrackingMode.ANC, it) }
                            parseHours(normal)?.let { put(TrackingMode.NORMAL, it) }
                        },
                    )
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun HoursField(label: String, value: String, valid: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        isError = !valid,
        supportingText = if (valid) null else ({ Text("Enter a number of hours from 0.5 to 200") }),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}
