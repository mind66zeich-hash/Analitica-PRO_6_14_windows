package it.coscienza.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import it.coscienza.app.MainViewModel
import it.coscienza.core.MemoryRecord

@Composable
fun MemoryScreen(vm: MainViewModel) {
    val info by vm.memory.collectAsState()
    val progress by vm.embedProgress.collectAsState()
    var layer by remember { mutableStateOf("tutti") }
    var query by remember { mutableStateOf("") }
    var toDelete by remember { mutableStateOf<MemoryRecord?>(null) }
    var toClear by remember { mutableStateOf<String?>(null) } // "" = tutta la memoria, altrimenti il layer
    LaunchedEffect(Unit) { vm.refreshMemory() }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let { vm.exportMemory(it) } }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importMemory(it) } }

    val shown = info.records.filter { (layer == "tutti" || it.layer == layer) && (query.isBlank() || it.content.contains(query, ignoreCase = true)) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Memoria stratificata", style = MaterialTheme.typography.titleMedium)
                    Text("${info.total} nodi · confidenza media ${"%.2f".format(info.averageConfidence)}")
                    Text(info.byLayer.entries.joinToString(" · ") { "${it.key}: ${it.value}" }.ifEmpty { "vuota" })
                    if (info.byStatus.isNotEmpty()) Text(info.byStatus.entries.joinToString(" · ") { "${it.key}: ${it.value}" }, style = MaterialTheme.typography.bodySmall)
                    Text(info.resonance, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (info.pendingEmbedding > 0) Text("${info.pendingEmbedding} nodi senza vettore (non ricercabili).", color = MaterialTheme.colorScheme.tertiary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.embedPending() }, enabled = progress == null && info.pendingEmbedding > 0) { Text(progress?.let { "Vettorizzo $it" } ?: "Vettorizza") }
                        OutlinedButton(onClick = { vm.refreshMemory() }) { Text("Aggiorna") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { importer.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text("Importa JSON") }
                        OutlinedButton(onClick = { exporter.launch("memoria_coscienza.json") }) { Text("Esporta JSON") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (info.byLayer.containsKey("episodic")) OutlinedButton(onClick = { toClear = "episodic" }) { Text("Svuota episodica") }
                        OutlinedButton(onClick = { toClear = "" }, enabled = info.total > 0) { Text("Svuota tutto") }
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (l in listOf("tutti") + info.byLayer.keys.sorted()) {
                        FilterChip(selected = layer == l, onClick = { layer = l }, label = { Text(l) })
                    }
                }
                OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Cerca nei nodi") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        }
        items(shown, key = { it.id }) { r ->
            var expanded by remember(r.id) { mutableStateOf(false) }
            val long = r.content.length > 280 || r.content.count { it == '\n' } >= 5
            Card(Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${r.layer} · ${r.sourceAgent} · ${r.validationStatus}${if (r.consolidated) " · consolidato" else ""}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(r.content, maxLines = if (expanded) Int.MAX_VALUE else 6)
                    if (long) Text(if (expanded) "Tocca per ridurre" else "Tocca per leggere tutto", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "${r.timestamp.take(19)} · conf ${"%.2f".format(r.confidence)} · crit ${"%.1f".format(r.criticality)} · richiami ${r.accessCount}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = { toDelete = r }) { Text("Elimina") }
                }
            }
        }
        if (shown.isEmpty()) item { Text("Nessun nodo da mostrare.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }

    toClear?.let { l ->
        AlertDialog(
            onDismissRequest = { toClear = null },
            title = { Text(if (l.isEmpty()) "Svuotare tutta la memoria?" else "Svuotare il livello «$l»?") },
            text = { Text("I nodi vengono eliminati in modo definitivo. Se vuoi tenerne una copia, esporta prima il JSON.") },
            confirmButton = { TextButton(onClick = { vm.clearMemory(if (l.isEmpty()) null else l); toClear = null }) { Text("Elimina") } },
            dismissButton = { TextButton(onClick = { toClear = null }) { Text("Annulla") } }
        )
    }
    toDelete?.let { r ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Eliminare il nodo?") },
            text = { Text(r.content.take(200)) },
            confirmButton = { TextButton(onClick = { vm.deleteRecord(r.id); toDelete = null }) { Text("Elimina") } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Annulla") } }
        )
    }
}
