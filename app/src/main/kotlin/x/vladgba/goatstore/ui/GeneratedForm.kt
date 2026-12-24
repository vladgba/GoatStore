package x.vladgba.goatstore.ui

import x.vladgba.goatstore.core.Loc
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import x.vladgba.goatstore.core.FormDropdown
import x.vladgba.goatstore.core.FormHeader
import x.vladgba.goatstore.core.FormItem
import x.vladgba.goatstore.core.FormSubForm
import x.vladgba.goatstore.core.FormSwitch
import x.vladgba.goatstore.core.FormText
import x.vladgba.goatstore.core.TypedSettings
import x.vladgba.goatstore.core.regexError
import x.vladgba.goatstore.core.subFormRows

/** Renders Obtainium-style generated forms. Values are kept by the caller. */
@Composable
fun GeneratedForm(
    items: List<FormItem>,
    values: Map<String, Any?>,
    onChange: (String, Any?) -> Unit,
    modifier: Modifier = Modifier,
    exclusive: List<Set<String>> = listOf(setOf("shizukuPretendToBeGooglePlay", "shizukuPretendToBeGalaxyStore")),
) {
    val ts = TypedSettings(values)
    fun setSwitch(key: String, v: Boolean) {
        onChange(key, v)
        if (v) exclusive.filter { key in it }.flatten().filter { it != key && values.containsKey(it) }.forEach { onChange(it, false) }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (item in items) {
            if (!item.isVisible(values)) continue
            val label = item.labelWhen?.invoke(values) ?: item.label
            val subtitle = item.subtitle?.invoke(values)
            when (item) {
                is FormHeader -> {
                    HorizontalDivider(Modifier.padding(top = 8.dp))
                    Text(tr(item.label), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                }
                is FormText -> {
                    val v = ts.str(item.key)
                    val err = if (item.isRegex) regexError(v) else null
                    OutlinedTextField(
                        value = v,
                        onValueChange = { onChange(item.key, it) },
                        label = { Text(tr(label) + if (item.isRequired(values)) " *" else "") },
                        placeholder = item.hint?.let { { Text(tr(it)) } },
                        isError = err != null,
                        supportingText = err?.let { { Text(it) } },
                        singleLine = !item.multiline,
                        minLines = if (item.multiline) 2 else 1,
                        visualTransformation = if (item.password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                is FormSwitch -> Row(
                    Modifier.fillMaxWidth().clickable(enabled = !item.disabled) { setSwitch(item.key, !ts.bool(item.key, item.value)) }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(tr(label), style = MaterialTheme.typography.bodyMedium)
                        subtitle?.let { Subtitle(it) }
                    }
                    Switch(checked = ts.bool(item.key, item.value), onCheckedChange = { setSwitch(item.key, it) }, enabled = !item.disabled)
                }
                is FormSubForm -> {
                    val rows = subFormRows(values[item.key].takeIf { values.containsKey(item.key) } ?: item.value)
                    Text(tr(item.label), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                    rows.forEachIndexed { idx, row ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                            GeneratedForm(
                                item.items, row,
                                { k, v -> onChange(item.key, rows.toMutableList().also { it[idx] = row + (k to v) }) },
                                Modifier.weight(1f), exclusive,
                            )
                            IconButton(onClick = { onChange(item.key, rows.toMutableList().also { it.removeAt(idx) }) }) {
                                Icon(Icons.Default.Delete, contentDescription = Loc.t("Remove"))
                            }
                        }
                    }
                    TextButton(onClick = { onChange(item.key, rows + listOf(item.newRow())) }) {
                        Icon(Icons.Default.Add, null)
                        Text(" Add")
                    }
                }
                is FormDropdown -> {
                    DropdownField(label, item.options, ts.str(item.key).ifEmpty { item.value }) { onChange(item.key, it) }
                    subtitle?.let { Subtitle(it) }
                }
            }
        }
    }
}

@Composable
private fun Subtitle(text: String) =
    Text(tr(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun DropdownField(label: String, options: List<Pair<String, String>>, value: String, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = (options.firstOrNull { it.first == value }?.second ?: value).let { tr(it) },
            onValueChange = {},
            readOnly = true,
            label = { Text(tr(label)) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null) },
            modifier = Modifier.fillMaxWidth(),
        )
        Box(Modifier.matchParentSize().clickable { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (k, l) -> DropdownMenuItem(text = { Text(tr(l)) }, onClick = { onSelect(k); open = false }) }
        }
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr(label), style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(tr(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
