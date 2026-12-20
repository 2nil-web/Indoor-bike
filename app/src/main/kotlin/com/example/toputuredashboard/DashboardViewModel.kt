package com.example.toputuredashboard

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

data class Targets(
    val targetDistanceM: Int? = null,
    val targetTimeS: Int? = 10 * 60, // 10 minutes par défaut
)

data class ComputedMetrics(
    val speedKmh: Float? = null,
    val avgSpeedKmh: Float? = null,
    val cadenceRpm: Float? = null,
    val avgCadenceRpm: Float? = null,
    val distanceM: Int? = null,
    val targetDistanceM: Int? = null,
    val powerW: Int? = null,
    val avgPowerW: Int? = null,
    val energyKcal: Int? = null,
    val heartRate: Int? = null,
    val elapsedS: Int? = null,
    val remainingS: Int? = null,
    val targetTimeS: Int? = null,
    val lastUpdateMs: Long = 0L,
)

class DashboardViewModel(app: Application) : AndroidViewModel(app) {
    private val repository = BikeBleRepository(app)

    val state = repository.state
    val devices = repository.devices

    private val _targets = MutableStateFlow(Targets())
    val targets: StateFlow<Targets> = _targets

    private val _metrics = MutableStateFlow(ComputedMetrics())
    val metrics: StateFlow<ComputedMetrics> = _metrics

    // Moyenne de puissance calculée côté appli.
    private var powerSum: Long = 0
    private var powerCount: Int = 0
    private var lastPowerSampleMs: Long = 0L

    // Calcul de vitesse par delta distance/temps (fallback si le vélo ne fournit pas la vitesse).
    private var lastDistanceM: Int? = null
    private var lastDistanceMs: Long = 0L
    private var computedSpeedKmh: Float? = null

    // Temps de session local (fallback si le vélo ne fournit pas elapsed).
    private var sessionStartMs: Long? = null

    init {
        viewModelScope.launch {
            repository.metrics.collectLatest { raw ->
                recompute(raw, _targets.value)
            }
        }
        viewModelScope.launch {
            _targets.collectLatest { t ->
                recompute(repository.metrics.value, t)
            }
        }
    }

    private fun recompute(raw: BikeMetrics, t: Targets) {
        val now = System.currentTimeMillis()

        // Puissance moyenne calculée
        raw.powerW?.let { p ->
            if (now - lastPowerSampleMs > 500) { // évite de sur-compter les mêmes trames
                powerSum += p
                powerCount += 1
                lastPowerSampleMs = now
            }
        }
        val avgPower = if (powerCount > 0) (powerSum.toDouble() / powerCount).toInt() else raw.avgPowerW

        // Vitesse calculée (fallback) à partir du delta de distance
        val dist = raw.distanceM
        if (dist != null) {
            val lastD = lastDistanceM
            val lastT = lastDistanceMs
            if (lastD != null && lastT > 0 && now > lastT) {
                val deltaM = dist - lastD
                val deltaS = (now - lastT) / 1000f
                if (deltaM >= 0 && deltaS in 0.5f..10f) {
                    val inst = (deltaM / deltaS) * 3.6f
                    computedSpeedKmh = if (computedSpeedKmh == null) inst else (computedSpeedKmh!! * 0.6f + inst * 0.4f)
                } else if (deltaM == 0 && deltaS > 4f) {
                    // pas de mouvement depuis un moment
                    computedSpeedKmh = 0f
                }
            }
            if (lastD == null || dist != lastD) {
                lastDistanceM = dist
                lastDistanceMs = now
            }
        }

        val speed = raw.speedKmh ?: computedSpeedKmh

        // Temps écoulé : valeur FTMS si présente, sinon chrono local depuis première donnée.
        val elapsedS = raw.elapsedS ?: run {
            if (raw.lastUpdateMs > 0L) {
                if (sessionStartMs == null) sessionStartMs = raw.lastUpdateMs
                ((now - (sessionStartMs ?: now)) / 1000L).toInt().coerceAtLeast(0)
            } else null
        }

        val avgSpeed = raw.avgSpeedKmh ?: run {
            val d = raw.distanceM
            val e = elapsedS
            if (d != null && e != null && e > 0) (d / e.toFloat()) * 3.6f else null
        }

        // Distance cible : valeur définie dans l'onglet Contrôles, sinon déduite
        // du temps cible et de la vitesse moyenne (mise à jour en continu).
        val effectiveTargetDistanceM = t.targetDistanceM ?: run {
            val timeS = t.targetTimeS
            val v = avgSpeed
            if (timeS != null && v != null && v > 0.5f) {
                (v * timeS / 3.6f).toInt().coerceAtLeast(0)
            } else null
        }

        // Temps restant calculé : priorité à la cible temps, sinon cible distance.
        val remainingS = when {
            t.targetTimeS != null && elapsedS != null -> (t.targetTimeS - elapsedS).coerceAtLeast(0)
            effectiveTargetDistanceM != null && raw.distanceM != null && speed != null && speed > 0.5f -> {
                val remainingM = (effectiveTargetDistanceM - raw.distanceM).coerceAtLeast(0)
                ((remainingM / 1000f) / speed * 3600f).toInt()
            }
            effectiveTargetDistanceM != null && raw.distanceM != null && avgSpeed != null && avgSpeed > 0.5f -> {
                val remainingM = (effectiveTargetDistanceM - raw.distanceM).coerceAtLeast(0)
                ((remainingM / 1000f) / avgSpeed * 3600f).toInt()
            }
            else -> raw.remainingS
        }

        _metrics.value = ComputedMetrics(
            speedKmh = speed,
            avgSpeedKmh = avgSpeed,
            cadenceRpm = raw.cadenceRpm,
            avgCadenceRpm = raw.avgCadenceRpm,
            distanceM = raw.distanceM,
            targetDistanceM = effectiveTargetDistanceM,
            powerW = raw.powerW,
            avgPowerW = avgPower,
            energyKcal = raw.energyKcal,
            heartRate = raw.heartRate,
            elapsedS = elapsedS,
            remainingS = remainingS,
            targetTimeS = t.targetTimeS,
            lastUpdateMs = raw.lastUpdateMs,
        )
    }

    fun hasPermissions(): Boolean = repository.hasPermissions()

    fun startScan() = repository.startScan()

    fun stopScan() = repository.stopScan()

    fun connect(device: DeviceInfo) = repository.connect(device)

    fun disconnect() = repository.disconnect()

    fun resetDistance() {
        repository.resetDistance()
        // réinitialise aussi la base de calcul de vitesse
        lastDistanceM = null
        lastDistanceMs = 0L
        computedSpeedKmh = null
    }

    fun resetSessionStats() {
        powerSum = 0
        powerCount = 0
        lastPowerSampleMs = 0L
        lastDistanceM = null
        lastDistanceMs = 0L
        computedSpeedKmh = null
        sessionStartMs = null
        repository.resetDistance()
        _metrics.value = ComputedMetrics()
    }

    fun setTargetDistanceKm(km: Float?) {
        val meters = km?.let { (it * 1000f).toInt() }
        _targets.value = _targets.value.copy(targetDistanceM = meters?.coerceAtLeast(0))
        recompute(repository.metrics.value, _targets.value)
    }

    fun setTargetTimeMinutes(minutes: Int?) {
        val seconds = minutes?.let { it * 60 }
        _targets.value = _targets.value.copy(targetTimeS = seconds?.coerceAtLeast(0))
        recompute(repository.metrics.value, _targets.value)
    }

    override fun onCleared() {
        repository.disconnect()
        super.onCleared()
    }
}
