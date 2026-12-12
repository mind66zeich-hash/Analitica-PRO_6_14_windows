package it.coscienza.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.coscienza.app.MainViewModel
import it.coscienza.app.UiMessage

@Composable
fun ChatScreen(vm: MainViewModel) {
    val messages by vm.chat.collectAsState()
    val state by vm.engineState.collectAsState()
    val sending by vm.sending.collectAsState()
    val bootError by vm.bootError.collectAsState()
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        // intestazione: stato interno del sistema
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 12.dp, vertical = 8.dp)) {
            val s = state
            if (s == null) {
                Text(bootError ?: "Avvio del nucleo…", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("${s.stateName} · T ${s.temperature} · ciclo ${s.cycle}", style = MaterialTheme.typography.labelLarge)
                val frac = if (s.tokenBudget > 0) (s.tokensConsumed.toFloat() / s.tokenBudget).coerceIn(0f, 1f) else 0f
                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                val extra = buildString {
                    append("Token ${s.tokensConsumed}/${s.tokenBudget}")
                    if (s.validation.isNotEmpty()) append(" · ${s.validation} (${"%.2f".format(s.alignment)})")
                    s.rcog?.value?.let { append(" · R_cog ${"%.2f".format(it)}") }
                    if (s.phase.isNotEmpty()) append(" · ${s.phase}…")
                }
                Text(extra, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        LazyColumn(
            state = listState, modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (messages.isEmpty()) {
                item {
                    Text(
                        "Assistente personale e di ricerca online. Chiedi pure: per notizie, prezzi e dati recenti cerca da solo sul web. " +
                            "«Ricorda: …» salva un fatto nella memoria. Prima di iniziare inserisci le chiavi API in Impostazioni.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(messages, key = { it.id }) { Bubble(it) }
        }

        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f),
                placeholder = { Text(if (sending > 0) "Elaborazione in corso…" else "Messaggio") }, maxLines = 5
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { vm.send(input); input = "" }, enabled = input.isNotBlank()) { Text("Invia") }
                OutlinedButton(onClick = { vm.sleepNow() }) { Text("Sleep") }
            }
        }
    }
}

@Composable
private fun Bubble(m: UiMessage) {
    val cs = MaterialTheme.colorScheme
    val (bg, align, label) = when (m.role) {
        "user" -> Triple(cs.primary.copy(alpha = 0.18f), Alignment.End, "Tu")
        "endogenous" -> Triple(cs.tertiary.copy(alpha = 0.16f), Alignment.Start, "Pensiero endogeno")
        "flagged" -> Triple(cs.tertiary.copy(alpha = 0.22f), Alignment.Start, "Agente · drift residuo")
        "notice" -> Triple(cs.surfaceVariant, Alignment.CenterHorizontally, "Sistema")
        "error" -> Triple(cs.error.copy(alpha = 0.18f), Alignment.CenterHorizontally, "Errore")
        else -> Triple(cs.surface, Alignment.Start, "Agente")
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = when (align) {
        Alignment.End -> Alignment.CenterEnd
        Alignment.Start -> Alignment.CenterStart
        else -> Alignment.Center
    }) {
        Column(
            Modifier.fillMaxWidth(if (m.role == "user") 0.85f else 0.95f).clip(RoundedCornerShape(14.dp)).background(bg).padding(10.dp)
        ) {
            Text(label + if (m.meta.isNotEmpty() && m.role != "user") " · ${m.meta}" else "", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            SelectionContainer {
                Text(m.text, fontSize = 15.sp)
            }
        }
    }
}
