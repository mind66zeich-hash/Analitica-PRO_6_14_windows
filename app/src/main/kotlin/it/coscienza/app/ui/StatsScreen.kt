package it.coscienza.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import it.coscienza.app.MainViewModel

@Composable
fun StatsScreen(vm: MainViewModel) {
    val s by vm.stats.collectAsState()
    val st by vm.engineState.collectAsState()
    val log by vm.logLines.collectAsState()
    LaunchedEffect(st?.cycle, st?.busy) { vm.refreshStats() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Sistema", style = MaterialTheme.typography.titleMedium)
                    val cur = st
                    if (cur == null) Text("Nucleo non ancora avviato.") else {
                        Text("${cur.stateName} · attivazione ${"%.2f".format(cur.activation)} · T ${cur.temperature}")
                        Text("Ciclo ${cur.cycle} · token ${cur.tokensConsumed}/${cur.tokenBudget} · pensieri oggi ${cur.dmnToday}")
                        cur.senses?.let { se ->
                            Text(
                                "Temperatura ${"%.1f".format(se.deviceTemperature)} °C · CPU ${"%.1f".format(se.cpuStress)}/10 · RAM ${"%.1f".format(se.ramStress)}/10" +
                                    (se.batteryPercent?.let { b -> " · batteria $b%" } ?: "") + (se.thermalStatus?.let { t -> " · termico $t" } ?: ""),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    Text(
                        "Validatore: esecuzioni ${s.validatorExecutions} · contraddizioni ${s.contradictions} · instabilità ${"%.2f".format(s.instability)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Affidabilità cognitiva R_cog", style = MaterialTheme.typography.titleMedium)
                    val rc = st?.rcog
                    if (rc == null) Text("Non ancora calcolata (modo off, o nessun ciclo eseguito).")
                    else {
                        Text(rc.value?.let { "R_cog = ${"%.3f".format(it)}" } ?: "R_cog non stimabile: campioni ${rc.samples}")
                        Text(
                            "A = ${"%.2f".format(rc.availability)} · R̄_tx = ${"%.2f".format(rc.txReliability)}" +
                                (rc.q?.let { q -> " · q = ${"%.2f".format(q)}" } ?: "") + (rc.sigma2?.let { v -> " · σ² = ${"%.4f".format(v)}" } ?: "") +
                                (rc.chebyshevTerm?.let { c -> " · termine di Chebyshev ${"%.2f".format(c)}" } ?: ""),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Text(
                        "Drift recente: " + s.driftSeries.takeLast(12).joinToString(" ") { "%.2f".format(it) }.ifEmpty { "—" },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Transazioni e integrità", style = MaterialTheme.typography.titleMedium)
                    Text("Commit ${s.commits} · abort ${s.aborts} · rollback ${s.rollbacks}")
                    Text(
                        if (s.chainValid) "Registro eventi: catena di impronte valida (${s.chainEntries} voci)." else "Registro eventi: catena NON valida.",
                        color = if (s.chainValid) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                    )
                    st?.lastPrune?.let { p ->
                        Text(
                            (if (p.dryRun) "Ultimo pruning (simulazione): " else "Ultimo pruning: ") + "${p.evicted} nodi ${if (p.dryRun) "candidati" else "espulsi"}.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        p.candidates.take(5).forEach { c -> Text("• ${"%.2f".format(c.before)}→${"%.2f".format(c.after)}  ${c.content.take(70)}", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
        item { Text("Modelli e quote", style = MaterialTheme.typography.titleMedium) }
        items(s.models, key = { it.id }) { m ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(m.id + if (m.hasKey) "" else "  (chiave mancante)", style = MaterialTheme.typography.labelLarge, color = if (m.hasKey) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                    val u = m.usage
                    fun cap(used: Int, cap: Int) = if (cap > 0) "$used/$cap" else "$used/∞"
                    Text(
                        "min: ${cap(u.rpmUsed, u.limits.rpm)} rich · ${cap(u.tpmUsed, u.limits.tpm)} tok  |  giorno: ${cap(u.rpdUsed, u.limits.rpd)} rich · ${cap(u.tpdUsed, u.limits.tpd)} tok",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "chiamate ${m.stats.calls} · ok ${m.stats.ok} · 429 ${m.stats.rateLimited} · errori ${m.stats.errors} · ${m.stats.avgLatencyMs} ms medi" +
                            if (u.cooldownMs > 0) " · pausa ${u.cooldownMs / 1000}s" else "",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (m.stats.lastError.isNotEmpty()) Text(m.stats.lastError.take(120), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Catene di routing", style = MaterialTheme.typography.titleMedium)
                    s.chains.forEach { (k, v) -> Text("$k: ${v.joinToString(" → ")}", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Registro", style = MaterialTheme.typography.titleMedium)
                    log.takeLast(60).reversed().forEach { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item { OutlinedButton(onClick = { vm.refreshStats() }) { Text("Aggiorna") } }
    }
}
