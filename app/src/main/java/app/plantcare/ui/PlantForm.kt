package app.plantcare.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.plantcare.PlantFields
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Editable state for the add/edit plant form. */
@Stable
class PlantFormState(initial: PlantFields) {
    var name by mutableStateOf(initial.name)
    var room by mutableStateOf(initial.room)
    var potDetails by mutableStateOf(initial.potDetails)
    var waterInstructions by mutableStateOf(initial.waterInstructions)
    var waterInterval by mutableStateOf(initial.waterIntervalDays?.toString() ?: "")
    var fertInstructions by mutableStateOf(initial.fertilizerInstructions)
    var fertInterval by mutableStateOf(initial.fertilizerIntervalDays?.toString() ?: "")
    var lastWatered by mutableStateOf(initial.lastWatered)
    var lastFertilized by mutableStateOf(initial.lastFertilized)

    /** Fields the user typed into; AI suggestions never overwrite these. */
    var touched by mutableStateOf(setOf<String>())

    fun toFields() = PlantFields(
        name = name.trim(),
        room = room.trim(),
        lastWatered = lastWatered,
        waterInstructions = waterInstructions.trim(),
        waterIntervalDays = waterInterval.trim().toIntOrNull(),
        fertilizerInstructions = fertInstructions.trim(),
        lastFertilized = lastFertilized,
        fertilizerIntervalDays = fertInterval.trim().toIntOrNull(),
        potDetails = potDetails.trim(),
    )

    companion object {
        val Saver: Saver<PlantFormState, Any> = Saver(
            save = {
                arrayListOf(
                    it.name, it.room, it.waterInstructions, it.waterInterval, it.fertInstructions,
                    it.fertInterval, it.lastWatered?.toString() ?: "", it.lastFertilized?.toString() ?: "",
                    it.touched.joinToString(","), it.potDetails,
                )
            },
            restore = { v ->
                @Suppress("UNCHECKED_CAST") val l = v as List<String>
                PlantFormState(
                    PlantFields(
                        l[0], l[1], l[6].toDateOrNull(), l[2], l[3].toIntOrNull(),
                        l[4], l[7].toDateOrNull(), l[5].toIntOrNull(), potDetails = l.getOrElse(9) { "" },
                    )
                ).apply { touched = l[8].split(",").filter { it.isNotEmpty() }.toSet() }
            },
        )

        private fun String.toDateOrNull() = if (isEmpty()) null else LocalDate.parse(this)
    }
}

@Composable
fun rememberPlantFormState(initial: () -> PlantFields): PlantFormState =
    rememberSaveable(saver = PlantFormState.Saver) { PlantFormState(initial()) }

/**
 * The shared form fields. [afterRoom] is shown between the room and the care fields
 * (the Add screen puts the AI suggestion button there).
 */
@Composable
fun PlantFormFields(
    form: PlantFormState,
    rooms: List<String>,
    showFertilizerInterval: Boolean,
    onNameDone: () -> Unit = {},
    afterRoom: @Composable () -> Unit = {},
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = form.name,
            onValueChange = { form.name = it; form.touched += "name" },
            label = { Text("Plant name or type") },
            placeholder = { Text("e.g. Pothos, Monstera deliciosa") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { onNameDone() }),
            modifier = Modifier.fillMaxWidth(),
        )
        RoomField(form.room, rooms) { form.room = it }
        OutlinedTextField(
            value = form.potDetails,
            onValueChange = { form.potDetails = it; form.touched += "pot" },
            label = { Text("Pot details") },
            placeholder = { Text("e.g. 6 in terracotta, drainage hole") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth(),
        )

        afterRoom()

        DateField("Last watered", form.lastWatered) { form.lastWatered = it }
        OutlinedTextField(
            value = form.waterInstructions,
            onValueChange = { form.waterInstructions = it; form.touched += "water" },
            label = { Text("Water instructions") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = form.waterInterval,
            onValueChange = { v -> form.waterInterval = v.filter(Char::isDigit); form.touched += "waterInterval" },
            label = { Text("Water interval (days)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        DateField("Last fertilized", form.lastFertilized) { form.lastFertilized = it }
        OutlinedTextField(
            value = form.fertInstructions,
            onValueChange = { form.fertInstructions = it; form.touched += "fert" },
            label = { Text("Fertilizer instructions") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        if (showFertilizerInterval) {
            OutlinedTextField(
                value = form.fertInterval,
                onValueChange = { v -> form.fertInterval = v.filter(Char::isDigit); form.touched += "fertInterval" },
                label = { Text("Fertilizer interval (days)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private val PICKER_DATE_FMT = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy")

/** A read-only field that opens a calendar. Future dates can't be picked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateField(label: String, value: LocalDate?, onChange: (LocalDate?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedTextField(
            value = value?.format(PICKER_DATE_FMT) ?: "Not set",
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { Icon(Icons.Outlined.CalendarMonth, "Pick date") },
            modifier = Modifier.fillMaxWidth(),
        )
        // Cover the field so a tap anywhere opens the picker.
        Box(Modifier.matchParentSize().clickable { open = true })
    }
    if (open) {
        val today = LocalDate.now()
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (value ?: today).toUtcMillis(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today.toUtcMillis()
                override fun isSelectableYear(year: Int) = year <= today.year
            },
        )
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { onChange(it.toLocalDate()) }
                    open = false
                }) { Text("OK") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { onChange(today); open = false }) { Text("Today") }
                    TextButton(onClick = { onChange(null); open = false }) { Text("Clear") }
                    TextButton(onClick = { open = false }) { Text("Cancel") }
                }
            },
        ) { DatePicker(state = state) }
    }
}

private fun LocalDate.toUtcMillis() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun Long.toLocalDate() = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoomField(value: String, rooms: List<String>, onChange: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val options = rooms.filter { value.isBlank() || it.contains(value.trim(), ignoreCase = true) }
    ExposedDropdownMenuBox(expanded = expanded && options.isNotEmpty(), onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = value,
            onValueChange = { onChange(it); expanded = true },
            label = { Text("Room") },
            singleLine = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryEditable, true),
        )
        ExposedDropdownMenu(expanded = expanded && options.isNotEmpty(), onDismissRequest = { expanded = false }) {
            options.forEach { r ->
                DropdownMenuItem(text = { Text(r) }, onClick = { onChange(r); expanded = false })
            }
        }
    }
}

@Composable
internal fun Hint(text: String, error: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
