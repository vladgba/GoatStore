package x.vladgba.goatstore.ui

import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.R
import androidx.compose.ui.res.stringResource
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import x.vladgba.goatstore.core.PinHostRule
import x.vladgba.goatstore.core.PinStore
import x.vladgba.goatstore.core.PinnedCertificate
import x.vladgba.goatstore.core.Settings
import x.vladgba.goatstore.core.UserPinSet
import x.vladgba.goatstore.core.builtInPinnedHosts
import x.vladgba.goatstore.core.normalizePinHost
import x.vladgba.goatstore.core.parseX509
import x.vladgba.goatstore.core.pemBlocksToDers
import java.text.DateFormat
import java.util.Date

/** Port of pages/pinned_certificates.dart: global toggles, built-in pin sets and user pin sets. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PinnedCertificatesScreen(onBack: () -> Unit, toast: (String) -> Unit) {
    val s = Settings.current
    var tick by remember { mutableIntStateOf(0) }
    fun bump() { tick++ }
    var editing by remember { mutableStateOf<UserPinSet?>(null) }
    var creating by remember { mutableStateOf(false) }
    val date = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    fun guarded(block: () -> Unit) { runCatching(block).onFailure { toast(it.message ?: Loc.t("Failed")) }; bump() }

    if (creating || editing != null) {
        PinSetEditor(editing, { creating = false; editing = null }, toast) { set ->
            guarded { if (editing == null) PinStore.addUserSet(set) else PinStore.updateUserSet(set) }
            creating = false; editing = null
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(R.string.pinned_certificates_db98)) }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Loc.t("Back")) } },
            actions = { IconButton({ creating = true }) { Icon(Icons.Default.Add, Loc.t("Add pin set")) } })
        androidx.compose.runtime.key(tick) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SwitchRow("Enable certificate pinning", s.enableCertificatePinning, Loc.t("Pinned hosts only accept the certificates listed here")) { s.enableCertificatePinning = it; bump() }
                SwitchRow("Use the Android certificate store", s.useAndroidCertStore, Loc.t("No effect here: unpinned hosts always use Android's certificate store")) { s.useAndroidCertStore = it; bump() }
                PinStore.loadError?.let { Text(Loc.t("The pin store could not be loaded: %1\$s", it), color = MaterialTheme.colorScheme.error) }
                HorizontalDivider()
                Text(stringResource(R.string.your_pin_sets_207d), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                if (PinStore.userSets.isEmpty()) Text(stringResource(R.string.no_custom_pin_sets_yet_b64f), style = MaterialTheme.typography.bodySmall)
                PinStore.userSets.forEach { set ->
                    Card(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(set.displayLabel, style = MaterialTheme.typography.titleSmall)
                                Text(set.hosts.joinToString { it.display }, style = MaterialTheme.typography.bodySmall)
                                Text("${set.certificates.size} certificate(s)", style = MaterialTheme.typography.labelSmall)
                            }
                            IconButton({ editing = set }) { Icon(Icons.Default.Edit, Loc.t("Edit")) }
                            IconButton({ guarded { PinStore.deleteUserSet(set.id) } }) { Icon(Icons.Default.Delete, Loc.t("Delete")) }
                        }
                    }
                }
                HorizontalDivider()
                Text(stringResource(R.string.built_in_pin_sets_438e), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                builtInPinnedHosts.forEach { h ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("*.${h.host}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                Switch(PinStore.builtInHostEnabled(h.host), { guarded { PinStore.setBuiltInHostEnabled(h.host, it) } })
                            }
                            h.certificates.forEach { c ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(c.displayName, style = MaterialTheme.typography.bodyMedium)
                                        Text(Loc.t("Expires %1\$s", date.format(Date(c.notAfter))), style = MaterialTheme.typography.labelSmall)
                                        Text(c.sha256, style = MaterialTheme.typography.labelSmall)
                                    }
                                    Switch(PinStore.builtInCertEnabled(h.host, c), { guarded { PinStore.setBuiltInCertEnabled(h.host, c.sha256, it) } })
                                }
                            }
                            TextButton({ guarded { PinStore.restoreBuiltInHost(h.host) } }) { Text(stringResource(R.string.restore_defaults_9fa0)) }
                        }
                    }
                }
                if (PinStore.hasBuiltInOverrides) OutlinedButton({ guarded { PinStore.restoreAllBuiltIn() } }) { Text(stringResource(R.string.restore_all_built_in_pin_sets_4e29)) }
            }
        }
    }
}

private fun readCertificates(ctx: Context, uri: Uri): List<PinnedCertificate> {
    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error(Loc.t("Could not read the file"))
    val text = bytes.toString(Charsets.ISO_8859_1)
    val ders = if ("-----BEGIN CERTIFICATE-----" in text) pemBlocksToDers(text) else listOf(bytes)
    return ders.map { PinnedCertificate.fromX509(parseX509(it)) }
}

/** Port of pages/pin_set_editor.dart: edit the label, host rules and certificates of one user pin set. */
@Composable
fun PinSetEditor(existing: UserPinSet?, onCancel: () -> Unit, toast: (String) -> Unit, onSave: (UserPinSet) -> Unit) {
    val ctx = LocalContext.current
    var label by remember { mutableStateOf(existing?.label ?: "") }
    val hosts = remember { mutableStateListOf<PinHostRule>().also { l -> existing?.hosts?.let(l::addAll) } }
    val certs = remember { mutableStateListOf<PinnedCertificate>().also { l -> existing?.certificates?.let(l::addAll) } }
    var hostInput by remember { mutableStateOf("") }
    var subdomains by remember { mutableStateOf(false) }
    var pasteOpen by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching { readCertificates(ctx, uri) }
            .onSuccess { found -> found.filter { f -> certs.none { it.sha256 == f.sha256 } }.let(certs::addAll) }
            .onFailure { toast(Loc.t("Not a valid certificate: %1\$s", it.message)) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(if (existing == null) Loc.t("New pin set") else Loc.t("Edit pin set"), style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(label, { label = it }, label = { Text(stringResource(R.string.label_optional_9a0d)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.hosts_8124), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        hosts.forEachIndexed { i, h ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(h.display, Modifier.weight(1f))
                IconButton({ hosts.removeAt(i) }) { Icon(Icons.Default.Delete, Loc.t("Remove host")) }
            }
        }
        OutlinedTextField(hostInput, { hostInput = it }, label = { Text(stringResource(R.string.host_or_url_5005)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        SwitchRow("Include subdomains", subdomains) { subdomains = it }
        OutlinedButton({
            val n = normalizePinHost(hostInput)
            if (n == null) toast(Loc.t("Invalid host"))
            else {
                val rule = PinHostRule(n, subdomains)
                if (rule in hosts) toast(Loc.t("Duplicate host: %1\$s", n)) else {
                    PinStore.overlappingUserSets(n, existing?.id).firstOrNull()?.let { toast(Loc.t("Note: %1\$s is also covered by \"%2\$s\"", n, it.displayLabel)) }
                    hosts += rule; hostInput = ""
                }
            }
        }) { Text(stringResource(R.string.add_host_af7f)) }
        Text(stringResource(R.string.certificates_5a6c), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        val date = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
        certs.forEachIndexed { i, c ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.displayName)
                    Text(Loc.t("Expires %1\$s", date.format(Date(c.notAfter))), style = MaterialTheme.typography.labelSmall)
                    Text(c.sha256, style = MaterialTheme.typography.labelSmall)
                }
                IconButton({ certs.removeAt(i) }) { Icon(Icons.Default.Delete, Loc.t("Remove certificate")) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ picker.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.import_file_28dd)) }
            OutlinedButton({ pasteOpen = true }) { Text(stringResource(R.string.paste_pem_1b65)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onCancel) { Text(stringResource(R.string.cancel_ea47)) }
            OutlinedButton({
                runCatching {
                    val set = UserPinSet(existing?.id ?: UserPinSet.newId(), label.trim(), hosts.toList(), certs.toList())
                    PinStore.validateUserSet(set, existing?.id)
                    set
                }.onSuccess(onSave).onFailure { toast(it.message ?: Loc.t("Invalid pin set")) }
            }) { Text(stringResource(R.string.save_c9cc)) }
        }
    }
    if (pasteOpen) {
        var pem by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pasteOpen = false },
            title = { Text(stringResource(R.string.paste_pem_certificate_s_239d)) },
            text = { OutlinedTextField(pem, { pem = it }, modifier = Modifier.fillMaxWidth(), minLines = 5) },
            confirmButton = {
                TextButton({
                    runCatching { pemBlocksToDers(pem).also { require(it.isNotEmpty()) { Loc.t("No certificate found") } }.map { PinnedCertificate.fromX509(parseX509(it)) } }
                        .onSuccess { found -> found.filter { f -> certs.none { it.sha256 == f.sha256 } }.let(certs::addAll); pasteOpen = false }
                        .onFailure { toast(Loc.t("Not a valid certificate: %1\$s", it.message)) }
                }) { Text(stringResource(R.string.add_ec21)) }
            },
            dismissButton = { TextButton({ pasteOpen = false }) { Text(stringResource(R.string.cancel_ea47)) } },
        )
    }
}
