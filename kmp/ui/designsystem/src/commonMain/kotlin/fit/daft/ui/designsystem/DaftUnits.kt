package fit.daft.ui.designsystem

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The rider's units (Settings > Ride behaviour): what the live ride, the ride list, an activity's
 * figures, weight and equipment are shown in. Values are always kept in metric. Analysis and
 * progress charts stay metric, as in the web app.
 */
enum class DaftUnits(val distance: String, val speed: String, val pace: String, val weight: String, val height: String) {
    METRIC("km", "km/h", "/km", "kg", "m"),
    IMPERIAL("mi", "mph", "/mi", "lb", "ft"),
    ;

    private val imperial: Boolean get() = this == IMPERIAL

    fun ofMeters(m: Double): Double = m / if (imperial) M_PER_MILE else 1000.0
    fun ofKm(km: Double): Double = ofMeters(km * 1000.0)
    fun toKm(v: Double): Double = if (imperial) v * M_PER_MILE / 1000.0 else v
    fun ofMps(mps: Double): Double = ofMeters(mps * 3600.0)
    fun ofSecPerKm(s: Double): Double = if (imperial) s * M_PER_MILE / 1000.0 else s
    fun ofKg(kg: Double): Double = if (imperial) kg / KG_PER_LB else kg
    fun toKg(v: Double): Double = if (imperial) v * KG_PER_LB else v
    fun ofHeight(m: Double): Double = if (imperial) m / M_PER_FOOT else m

    companion object {
        const val M_PER_MILE: Double = 1609.344
        const val KG_PER_LB: Double = 0.45359237
        const val M_PER_FOOT: Double = 0.3048

        fun of(id: String?): DaftUnits = if (id == "imperial") IMPERIAL else METRIC
    }
}

/** "12 480": thousands apart, the same in every language. */
fun Int.grouped(): String = toString().let { t ->
    val digits = t.removePrefix("-")
    (if (t.length > digits.length) "-" else "") + digits.reversed().chunked(3).joinToString("\u00A0").reversed()
}

val LocalDaftUnits = staticCompositionLocalOf { DaftUnits.METRIC }
