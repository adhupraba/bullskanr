package dev.bullskanr.ui.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.db.HoldingEntity
import dev.bullskanr.domain.Dates
import dev.bullskanr.ui.format.formatIsoDate
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PositionSheet(
    symbol: String,
    h: HoldingEntity?,
    onDismiss: () -> Unit,
    onSave: (Double?, Double?, LocalDate?) -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // The stored values exactly, so saving after changing only the date doesn't round them (UI-04).
    var qty by rememberSaveable { mutableStateOf(h?.qty?.let(PositionInput::prefill).orEmpty()) }
    var avg by rememberSaveable { mutableStateOf(h?.avgPrice?.let(PositionInput::prefill).orEmpty()) }
    var date by rememberSaveable { mutableStateOf(h?.buyDate) }
    var picking by remember { mutableStateOf(false) }
    var tried by remember { mutableStateOf(false) }
    val decimal = remember { DecimalFormatSymbols.getInstance().decimalSeparator }
    val q = PositionInput.parseAmount(qty, decimal)
    val a = PositionInput.parseAmount(avg, decimal)
    val today = remember { LocalDate.now(Dates.IST) }
    val valid = q != null && q > 0 && a != null && a > 0 && !PositionInput.isFuture(date, today)

    val qtyError: (@Composable () -> Unit)? =
        if (tried && (q == null || q <= 0)) {
            { Text("Enter how many shares you hold") }
        } else {
            null
        }
    val avgError: (@Composable () -> Unit)? =
        if (tried &&
            (a == null || a <= 0)
        ) {
            { Text("Enter your average price per share, like 1234${decimal}50") }
        } else {
            null
        }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(if (h == null) "Add your $symbol shares" else "Edit your $symbol position", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                qty,
                { qty = it },
                label = { Text("Number of shares") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                isError = qtyError != null,
                supportingText = qtyError,
            )
            OutlinedTextField(
                avg,
                { avg = it },
                label = { Text("Average buy price") },
                prefix = { Text("₹") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
                isError = avgError != null,
                supportingText = avgError,
            )
            Box {
                OutlinedTextField(
                    value = remember(date) { date?.let { formatIsoDate(it) }.orEmpty() },
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("First bought on (optional)") },
                    supportingText = { Text("Used to tell short-term from long-term capital gains") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Box(Modifier.matchParentSize().padding(bottom = 20.dp).clickable { picking = true })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {
                    tried = true
                    if (valid) onSave(q, a, date?.let(LocalDate::parse))
                }, modifier = Modifier.weight(1f)) {
                    Text("Save position")
                }
                if (h != null) {
                    TextButton(onClick = { onSave(null, null, null) }) {
                        Text("Remove", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    if (picking) {
        val init =
            date?.let {
                LocalDate
                    .parse(it)
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli()
            }
        val todayMillis = remember { today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
        // A buy date can't be in the future (the tax note would say "held -30 days").
        val state =
            rememberDatePickerState(
                initialSelectedDateMillis = init,
                selectableDates =
                    object : SelectableDates {
                        override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayMillis

                        override fun isSelectableYear(year: Int) = year <= today.year
                    },
            )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        date =
                            Instant
                                .ofEpochMilli(it)
                                .atZone(ZoneOffset.UTC)
                                .toLocalDate()
                                .toString()
                    }
                    picking = false
                }) { Text("Set date") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}
