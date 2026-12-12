package it.coscienza.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import it.coscienza.app.MainViewModel
import it.coscienza.core.ConfigField
import it.coscienza.core.ConfigSchema
import it.coscienza.core.FieldType
import it.coscienza.core.Json
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val epoch by vm.editVersion.collectAsState()
    var confirmDefaults by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val groups = ConfigSchema.fields.groupBy { it.group }

    key(epoch) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            KeysCard(vm)
            groups.forEach { (name, fields) ->
                var open by remember { mutableStateOf(false) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(name, style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = { open = !open }) { Text(if (open) "Chiudi" else "Apri") }
                        }
                        if (open) {
                            fields.forEachIndexed { i, f ->
                                if (i > 0) HorizontalDivider()
                                FieldEditor(vm, f)
                            }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.saveSettings() }) { Text("Salva") }
                OutlinedButton(onClick = { vm.resetEdit() }) { Text("Annulla modifiche") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { confirmDefaults = true }) { Text("Ripristina predefiniti") }
                OutlinedButton(onClick = { confirmClear = true }) { Text("Svuota chat") }
            }
            Text(
                "Le modifiche si applicano dal ciclo successivo. Le chiavi API non fanno parte della configurazione e non vengono mai esportate.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (confirmDefaults) AlertDialog(
        onDismissRequest = { confirmDefaults = false }, title = { Text("Ripristinare i valori predefiniti?") },
        text = { Text("Obiettivo, soglie, catene di modelli e feed tornano ai valori iniziali. La memoria non viene toccata.") },
        confirmButton = { TextButton(onClick = { vm.restoreDefaults(); confirmDefaults = false }) { Text("Ripristina") } },
        dismissButton = { TextButton(onClick = { confirmDefaults = false }) { Text("Annulla") } }
    )
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false }, title = { Text("Svuotare la chat?") },
        text = { Text("Cancella solo la cronologia mostrata, non la memoria a lungo termine.") },
        confirmButton = { TextButton(onClick = { vm.clearChat(); confirmClear = false }) { Text("Svuota") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Annulla") } }
    )
}

@Composable
private fun KeysCard(vm: MainViewModel) {
    val kv by vm.keysVersion.collectAsState()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Chiavi API", style = MaterialTheme.typography.titleMedium)
            Text(
                "Cifrate con l'Android Keystore. Gemini: Google AI Studio (piano gratuito). Groq: console.groq.com (piano gratuito).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            KeyField(vm, "gemini", "Chiave Gemini", kv)
            KeyField(vm, "groq", "Chiave Groq", kv)
        }
    }
}

@Composable
private fun KeyField(vm: MainViewModel, provider: String, label: String, version: Int) {
    var text by remember(version) { mutableStateOf("") }
    val present = remember(version) { vm.hasKey(provider) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = text, onValueChange = { text = it }, label = { Text(label + if (present) " (salvata)" else " (mancante)") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.saveKey(provider, text) }, enabled = text.isNotBlank()) { Text("Salva chiave") }
            if (present) OutlinedButton(onClick = { vm.saveKey(provider, "") }) { Text("Rimuovi") }
        }
    }
}

@Composable
private fun FieldEditor(vm: MainViewModel, f: ConfigField) {
    val cfg = vm.edit
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (f.type) {
            FieldType.BOOL -> {
                var v by remember { mutableStateOf(cfg.bool(f.path, false)) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(f.label, modifier = Modifier.weight(1f))
                    Switch(checked = v, onCheckedChange = { v = it; vm.setField(f.path, it) })
                }
            }
            FieldType.INT -> {
                var t by remember { mutableStateOf(cfg.int(f.path, 0).toString()) }
                OutlinedTextField(
                    value = t, onValueChange = { t = it; it.trim().toIntOrNull()?.let { n -> vm.setField(f.path, n) } },
                    label = { Text(f.label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    isError = t.trim().toIntOrNull() == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
            }
            FieldType.DOUBLE -> {
                var t by remember { mutableStateOf(cfg.dbl(f.path, 0.0).toString()) }
                OutlinedTextField(
                    value = t, onValueChange = { t = it; it.trim().replace(',', '.').toDoubleOrNull()?.let { n -> vm.setField(f.path, n) } },
                    label = { Text(f.label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    isError = t.trim().replace(',', '.').toDoubleOrNull() == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
            }
            FieldType.TEXT, FieldType.LONG_TEXT, FieldType.SECRET -> {
                var t by remember { mutableStateOf(cfg.str(f.path, "")) }
                OutlinedTextField(
                    value = t, onValueChange = { t = it; vm.setField(f.path, it) }, label = { Text(f.label) },
                    singleLine = f.type == FieldType.TEXT, modifier = Modifier.fillMaxWidth(), minLines = if (f.type == FieldType.LONG_TEXT) 3 else 1
                )
                if (f.action.startsWith("discover_models:")) {
                    // «Trova modelli»: elenco dal server locale con i valori scritti nella scheda, anche non ancora salvati
                    val scope = rememberCoroutineScope()
                    var busy by remember { mutableStateOf(false) }
                    var found by remember { mutableStateOf<List<String>?>(null) }
                    var problem by remember { mutableStateOf<String?>(null) }
                    OutlinedButton(enabled = !busy, onClick = {
                        busy = true; problem = null
                        scope.launch {
                            vm.discoverModels(f.action.substringAfter(':'))
                                .onSuccess { names -> if (names.isEmpty()) problem = "Il server risponde ma non elenca modelli." else found = names }
                                .onFailure { e -> problem = e.message ?: e.javaClass.simpleName }
                            busy = false
                        }
                    }) { Text(if (busy) "Cerco…" else "Trova modelli") }
                    problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    val names = found
                    if (names != null) AlertDialog(
                        onDismissRequest = { found = null },
                        title = { Text("Scegli il modello (${names.size})") },
                        text = {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                names.forEach { name ->
                                    TextButton(onClick = { t = name; vm.setField(f.path, name); found = null }) { Text(name) }
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { found = null }) { Text("Chiudi") } }
                    )
                }
            }
            FieldType.STRING_LIST -> {
                var t by remember { mutableStateOf(cfg.strList(f.path).joinToString("\n")) }
                OutlinedTextField(
                    value = t, onValueChange = { t = it; vm.setField(f.path, it.lines().map { l -> l.trim() }.filter { l -> l.isNotEmpty() }) },
                    label = { Text(f.label) }, modifier = Modifier.fillMaxWidth(), minLines = 3
                )
            }
            FieldType.ENUM -> {
                var v by remember { mutableStateOf(cfg.str(f.path, f.options.firstOrNull() ?: "")) }
                Text(f.label)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    f.options.forEach { o -> FilterChip(selected = v == o, onClick = { v = o; vm.setField(f.path, o) }, label = { Text(o) }) }
                }
            }
            FieldType.JSON -> {
                var t by remember { mutableStateOf(Json.stringify(cfg.get(f.path), true)) }
                val parsed = Json.parseOrNull(t)
                OutlinedTextField(
                    value = t, onValueChange = { t = it; Json.parseOrNull(it)?.let { p -> vm.setField(f.path, p) } },
                    label = { Text(f.label) }, modifier = Modifier.fillMaxWidth(), minLines = 6, isError = parsed == null,
                    supportingText = { if (parsed == null) Text("JSON non valido: la modifica non viene applicata.") }
                )
            }
        }
        if (f.help.isNotEmpty()) Text(f.help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
