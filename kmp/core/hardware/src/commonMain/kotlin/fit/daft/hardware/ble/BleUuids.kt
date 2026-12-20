package fit.daft.hardware.ble

/**
 * Pure-Kotlin port of `src/ble/uuids.js` and role scan filters from `src/ble/web-ble.js`.
 */
object BleUuids {
    const val BLE_BASE_SUFFIX: String = "-0000-1000-8000-00805f9b34fb"

    fun bleUuid(assigned: Int): String =
        assigned.toUInt().toString(16).padStart(8, '0').lowercase() + BLE_BASE_SUFFIX

    fun bleUuid(assigned: String): String {
        val clean = assigned.trim().lowercase().removePrefix("0x")
        return if ('-' in clean) clean else clean.padStart(8, '0') + BLE_BASE_SUFFIX
    }

    fun normalizeUuid(uuid: Int): String = bleUuid(uuid)
    fun normalizeUuid(uuid: String): String = bleUuid(uuid)

    object Services {
        val genericAccess: String = bleUuid(0x1800)
        val genericAttribute: String = bleUuid(0x1801)
        val deviceInformation: String = bleUuid(0x180a)
        val heartRate: String = bleUuid(0x180d)
        val battery: String = bleUuid(0x180f)
        val cyclingSpeedCadence: String = bleUuid(0x1816)
        val cyclingPower: String = bleUuid(0x1818)
        val runningSpeedCadence: String = bleUuid(0x1814)
        val userData: String = bleUuid(0x181c)
        val fitnessMachine: String = bleUuid(0x1826)
        const val fec: String = "6e40fec1-b5a3-f393-e0a9-e50e24dcca9e"
        const val smo2: String = "6404d801-4cb9-11e8-b566-0800200c9a66"
        const val coreTemp: String = "00002100-5b1e-4347-b07c-97b514dae121"
        const val openBikeControl: String = "d273f680-d548-419d-b9d1-fa0472345229"
    }

    object Characteristics {
        val deviceName: String = bleUuid(0x2a00)
        val batteryLevel: String = bleUuid(0x2a19)
        val modelNumber: String = bleUuid(0x2a24)
        val serialNumber: String = bleUuid(0x2a25)
        val firmwareRevision: String = bleUuid(0x2a26)
        val hardwareRevision: String = bleUuid(0x2a27)
        val manufacturerName: String = bleUuid(0x2a29)
        val heartRateMeasurement: String = bleUuid(0x2a37)
        val bodySensorLocation: String = bleUuid(0x2a38)
        val cscMeasurement: String = bleUuid(0x2a5b)
        val cscFeature: String = bleUuid(0x2a5c)
        val cyclingPowerMeasurement: String = bleUuid(0x2a63)
        val cyclingPowerFeature: String = bleUuid(0x2a65)
        val cyclingPowerControlPoint: String = bleUuid(0x2a66)
        val rscMeasurement: String = bleUuid(0x2a53)
        val rscFeature: String = bleUuid(0x2a54)
        val fitnessMachineFeature: String = bleUuid(0x2acc)
        val treadmillData: String = bleUuid(0x2acd)
        val indoorBikeData: String = bleUuid(0x2ad2)
        val supportedSpeedRange: String = bleUuid(0x2ad4)
        val supportedInclinationRange: String = bleUuid(0x2ad5)
        val supportedResistanceLevelRange: String = bleUuid(0x2ad6)
        val supportedPowerRange: String = bleUuid(0x2ad8)
        val fitnessMachineControlPoint: String = bleUuid(0x2ad9)
        val fitnessMachineStatus: String = bleUuid(0x2ada)
        const val fecNotify: String = "6e40fec2-b5a3-f393-e0a9-e50e24dcca9e"
        const val fecWrite: String = "6e40fec3-b5a3-f393-e0a9-e50e24dcca9e"
        const val smo2Measurement: String = "6404d804-4cb9-11e8-b566-0800200c9a66"
        const val coreTempMeasurement: String = "00002101-5b1e-4347-b07c-97b514dae121"
        const val openBikeControlButtonState: String = "d273f681-d548-419d-b9d1-fa0472345229"
        const val openBikeControlAppState: String = "d273f682-d548-419d-b9d1-fa0472345229"
    }

    val UUID_NAMES: Map<String, String> = mapOf(
        Services.genericAccess to "Generic Access",
        Services.genericAttribute to "Generic Attribute",
        Services.deviceInformation to "Device Information",
        Services.heartRate to "Heart Rate",
        Services.battery to "Battery Service",
        Services.cyclingSpeedCadence to "Cycling Speed and Cadence",
        Services.cyclingPower to "Cycling Power",
        Services.runningSpeedCadence to "Running Speed and Cadence",
        Services.userData to "User Data",
        Services.fitnessMachine to "Fitness Machine",
        Services.fec to "ANT+ FE-C over BLE",
        Services.smo2 to "Moxy Muscle Oxygen",
        Services.coreTemp to "CORE Body Temperature",
        Services.openBikeControl to "OpenBikeControl",
        Characteristics.deviceName to "Device Name",
        Characteristics.batteryLevel to "Battery Level",
        Characteristics.manufacturerName to "Manufacturer Name",
        Characteristics.modelNumber to "Model Number",
        Characteristics.firmwareRevision to "Firmware Revision",
        Characteristics.heartRateMeasurement to "Heart Rate Measurement",
        Characteristics.cscMeasurement to "CSC Measurement",
        Characteristics.cyclingPowerMeasurement to "Cycling Power Measurement",
        Characteristics.cyclingPowerControlPoint to "Cycling Power Control Point",
        Characteristics.fitnessMachineFeature to "Fitness Machine Feature",
        Characteristics.indoorBikeData to "Indoor Bike Data",
        Characteristics.treadmillData to "Treadmill Data",
        Characteristics.rscMeasurement to "RSC Measurement",
        Characteristics.supportedSpeedRange to "Supported Speed Range",
        Characteristics.supportedInclinationRange to "Supported Inclination Range",
        Characteristics.supportedResistanceLevelRange to "Supported Resistance Level Range",
        Characteristics.supportedPowerRange to "Supported Power Range",
        Characteristics.fitnessMachineControlPoint to "Fitness Machine Control Point",
        Characteristics.fitnessMachineStatus to "Fitness Machine Status",
        Characteristics.fecNotify to "FE-C Notify",
        Characteristics.fecWrite to "FE-C Write",
        Characteristics.smo2Measurement to "Moxy SmO2 Measurement",
        Characteristics.coreTempMeasurement to "CORE Temperature Measurement",
        Characteristics.openBikeControlButtonState to "OpenBikeControl Button State",
        Characteristics.openBikeControlAppState to "OpenBikeControl App State",
    )

    fun uuidToName(uuid: Int): String = UUID_NAMES[normalizeUuid(uuid)] ?: normalizeUuid(uuid)

    fun uuidToName(uuid: String?): String {
        if (uuid.isNullOrBlank()) return "Unknown"
        val key = normalizeUuid(uuid)
        return UUID_NAMES[key] ?: key
    }
}

data class BleRoleFilter(
    val requiredServices: List<String>,
    val optionalServices: List<String>,
)

object BleRoleFilters {
    private val commonOptional = listOf(
        BleUuids.Services.battery,
        BleUuids.Services.deviceInformation,
        BleUuids.Services.genericAccess,
    )

    private fun unique(vararg groups: List<String>): List<String> =
        groups.flatMap { it }.distinct()

    val controllable = BleRoleFilter(
        requiredServices = listOf(
            BleUuids.Services.fitnessMachine,
            BleUuids.Services.fec,
            BleUuids.Services.cyclingPower,
        ),
        optionalServices = unique(
            listOf(
                BleUuids.Services.fitnessMachine,
                BleUuids.Services.fec,
                BleUuids.Services.cyclingPower,
                BleUuids.Services.cyclingSpeedCadence,
                BleUuids.Services.runningSpeedCadence,
                BleUuids.Services.heartRate,
            ),
            commonOptional,
        ),
    )

    val powerMeter = BleRoleFilter(
        requiredServices = listOf(BleUuids.Services.cyclingPower),
        optionalServices = unique(
            listOf(BleUuids.Services.cyclingPower, BleUuids.Services.cyclingSpeedCadence),
            commonOptional,
        ),
    )

    val speedCadenceSensor = BleRoleFilter(
        requiredServices = listOf(BleUuids.Services.cyclingSpeedCadence),
        optionalServices = unique(listOf(BleUuids.Services.cyclingSpeedCadence), commonOptional),
    )

    val heartRateMonitor = BleRoleFilter(
        requiredServices = listOf(BleUuids.Services.heartRate),
        optionalServices = unique(listOf(BleUuids.Services.heartRate), commonOptional),
    )

    val footPod = BleRoleFilter(
        requiredServices = listOf(BleUuids.Services.runningSpeedCadence),
        optionalServices = unique(
            listOf(BleUuids.Services.runningSpeedCadence, BleUuids.Services.cyclingPower),
            commonOptional,
        ),
    )

    val smo2 = BleRoleFilter(
        requiredServices = listOf(BleUuids.Services.smo2),
        optionalServices = unique(listOf(BleUuids.Services.smo2), commonOptional),
    )

    val coreTemp = BleRoleFilter(
        requiredServices = listOf(BleUuids.Services.coreTemp),
        optionalServices = unique(
            listOf(BleUuids.Services.coreTemp, BleUuids.Services.heartRate),
            commonOptional,
        ),
    )

    val openBikeControl = BleRoleFilter(
        requiredServices = listOf(BleUuids.Services.openBikeControl),
        optionalServices = unique(listOf(BleUuids.Services.openBikeControl), commonOptional),
    )

    fun forRole(role: SensorRole): BleRoleFilter = when (role) {
        SensorRole.CONTROLLABLE -> controllable
        SensorRole.POWER_METER -> powerMeter
        SensorRole.SPEED_CADENCE_SENSOR -> speedCadenceSensor
        SensorRole.FOOT_POD -> footPod
        SensorRole.HEART_RATE_MONITOR -> heartRateMonitor
        SensorRole.SMO2 -> smo2
        SensorRole.CORE_TEMP -> coreTemp
        SensorRole.OPEN_BIKE_CONTROL -> openBikeControl
    }
}
