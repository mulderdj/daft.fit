package fit.daft.app.shared

import fit.daft.domain.model.ActivityKind
import fit.daft.feature.settings.SettingsController
import fit.daft.feature.settings.ThresholdInput
import fit.daft.protocol.ShareEndpointRules
import kotlin.math.roundToInt

/** What the athlete trains for; kept under the web app's `sports` key. */
enum class SportsChoice(val id: String, val labelKey: String) {
    CYCLING("cycling", "settings.sports.cycling"),
    RUNNING("running", "settings.sports.running"),
    BOTH("both", "settings.sports.both"),
    ;

    companion object {
        const val KEY: String = "sports"
        fun of(id: String?): SportsChoice = entries.firstOrNull { it.id == id } ?: BOTH
    }
}

/** The setup's number fields as typed; blank = not known. */
data class SetupNumbers(
    val weight: String = "",
    val ftp: String = "",
    val pace: String = "",
    val hrCycling: String = "",
    val hrRunning: String = "",
) {
    fun weightKg(imperial: Boolean): Double? =
        weight.trim().replace(',', '.').toDoubleOrNull()?.let { if (imperial) it * KG_PER_LB else it }?.takeIf { it in 20.0..500.0 }

    fun ftpW(): Int? = ftp.trim().toIntOrNull()?.takeIf { it in 30..700 }

    fun paceSecPerKm(imperial: Boolean): Int? =
        ThresholdInput.parsePace(pace)?.let { if (imperial) (it * 1000 / M_PER_MILE).roundToInt() else it }?.takeIf { it in ThresholdInput.PACE_RANGE }

    companion object {
        const val KG_PER_LB: Double = 0.453592
        const val M_PER_MILE: Double = 1609.344
    }
}

/** Reads and writes the setup's answers in the settings the app already has; nothing is kept twice. */
internal class RiderSetup(private val rider: RiderScope) {
    var sports: SportsChoice
        get() = SportsChoice.of(rider.vault.getItem(SportsChoice.KEY))
        set(v) = rider.vault.setItem(SportsChoice.KEY, v.id)

    /** The activity the Ride page starts with; a rider who does both keeps the one they used last. */
    fun saveSports(v: SportsChoice) {
        sports = v
        if (v != SportsChoice.BOTH) rider.kvStore.putString(ACTIVITY_KIND_KV_KEY, ActivityKind.defaultForSportsChoice(v.id).wireName)
    }

    /** Only numbers the athlete gave themselves: the app's defaults stay out of the form. */
    suspend fun numbers(imperial: Boolean): SetupNumbers {
        val kv = rider.store
        return SetupNumbers(
            weight = kv.kvGet(SettingsController.WEIGHT_KV_KEY)?.toDoubleOrNull()?.let {
                (if (imperial) it / SetupNumbers.KG_PER_LB else it).roundToInt().toString()
            }.orEmpty(),
            ftp = kv.kvGet(SettingsController.FTP_KV_KEY)?.toDoubleOrNull()?.roundToInt()?.toString().orEmpty(),
            pace = ThresholdInput.formatPace(
                kv.kvGet(SettingsController.RUN_PACE_KV_KEY)?.toIntOrNull()?.let {
                    if (imperial) (it * SetupNumbers.M_PER_MILE / 1000).roundToInt() else it
                },
            ),
            hrCycling = kv.kvGet(SettingsController.LTHR_KV_KEY).orEmpty(),
            hrRunning = kv.kvGet(SettingsController.LTHR_RUNNING_KV_KEY).orEmpty(),
        )
    }

    /** Saves what differs from [before]; a blank field leaves the stored value alone, as on the web. */
    suspend fun saveNumbers(before: SetupNumbers, now: SetupNumbers, imperial: Boolean) {
        val kv = rider.store
        if (now.weight != before.weight) now.weightKg(imperial)?.let { kv.kvPut(SettingsController.WEIGHT_KV_KEY, it.roundToInt().toDouble().toString()) }
        if (now.ftp != before.ftp) now.ftpW()?.let { kv.kvPut(SettingsController.FTP_KV_KEY, it.toDouble().toString()) }
        if (now.pace != before.pace) now.paceSecPerKm(imperial)?.let { kv.kvPut(SettingsController.RUN_PACE_KV_KEY, it.toString()) }
        if (now.hrCycling != before.hrCycling) ThresholdInput.hr(now.hrCycling)?.let { kv.kvPut(SettingsController.LTHR_KV_KEY, it.toString()) }
        if (now.hrRunning != before.hrRunning) ThresholdInput.hr(now.hrRunning)?.let { kv.kvPut(SettingsController.LTHR_RUNNING_KV_KEY, it.toString()) }
    }

    fun savePrivacy(audience: String, trimM: Int, suggestedServers: Boolean) {
        rider.sharePosts.setSettings(rider.sharePosts.getSettings().copy(defaultAudience = audience, trimM = trimM))
        rider.refreshShareSettings()
        if (!suggestedServers) return
        val e = rider.sharing.getEndpoints()
        rider.sharing.setEndpoints(
            e.copy(
                relays = (e.relays + ShareEndpointRules.SUGGESTED_RELAYS).distinct(),
                blossom = (e.blossom + ShareEndpointRules.SUGGESTED_BLOSSOM).distinct(),
            ),
        )
    }

    fun hasSuggestedServers(): Boolean = rider.sharing.getEndpoints().let {
        it.relays.containsAll(ShareEndpointRules.SUGGESTED_RELAYS) && it.blossom.containsAll(ShareEndpointRules.SUGGESTED_BLOSSOM)
    }

    companion object {
        /** RideController's key for the last chosen activity. */
        const val ACTIVITY_KIND_KV_KEY: String = "activityKind"
    }
}
