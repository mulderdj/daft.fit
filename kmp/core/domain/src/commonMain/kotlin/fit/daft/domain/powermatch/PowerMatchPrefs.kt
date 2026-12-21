package fit.daft.domain.powermatch

/**
 * Persisted PowerMatch preference. Ride, Devices and Settings all read and write this one kv key,
 * so a toggle on any screen is the one the ride uses. Off by default, as in the web app.
 */
object PowerMatchPrefs {
    const val KV_KEY: String = "daft.ride.powerMatch.enabled"
    const val DEFAULT_ENABLED: Boolean = false
}
