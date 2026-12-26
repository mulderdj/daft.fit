package fit.daft.feature.settings

import fit.daft.connectors.IntervalsStatus

/** The connections without a key to paste: brands signed in to in the browser, and the phone's health store. */
interface BrandActions {
    /** What can be connected on this device, by its source name (`coros`, `healthconnect`). */
    val offered: List<String>
    fun titleOf(service: String): String
    fun status(service: String): IntervalsStatus

    /** Waits until the rider signed in, which can take minutes. A new one ends one that still waits. */
    suspend fun connect(service: String, clientId: String, clientSecret: String)
    fun cancelConnect()
    fun disconnect(service: String)

    /** The line that tells what came in. */
    suspend fun sync(service: String): String
}
