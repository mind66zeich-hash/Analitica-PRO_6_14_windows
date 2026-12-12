package it.coscienza.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import it.coscienza.app.ui.CoscienzaTheme
import it.coscienza.app.ui.RootScreen

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            CoscienzaTheme {
                RootScreen(vm)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.container.setForeground(true)
    }

    override fun onStop() {
        vm.container.setForeground(false)
        super.onStop()
    }
}
