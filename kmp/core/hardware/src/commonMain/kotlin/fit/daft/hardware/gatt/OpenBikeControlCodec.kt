package fit.daft.hardware.gatt

import fit.daft.hardware.ble.BleBytes
import fit.daft.hardware.ble.ControlMode

/**
 * Pure-Kotlin port of `src/ble/obc/controls.js` (OpenBikeControl).
 */
object OpenBikeControlCodec {
    const val OBC_MESSAGE_BUTTON_STATE = 0x01

    val OBC_BUTTON_ACTIONS: Map<Int, String> = mapOf(
        0x01 to "shiftUp",
        0x02 to "shiftDown",
        0x03 to "gearSet",
        0x04 to "chainringSet",
        0x05 to "cassetteSet",
        0x10 to "up",
        0x11 to "down",
        0x12 to "left",
        0x13 to "right",
        0x14 to "select",
        0x15 to "back",
        0x16 to "menu",
        0x30 to "increaseDifficulty",
        0x31 to "decreaseDifficulty",
        0x32 to "skipInterval",
        0x33 to "pause",
        0x34 to "resume",
        0x35 to "lap",
        0x36 to "previousInterval",
        0x37 to "uTurn",
        0x38 to "changeMode",
        0x39 to "takeBreak",
    )

    private val ANALOG_SET_ACTIONS = setOf("gearSet", "chainringSet", "cassetteSet")

    data class ObcButtonMessage(
        val id: Int,
        val action: String,
        val state: String,
        val value: Int? = null,
    )

    fun decodeOpenBikeControlButtonState(raw: ByteArray): List<ObcButtonMessage> {
        if (raw.size < 3) return emptyList()
        if (BleBytes.u8(raw, 0) != OBC_MESSAGE_BUTTON_STATE) return emptyList()
        val out = ArrayList<ObcButtonMessage>()
        var offset = 1
        while (offset + 1 < raw.size) {
            val id = BleBytes.u8(raw, offset)
            val stateByte = BleBytes.u8(raw, offset + 1)
            val action = OBC_BUTTON_ACTIONS[id] ?: "button_$id"
            if (action in ANALOG_SET_ACTIONS) {
                when (stateByte) {
                    0x00 -> out.add(ObcButtonMessage(id, action, "released"))
                    0x01 -> out.add(ObcButtonMessage(id, action, "noop"))
                    else -> out.add(ObcButtonMessage(id, action, "value", value = stateByte - 1))
                }
            } else {
                out.add(
                    ObcButtonMessage(
                        id = id,
                        action = action,
                        state = if (stateByte == 0x00) "released" else "pressed",
                        value = if (stateByte >= 0x02) stateByte else null,
                    ),
                )
            }
            offset += 2
        }
        return out
    }

    fun nextControlMode(currentMode: ControlMode): ControlMode = when (currentMode) {
        ControlMode.ERG -> ControlMode.RESISTANCE
        ControlMode.RESISTANCE -> ControlMode.SIM
        ControlMode.SIM -> ControlMode.ERG
    }
}

sealed class ObcRideAction {
    data object PowerTargetInc : ObcRideAction()
    data object PowerTargetDec : ObcRideAction()
    data object ResistanceTargetInc : ObcRideAction()
    data object ResistanceTargetDec : ObcRideAction()
    data object SlopeTargetInc : ObcRideAction()
    data object SlopeTargetDec : ObcRideAction()
    data object WatchLap : ObcRideAction()
    data object WatchBack : ObcRideAction()
    data object WatchPause : ObcRideAction()
    data object WatchResume : ObcRideAction()
    data object WatchStart : ObcRideAction()
    data object WorkoutStart : ObcRideAction()
    data class SetMode(val mode: ControlMode) : ObcRideAction()
}

class OpenBikeControlController(
    var mode: ControlMode = ControlMode.ERG,
    var watchStatus: String = "stopped",
) {
    private fun stepActions(direction: Int): List<ObcRideAction> = when (mode) {
        ControlMode.RESISTANCE -> listOf(if (direction > 0) ObcRideAction.ResistanceTargetInc else ObcRideAction.ResistanceTargetDec)
        ControlMode.SIM -> listOf(if (direction > 0) ObcRideAction.SlopeTargetInc else ObcRideAction.SlopeTargetDec)
        ControlMode.ERG -> listOf(if (direction > 0) ObcRideAction.PowerTargetInc else ObcRideAction.PowerTargetDec)
    }

    fun handle(message: OpenBikeControlCodec.ObcButtonMessage): List<ObcRideAction> {
        if (message.state != "pressed") return emptyList()
        return when (message.action) {
            "increaseDifficulty", "up" -> stepActions(1)
            "decreaseDifficulty", "down" -> stepActions(-1)
            "lap", "skipInterval" -> listOf(ObcRideAction.WatchLap)
            "previousInterval", "back" -> listOf(ObcRideAction.WatchBack)
            "pause", "takeBreak" -> listOf(ObcRideAction.WatchPause)
            "resume" -> if (watchStatus == "stopped") {
                listOf(ObcRideAction.WatchStart, ObcRideAction.WorkoutStart)
            } else {
                listOf(ObcRideAction.WatchResume)
            }
            "start" -> listOf(ObcRideAction.WatchStart, ObcRideAction.WorkoutStart)
            "select" -> when (watchStatus) {
                "stopped" -> listOf(ObcRideAction.WatchStart, ObcRideAction.WorkoutStart)
                "paused" -> listOf(ObcRideAction.WatchResume)
                else -> listOf(ObcRideAction.WatchPause)
            }
            "changeMode" -> listOf(ObcRideAction.SetMode(OpenBikeControlCodec.nextControlMode(mode)))
            else -> emptyList()
        }
    }

    fun handleRaw(raw: ByteArray): List<ObcRideAction> =
        OpenBikeControlCodec.decodeOpenBikeControlButtonState(raw).flatMap(::handle)
}
