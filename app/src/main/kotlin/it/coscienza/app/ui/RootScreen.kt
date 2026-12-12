package it.coscienza.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import it.coscienza.app.MainViewModel
import it.coscienza.core.LicenseStatus

private val TABS = listOf("Chat" to "💬", "Memoria" to "🧠", "Stato" to "📊", "Copioni" to "📄", "Impostazioni" to "⚙️")

@Composable
fun RootScreen(vm: MainViewModel) {
    val license by vm.license.collectAsState()
    if (license !is LicenseStatus.Activated) {
        LicenseGate(vm, license)
        return
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val snack = remember { SnackbarHostState() }
    val toast by vm.toast.collectAsState()
    LaunchedEffect(toast) {
        toast?.let {
            snack.showSnackbar(it)
            vm.toastShown()
        }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            NavigationBar {
                TABS.forEachIndexed { i, (label, emoji) ->
                    NavigationBarItem(
                        selected = tab == i, onClick = { tab = i },
                        icon = { Text(emoji) }, label = { Text(label, maxLines = 1) }
                    )
                }
            }
        }
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad)) {
            when (tab) {
                0 -> ChatScreen(vm)
                1 -> MemoryScreen(vm)
                2 -> StatsScreen(vm)
                3 -> ScriptsScreen(vm)
                else -> SettingsScreen(vm)
            }
        }
    }
}

@Composable
private fun LicenseGate(vm: MainViewModel, status: LicenseStatus) {
    var key by remember { mutableStateOf("") }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().padding(24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Software non attivato", style = MaterialTheme.typography.headlineSmall)
        Text(
            when (status) {
                is LicenseStatus.NeedsActivation -> "Invia questo codice richiesta al titolare della licenza:\n\n${status.requestCode}"
                is LicenseStatus.Expired -> "Licenza scaduta il ${status.expiry}."
                is LicenseStatus.Invalid -> status.reason
                else -> ""
            },
            modifier = Modifier.padding(vertical = 16.dp)
        )
        OutlinedTextField(value = key, onValueChange = { key = it }, label = { Text("Chiave di licenza") }, singleLine = true)
        Button(onClick = { vm.activate(key) }, modifier = Modifier.padding(top = 12.dp)) { Text("Attiva") }
    }
    }
}
