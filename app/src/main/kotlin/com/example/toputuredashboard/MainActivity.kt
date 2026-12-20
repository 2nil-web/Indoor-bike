package com.example.toputuredashboard

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                DashboardScreen()
            }
        }
    }
}

private val requiredPermissions: Array<String>
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

@Composable
fun DashboardScreen(vm: DashboardViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val devices by vm.devices.collectAsStateWithLifecycle()
    val metrics by vm.metrics.collectAsStateWithLifecycle()
    val targets by vm.targets.collectAsStateWithLifecycle()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) vm.startScan()
    }

    // Démarrage automatique : permissions puis scan.
    LaunchedEffect(Unit) {
        if (vm.hasPermissions()) vm.startScan() else permissionLauncher.launch(requiredPermissions)
    }

    // Connexion automatique au premier vélo FTMS détecté (ou au premier appareil nommé Toputure).
    LaunchedEffect(devices, state) {
        if (state is BtState.Scanning) {
            val target = devices.firstOrNull { it.ftms }
                ?: devices.firstOrNull { it.name.contains("toputure", ignoreCase = true) }
            if (target != null) vm.connect(target)
        }
    }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Tableau de bord", "Contrôles")

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tab) {
            tabs.forEachIndexed { index, title ->
                Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title) })
            }
        }
        when (tab) {
            0 -> DashboardTab(state = state, metrics = metrics)
            1 -> ControlsTab(
                state = state,
                devices = devices,
                targets = targets,
                onScan = {
                    if (vm.hasPermissions()) vm.startScan() else permissionLauncher.launch(requiredPermissions)
                },
                onDisconnect = { vm.disconnect() },
                onConnect = { vm.connect(it) },
                onResetDistance = { vm.resetDistance() },
                onResetSession = { vm.resetSessionStats() },
                onSetTargetDistanceKm = { vm.setTargetDistanceKm(it) },
                onSetTargetTimeMinutes = { vm.setTargetTimeMinutes(it) },
            )
        }
    }
}

private data class MetricData(val label: String, val value: String, val unit: String)

@Composable
private fun DashboardTab(state: BtState, metrics: ComputedMetrics) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // Paysage : grille plus large et cartes compactes pour tenir sans défilement.
        val compact = maxHeight < 520.dp
        val columns = when {
            maxWidth >= 700.dp -> 4
            maxWidth >= 500.dp -> 3
            else -> 2
        }
        val padding = if (compact) 8.dp else 16.dp

        val cards = listOf(
            MetricData("Vitesse", fmt(metrics.speedKmh, 1), "km/h"),
            MetricData("Vitesse moy.", fmt(metrics.avgSpeedKmh, 1), "km/h"),
            MetricData("Cadence", fmt(metrics.cadenceRpm, 0), "rpm"),
            MetricData("Puissance", fmt(metrics.powerW, 0), "W"),
            MetricData("Puissance moy.", fmt(metrics.avgPowerW, 0), "W"),
            MetricData("Fréquence cardiaque", fmt(metrics.heartRate, 0), "bpm"),
            MetricData("Distance", fmt(metrics.distanceM, 0), "m"),
            MetricData("Distance cible", fmt(metrics.targetDistanceM, 0), "m"),
            MetricData("Temps restant", fmtDuration(metrics.remainingS), ""),
            MetricData("Temps écoulé", fmtDuration(metrics.elapsedS), ""),
            MetricData("Temps cible", fmtDuration(metrics.targetTimeS), ""),
            MetricData("Énergie", fmt(metrics.energyKcal, 0), "kcal"),
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = padding, vertical = if (compact) 4.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 10.dp),
        ) {
            item {
                Text(
                    text = "Indoor bike",
                    style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                )
                Text(
                    text = statusText(state),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                ) {
                    Column(Modifier.padding(if (compact) 8.dp else 14.dp)) {
                        Text(
                            "Constantes mesurées",
                            style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                        )
                        if (!compact) {
                            Text(
                                "Dernière mise à jour : ${if (metrics.lastUpdateMs == 0L) "—" else timeSince(metrics.lastUpdateMs)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                        Spacer(Modifier.height(if (compact) 6.dp else 12.dp))
                        cards.chunked(columns).forEach { row ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
                            ) {
                                row.forEach { metric ->
                                    MetricCard(
                                        metric.label,
                                        metric.value,
                                        metric.unit,
                                        Modifier.weight(1f),
                                        compact,
                                    )
                                }
                            }
                            Spacer(Modifier.height(if (compact) 6.dp else 8.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlsTab(
    state: BtState,
    devices: List<DeviceInfo>,
    targets: Targets,
    onScan: () -> Unit,
    onDisconnect: () -> Unit,
    onConnect: (DeviceInfo) -> Unit,
    onResetDistance: () -> Unit,
    onResetSession: () -> Unit,
    onSetTargetDistanceKm: (Float?) -> Unit,
    onSetTargetTimeMinutes: (Int?) -> Unit,
) {
    var distanceInput by rememberSaveable { mutableStateOf(targets.targetDistanceM?.let { (it / 1000f).toString() } ?: "") }
    var timeInput by rememberSaveable { mutableStateOf((targets.targetTimeS ?: (10 * 60)).let { (it / 60).toString() }) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("Contrôles", style = MaterialTheme.typography.headlineMedium)
            Text(statusText(state), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Connexion vélo", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onScan) { Text("Scanner / Rescanner") }
                        OutlinedButton(onClick = onDisconnect, enabled = state is BtState.Connected || state is BtState.Connecting) {
                            Text("Déconnecter")
                        }
                    }
                    if (state is BtState.Scanning) {
                        Text("Recherche d'appareils BLE…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        if (devices.isNotEmpty() && state !is BtState.Connected) {
            item { Text("Appareils détectés", style = MaterialTheme.typography.titleMedium) }
            items(devices, key = { it.address }) { device ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(device.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${device.address}  •  ${device.rssi} dBm" + if (device.ftms) "  •  FTMS" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Button(onClick = { onConnect(device) }) { Text("Connecter") }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Objectifs", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = distanceInput,
                        onValueChange = { distanceInput = it },
                        label = { Text("Distance à parcourir (km)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = timeInput,
                        onValueChange = { timeInput = it },
                        label = { Text("Temps à parcourir (minutes)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            onSetTargetDistanceKm(distanceInput.replace(',', '.').toFloatOrNull())
                            onSetTargetTimeMinutes(timeInput.toIntOrNull())
                        }) {
                            Text("Appliquer")
                        }
                        OutlinedButton(onClick = {
                            distanceInput = ""
                            timeInput = ""
                            onSetTargetDistanceKm(null)
                            onSetTargetTimeMinutes(null)
                        }) {
                            Text("Effacer")
                        }
                    }
                    Text(
                        "Temps cible par défaut : 10 minutes. Si la distance cible est vide, elle est estimée depuis le temps cible et la vitesse moyenne. Le temps restant est calculé depuis la cible temps, sinon depuis la cible distance et la vitesse.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Session", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onResetDistance) { Text("Réinitialiser la distance") }
                        OutlinedButton(onClick = onResetSession) { Text("Réinitialiser la session") }
                    }
                    Text(
                        "« Réinitialiser la distance » remet le compteur de distance à 0. « Réinitialiser la session » remet aussi la puissance moyenne et les calculs locaux.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricCard(
    label: String,
    value: String,
    unit: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Card(modifier = modifier, colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(if (compact) 8.dp else 12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(
                if (unit.isEmpty()) value else "$value $unit",
                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
            )
        }
    }
}

private fun statusText(state: BtState): String = when (state) {
    BtState.Idle -> "En attente (active le Bluetooth et le vélo)"
    BtState.Scanning -> "Recherche du vélo…"
    is BtState.Connecting -> "Connexion à ${state.name}…"
    is BtState.Connected -> "Connecté à ${state.name}"
    is BtState.Error -> "Erreur : ${state.message}"
}

private fun fmt(value: Number?, decimals: Int = 0): String {
    if (value == null) return "—"
    return if (decimals == 0) {
        String.format(Locale.FRANCE, "%,d", value.toLong())
    } else {
        String.format(Locale.FRANCE, "%,.${decimals}f", value.toDouble())
    }
}

private fun fmtDuration(seconds: Int?): String {
    if (seconds == null) return "—"
    val m = seconds / 60
    val s = seconds % 60
    return String.format(Locale.FRANCE, "%02d:%02d", m, s)
}

private fun timeSince(ts: Long): String {
    val seconds = ((System.currentTimeMillis() - ts) / 1000).coerceAtLeast(0)
    return if (seconds < 60) "il y a ${seconds}s" else "il y a ${seconds / 60}m"
}
