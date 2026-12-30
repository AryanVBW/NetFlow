package com.netflow.predict

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.netflow.predict.data.model.ThemeMode
import com.netflow.predict.service.NetFlowVpnService
import com.netflow.predict.ui.theme.NetFlowTheme
import dagger.hilt.android.AndroidEntryPoint

/**
 * PLACEHOLDER entry point used while the engine is developed: two buttons to start/stop the VPN.
 * Launch with `--ez autostart true` to start monitoring without a tap (once VPN consent exists,
 * e.g. after `adb shell appops set com.netflow.predict ACTIVATE_VPN allow`).
 * The UI layer replaces this activity.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) startVpnService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            NetFlowTheme(themeMode = ThemeMode.DARK) {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("NetFlow engine harness", style = MaterialTheme.typography.titleLarge)
                        Button(onClick = ::requestStart) { Text("Start monitoring") }
                        OutlinedButton(onClick = ::stopVpnService) { Text("Stop monitoring") }
                    }
                }
            }
        }
        if (intent?.getBooleanExtra("autostart", false) == true) requestStart()
    }

    private fun requestStart() {
        val consent = VpnService.prepare(this)
        if (consent == null) startVpnService() else vpnConsent.launch(consent)
    }

    private fun startVpnService() {
        startForegroundService(
            Intent(this, NetFlowVpnService::class.java).setAction(NetFlowVpnService.ACTION_START)
        )
    }

    private fun stopVpnService() {
        startService(Intent(this, NetFlowVpnService::class.java).setAction(NetFlowVpnService.ACTION_STOP))
    }
}
