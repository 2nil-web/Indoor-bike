package com.example.toputuredashboard

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult as BleScanResult
import android.bluetooth.le.ScanSettings
import android.bluetooth.le.BluetoothLeScanner
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** Valeurs mesurées par le vélo, mises à jour en temps réel. */
data class BikeMetrics(
    val speedKmh: Float? = null,
    val avgSpeedKmh: Float? = null,
    val cadenceRpm: Float? = null,
    val avgCadenceRpm: Float? = null,
    val distanceM: Int? = null,
    val powerW: Int? = null,
    val avgPowerW: Int? = null,
    val energyKcal: Int? = null,
    val heartRate: Int? = null,
    val elapsedS: Int? = null,
    val remainingS: Int? = null,
    val lastUpdateMs: Long = 0L,
    // offset appliqué lors d'une remise à zéro manuelle de la distance
    val distanceOffsetM: Int = 0,
)

data class DeviceInfo(
    val address: String,
    val name: String,
    val rssi: Int,
    val ftms: Boolean,
)

sealed interface BtState {
    data object Idle : BtState
    data object Scanning : BtState
    data class Connecting(val name: String) : BtState
    data class Connected(val name: String) : BtState
    data class Error(val message: String) : BtState
}

/** Connexion BLE et décodage des profils fitness standards (FTMS, HR, Power, CSC). */
class BikeBleRepository(private val context: Context) {

    companion object {
        private val UUID_FTMS = UUID.fromString("00001826-0000-1000-8000-00805f9b34fb")
        private val UUID_INDOOR_BIKE_DATA = UUID.fromString("00002ad2-0000-1000-8000-00805f9b34fb")
        private val UUID_FITNESS_MACHINE_FEATURE = UUID.fromString("00002acc-0000-1000-8000-00805f9b34fb")
        private val UUID_HEART_RATE = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        private val UUID_HEART_RATE_MEASUREMENT = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        private val UUID_CYCLING_POWER = UUID.fromString("00001818-0000-1000-8000-00805f9b34fb")
        private val UUID_POWER_MEASUREMENT = UUID.fromString("00002a63-0000-1000-8000-00805f9b34fb")
        private val UUID_CSC = UUID.fromString("00001816-0000-1000-8000-00805f9b34fb")
        private val UUID_CSC_MEASUREMENT = UUID.fromString("00002a5b-0000-1000-8000-00805f9b34fb")
        private val UUID_CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = manager.adapter

    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var currentDeviceName: String = ""

    private val _state = MutableStateFlow<BtState>(BtState.Idle)
    val state: StateFlow<BtState> = _state.asStateFlow()

    private val _devices = MutableStateFlow<List<DeviceInfo>>(emptyList())
    val devices: StateFlow<List<DeviceInfo>> = _devices.asStateFlow()

    private val _metrics = MutableStateFlow(BikeMetrics())
    val metrics: StateFlow<BikeMetrics> = _metrics.asStateFlow()

    fun hasPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun startScan() {
        if (!hasPermissions()) {
            _state.value = BtState.Error("Permissions Bluetooth non accordées")
            return
        }
        val btAdapter = adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            _state.value = BtState.Error("Bluetooth désactivé")
            return
        }
        stopScan()
        _devices.value = emptyList()
        _state.value = BtState.Scanning
        val leScanner = btAdapter.bluetoothLeScanner ?: run {
            _state.value = BtState.Error("Scanner BLE indisponible")
            return
        }
        scanner = leScanner
        // Filtre vide : on affiche tous les appareils BLE, y compris ceux dont le
        // service FTMS n'est annoncé qu'après connexion (cas de certains vélos).
        val filters = listOf(ScanFilter.Builder().build())
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        leScanner.startScan(filters, settings, scanCallback)
    }

    fun stopScan() {
        if (!hasPermissions()) return
        scanner?.stopScan(scanCallback)
        scanner = null
        if (_state.value is BtState.Scanning) _state.value = BtState.Idle
    }

    fun connect(device: DeviceInfo) {
        if (!hasPermissions()) {
            _state.value = BtState.Error("Permissions Bluetooth non accordées")
            return
        }
        stopScan()
        disconnect()
        _metrics.value = BikeMetrics()
        currentDeviceName = device.name.ifBlank { device.address }
        _state.value = BtState.Connecting(currentDeviceName)
        val remoteDevice: BluetoothDevice = adapter?.getRemoteDevice(device.address)
            ?: run {
                _state.value = BtState.Error("Bluetooth indisponible")
                return
            }
        gatt = remoteDevice.connectGatt(context, false, gattCallback)
    }

    fun disconnect() {
        gatt?.let {
            try {
                it.disconnect()
                it.close()
            } catch (_: SecurityException) {
            }
        }
        gatt = null
        if (_state.value !is BtState.Scanning) _state.value = BtState.Idle
    }

    fun resetDistance() {
        val current = _metrics.value
        val rawDistance = (current.distanceM ?: 0) + current.distanceOffsetM
        _metrics.value = current.copy(distanceM = 0, distanceOffsetM = rawDistance)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: BleScanResult) {
            if (!hasPermissions()) return
            val record = result.scanRecord
            val name = record?.deviceName?.takeIf { it.isNotBlank() }
                ?: result.device.name?.takeIf { it.isNotBlank() }
                ?: "Appareil BLE"
            val uuids = record?.serviceUuids?.map { it.uuid } ?: emptyList()
            val info = DeviceInfo(
                address = result.device.address,
                name = name,
                rssi = result.rssi,
                ftms = uuids.contains(UUID_FTMS),
            )
            val current = _devices.value.toMutableList()
            val index = current.indexOfFirst { it.address == info.address }
            if (index >= 0) {
                if (info.rssi >= current[index].rssi || info.name != "Appareil BLE") current[index] = info
            } else {
                current.add(info)
            }
            _devices.value = current.sortedByDescending { it.rssi }
        }

        override fun onScanFailed(errorCode: Int) {
            _state.value = BtState.Error("Échec du scan BLE ($errorCode)")
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _state.value = BtState.Error("Erreur de connexion ($status)")
                disconnect()
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                _state.value = BtState.Connecting(currentDeviceName)
                gatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                _state.value = BtState.Idle
                this@BikeBleRepository.gatt = null
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _state.value = BtState.Error("Échec découverte services ($status)")
                return
            }
            var subscribed = 0
            gatt.services?.forEach { service ->
                when (service.uuid) {
                    UUID_FTMS -> service.getCharacteristic(UUID_INDOOR_BIKE_DATA)?.let {
                        enableNotifications(gatt, it); subscribed++
                    }
                    UUID_HEART_RATE -> service.getCharacteristic(UUID_HEART_RATE_MEASUREMENT)?.let {
                        enableNotifications(gatt, it); subscribed++
                    }
                    UUID_CYCLING_POWER -> service.getCharacteristic(UUID_POWER_MEASUREMENT)?.let {
                        enableNotifications(gatt, it); subscribed++
                    }
                    UUID_CSC -> service.getCharacteristic(UUID_CSC_MEASUREMENT)?.let {
                        enableNotifications(gatt, it); subscribed++
                    }
                }
            }
            _state.value = if (subscribed > 0) {
                BtState.Connected(currentDeviceName)
            } else {
                BtState.Error("Connecté mais aucun service fitness trouvé (profil propriétaire ?)")
            }
        }

        @Deprecated("Uses deprecated API for compatibility with older Android versions")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val value = characteristic.value ?: return
            val update = when (characteristic.uuid) {
                UUID_INDOOR_BIKE_DATA -> parseIndoorBike(value)
                UUID_HEART_RATE_MEASUREMENT -> parseHeartRate(value)
                UUID_POWER_MEASUREMENT -> parseCyclingPower(value)
                else -> null
            }
            if (update != null) {
                _metrics.value = _metrics.value.copy(lastUpdateMs = System.currentTimeMillis()).merge(update)
            }
        }
    }

    private fun enableNotifications(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        val ok = gatt.setCharacteristicNotification(characteristic, true)
        if (!ok) return
        val descriptor = characteristic.getDescriptor(UUID_CCCD) ?: return
        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        gatt.writeDescriptor(descriptor)
    }

    private fun BluetoothGattCharacteristic.u16At(offset: Int): Int {
        return (getValueAt(offset).toInt() and 0xFF) or ((getValueAt(offset + 1).toInt() and 0xFF) shl 8)
    }

    private fun BluetoothGattCharacteristic.getValueAt(offset: Int): Byte = value!![offset]

    /**
     * FTMS – Indoor Bike Data (0x2AD2).
     * Spécification Bluetooth SIG : bit 0 à 1 => la vitesse instantanée N'EST PAS présente
     * (champ obligatoire sauf ce bit). Les autres champs suivent dans l'ordre des bits.
     */
    private fun parseIndoorBike(data: ByteArray): BikeMetrics {
        if (data.size < 2) return BikeMetrics()
        var offset = 0
        fun has(n: Int): Boolean = offset + n <= data.size
        fun u8(): Int {
            val v = data[offset].toInt() and 0xFF
            offset += 1
            return v
        }
        fun u16(): Int {
            val v = (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
            offset += 2
            return v
        }
        fun s16(): Int {
            val v = u16()
            return if (v >= 0x8000) v - 0x10000 else v
        }
        fun u24(): Int {
            val v = (data[offset].toInt() and 0xFF) or
                ((data[offset + 1].toInt() and 0xFF) shl 8) or
                ((data[offset + 2].toInt() and 0xFF) shl 16)
            offset += 3
            return v
        }

        val flags = u16()
        var m = BikeMetrics()
        try {
            // bit 0 : "More Data" = 1 => vitesse instantanée ABSENTE. Si 0 => présente (0.01 km/h).
            val speedPresent = (flags and 0x0001) == 0
            if (speedPresent && has(2)) m = m.copy(speedKmh = u16() / 100f)

            if (flags and 0x0002 != 0 && has(2)) m = m.copy(avgSpeedKmh = u16() / 100f)
            if (flags and 0x0004 != 0 && has(2)) m = m.copy(cadenceRpm = u16() / 2f)
            if (flags and 0x0008 != 0 && has(2)) m = m.copy(avgCadenceRpm = u16() / 2f)
            if (flags and 0x0010 != 0 && has(3)) {
                val rawDistance = u24()
                val offsetM = _metrics.value.distanceOffsetM
                m = m.copy(distanceM = (rawDistance - offsetM).coerceAtLeast(0))
            }
            // bit 5 : Resistance Level, non affiché (champ toujours consommé pour garder l'alignement).
            if (flags and 0x0020 != 0 && has(2)) s16()
            if (flags and 0x0040 != 0 && has(2)) m = m.copy(powerW = s16())
            if (flags and 0x0080 != 0 && has(2)) m = m.copy(avgPowerW = s16())
            if (flags and 0x0100 != 0 && has(5)) {
                // Expended Energy: total(uint16) + per hour(uint16) + per minute(uint8)
                m = m.copy(energyKcal = u16())
                u16(); u8()
            }
            if (flags and 0x0200 != 0 && has(1)) m = m.copy(heartRate = u8())
            // bit 10 : MET, non affiché (champ consommé pour garder l'alignement).
            if (flags and 0x0400 != 0 && has(1)) u8()
            if (flags and 0x0800 != 0 && has(2)) m = m.copy(elapsedS = u16())
            if (flags and 0x1000 != 0 && has(2)) m = m.copy(remainingS = u16())
        } catch (_: IndexOutOfBoundsException) {
            // Trame tronquée : on garde ce qui a pu être lu.
        }
        return m
    }

    /** Heart Rate Measurement (0x2A37). */
    private fun parseHeartRate(data: ByteArray): BikeMetrics {
        if (data.isEmpty()) return BikeMetrics()
        val flags = data[0].toInt() and 0xFF
        var offset = 1
        val hr = if (flags and 0x01 != 0) {
            if (data.size < 3) return BikeMetrics()
            val v = data[1].toInt() and 0xFF or ((data[2].toInt() and 0xFF) shl 8)
            offset = 3
            v
        } else {
            if (data.size < 2) return BikeMetrics()
            offset = 2
            data[1].toInt() and 0xFF
        }
        val kcal = if (flags and 0x08 != 0 && offset + 2 <= data.size) {
            val v = (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
            offset += 2
            v
        } else null
        return BikeMetrics(heartRate = hr, energyKcal = kcal)
    }

    /** Cycling Power Measurement (0x2A63). */
    private fun parseCyclingPower(data: ByteArray): BikeMetrics {
        if (data.size < 4) return BikeMetrics()
        val flags = (data[0].toInt() and 0xFF) or ((data[1].toInt() and 0xFF) shl 8)
        val offset = 2
        val raw = (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
        val power = if (raw >= 0x8000) raw - 0x10000 else raw
        return BikeMetrics(powerW = power)
    }

    private fun BikeMetrics.merge(other: BikeMetrics): BikeMetrics = copy(
        speedKmh = other.speedKmh ?: speedKmh,
        avgSpeedKmh = other.avgSpeedKmh ?: avgSpeedKmh,
        cadenceRpm = other.cadenceRpm ?: cadenceRpm,
        avgCadenceRpm = other.avgCadenceRpm ?: avgCadenceRpm,
        distanceM = other.distanceM ?: distanceM,
        powerW = other.powerW ?: powerW,
        avgPowerW = other.avgPowerW ?: avgPowerW,
        energyKcal = other.energyKcal ?: energyKcal,
        heartRate = other.heartRate ?: heartRate,
        elapsedS = other.elapsedS ?: elapsedS,
        remainingS = other.remainingS ?: remainingS,
        lastUpdateMs = other.lastUpdateMs.takeIf { it != 0L } ?: lastUpdateMs,
    )
}
