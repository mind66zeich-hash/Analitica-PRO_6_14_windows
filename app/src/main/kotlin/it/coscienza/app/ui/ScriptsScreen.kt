package it.coscienza.app.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import it.coscienza.app.MainViewModel
import java.io.File

@Composable
fun ScriptsScreen(vm: MainViewModel) {
    val files by vm.scripts.collectAsState()
    var open by remember { mutableStateOf<File?>(null) }
    var text by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { vm.refreshScripts() }
    LaunchedEffect(open) { text = ""; open?.let { text = vm.readScript(it) } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("Copioni salvati dalle risposte (testo oltre 50 caratteri).", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(files, key = { it.name }) { f ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = MaterialTheme.typography.labelLarge)
                        Text("${f.length() / 1024 + 1} KB", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { open = f }) { Text("Apri") }
                }
            }
        }
        if (files.isEmpty()) item { Text("Nessun copione.") }
    }

    open?.let { f ->
        AlertDialog(
            onDismissRequest = { open = null },
            title = { Text(f.name) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { SelectionContainer { Text(text) } } },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
                        ctx.startActivity(Intent.createChooser(send, "Condividi copione"))
                    }) { Text("Condividi") }
                    TextButton(onClick = { vm.deleteScript(f); open = null }) { Text("Elimina") }
                    TextButton(onClick = { open = null }) { Text("Chiudi") }
                }
            }
        )
    }
}
