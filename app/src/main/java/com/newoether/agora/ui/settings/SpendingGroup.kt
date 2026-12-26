package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.newoether.agora.R
import com.newoether.agora.data.ModelPrice
import com.newoether.agora.data.SpendingSettings
import com.newoether.agora.data.local.UsageLedgerRow
import com.newoether.agora.data.spendingOf
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.amountText
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

/** Limits for what the models may cost. Off until the user turns them on. */
@Composable
internal fun SpendingGroup(viewModel: ChatViewModel, rows: List<UsageLedgerRow>?, today: LocalDate, zone: ZoneId) {
    val store = viewModel.settings.settingsManager.spending
    val saved by store.settings.collectAsState(SpendingSettings())
    val enabled by viewModel.settings.enabledModels.collectAsState()
    val custom by viewModel.settings.customProviders.collectAsState()
    val names = rememberRuleNames(viewModel)
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    fun save(changed: SpendingSettings) { scope.launch { store.save(changed) } }
    val spent = remember(rows, saved.prices, custom) { rows?.let { spendingOf(it, saved.prices, custom, zone, today) } }
    val choices = names.choices(enabled, saved.prices.keys).withoutLocal()

    SettingsGroup(title = stringResource(R.string.spending), items = buildList {
        add {
            SwitchRow(
                Icons.Rounded.Payments, stringResource(R.string.spending_on),
                if (saved.on && spent != null) stringResource(R.string.spending_so_far, amountText(spent.today), amountText(spent.month))
                else stringResource(R.string.spending_desc),
                saved.on,
            ) { save(saved.copy(on = it)) }
        }
        if (!saved.on) return@buildList
        add { AmountRow(Icons.Rounded.Today, stringResource(R.string.spending_day), saved.day) { save(saved.copy(day = it)) } }
        add { AmountRow(Icons.Rounded.CalendarMonth, stringResource(R.string.spending_month), saved.month) { save(saved.copy(month = it)) } }
        add {
            SwitchRow(Icons.Rounded.Block, stringResource(R.string.spending_stop), stringResource(R.string.spending_stop_desc), saved.stop) {
                save(saved.copy(stop = it))
            }
        }
    })
    if (!saved.on) return
    SettingsGroup(title = stringResource(R.string.spending_prices), items = buildList {
        choices.filter { it in saved.prices }.forEach { key ->
            val price = saved.prices.getValue(key)
            add { RuleRow(key, names, "${amountText(price.input)} / ${amountText(price.output)}") { editing = key } }
        }
        val missing = spent?.withoutPrice.orEmpty().take(MISSING_MAX).joinToString(", ", transform = names::model)
        add {
            AddRuleRow(
                stringResource(R.string.spending_price_add),
                if (missing.isEmpty()) null else stringResource(R.string.spending_unpriced, missing),
            ) { editing = NEW }
        }
    })
    editing?.let { key ->
        PriceDialog(
            key.takeIf { it != NEW }, saved.prices, choices, names,
            onSave = { save(saved.copy(prices = it)); editing = null }, onDismiss = { editing = null },
        )
    }
}

@Composable
private fun PriceDialog(
    before: String?, prices: Map<String, ModelPrice>, choices: List<String>, names: RuleNames,
    onSave: (Map<String, ModelPrice>) -> Unit, onDismiss: () -> Unit,
) {
    fun plain(value: Double?): String = value?.toBigDecimal()?.stripTrailingZeros()?.toPlainString().orEmpty()
    val old = before?.let(prices::get)
    var input by rememberSaveable { mutableStateOf(plain(old?.input)) }
    var output by rememberSaveable { mutableStateOf(plain(old?.output)) }
    var cached by rememberSaveable { mutableStateOf(plain(old?.cached)) }
    val price = parseAmount(input)?.let { inPrice ->
        parseAmount(output)?.takeIf { cached.isBlank() || parseAmount(cached) != null }?.let { ModelPrice(inPrice, it, parseAmount(cached)) }
    }
    ModelRuleDialog(
        title = stringResource(R.string.spending_price_add), description = stringResource(R.string.spending_price_desc),
        initial = before, choices = choices, names = names, valid = price != null,
        onSave = { onSave(prices - setOfNotNull(before) + (it to checkNotNull(price))) },
        onDelete = { onSave(prices - setOfNotNull(before)) }, onDismiss = onDismiss,
    ) {
        NumberField(stringResource(R.string.usage_input), input, input.isNotEmpty() && parseAmount(input) == null) { input = it }
        NumberField(stringResource(R.string.usage_output), output, output.isNotEmpty() && parseAmount(output) == null) { output = it }
        NumberField(stringResource(R.string.spending_cached), cached, cached.isNotEmpty() && parseAmount(cached) == null) { cached = it }
    }
}

@Composable
private fun SwitchRow(icon: ImageVector, title: String, description: String, on: Boolean, onChange: (Boolean) -> Unit) = SettingsItem(
    headlineContent = { Text(title) },
    supportingContent = { Text(description) },
    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
    trailingContent = { Switch(checked = on, onCheckedChange = onChange) },
    modifier = Modifier.clickable { onChange(!on) },
)

@Composable
private fun AmountRow(icon: ImageVector, title: String, value: Double?, onChange: (Double?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingsItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(value?.let { amountText(it) } ?: stringResource(R.string.spending_none)) },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        modifier = Modifier.clickable { open = true },
    )
    if (!open) return
    var typed by rememberSaveable { mutableStateOf(value?.toBigDecimal()?.stripTrailingZeros()?.toPlainString().orEmpty()) }
    val amount = parseAmount(typed)?.takeIf { it > 0 }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = { open = false },
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = { NumberField(title, typed, typed.isNotBlank() && amount == null, stringResource(R.string.spending_amount_hint)) { typed = it } },
        confirmButton = {
            TextButton(enabled = typed.isBlank() || amount != null, onClick = { open = false; onChange(amount) }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

private const val MISSING_MAX = 5
