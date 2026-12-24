package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.model.Bike
import fit.daft.training.model.DefaultPeriod
import fit.daft.training.model.RideSummary
import fit.daft.training.model.Shoe
import fit.daft.training.model.Sports

/**
 * Pure-Kotlin port of `src/training/bikes.js` and `src/training/shoes.js`.
 */
object Gear {
    val BIKE_TYPES: List<String> = listOf("road", "gravel", "mtb", "indoor")
    const val BIKE_WARN_AT: Double = 0.9
    const val SHOE_RETIRE_METERS: Double = 700_000.0
    const val SHOE_WARN_AT: Double = 0.8
    private const val EVER: String = "0000-01-01"
    private const val MAX_KM: Double = 100_000.0
    private const val MAX_METERS: Double = 100_000_000.0
    private val DAY_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")

    data class BikeTotal(
        val bike: Bike,
        val km: Double,
        val hours: Double,
        val rides: Int,
        val sinceService: Double,
        val serviceKm: Double?,
        val share: Double?,
        val warning: String?,
    )

    data class ShoeTotal(
        val shoe: Shoe,
        val metres: Int,
        val runs: Int,
        val retireMeters: Double,
        val share: Double,
        val warning: String?,
    )

    fun dayBefore(day: String): String = LocalDates.addDays(day, -1)

    fun closed(defaults: List<DefaultPeriod>, today: String): List<DefaultPeriod> =
        defaults.mapNotNull { p ->
            if (p.to != null) {
                p
            } else {
                val to = dayBefore(today)
                if (to >= p.from) p.copy(to = to) else null
            }
        }

    /**
     * A default bike as the first KMP versions kept it: marked, but without the days it counted for,
     * and with a typed type. It gets its slot back and counts for every ride no other default covers.
     */
    fun healed(b: Bike): Bike {
        val type = b.type.trim().lowercase().let { if (it == "trainer") "indoor" else it }.takeIf { it in BIKE_TYPES } ?: "road"
        return if (b.isDefault && b.defaults.isEmpty()) b.copy(type = type, defaults = listOf(DefaultPeriod(EVER, null))) else b.copy(type = type)
    }

    fun healed(s: Shoe): Shoe = if (s.isDefault && s.defaults.isEmpty()) s.copy(defaults = listOf(DefaultPeriod(EVER, null))) else s

    /** Changed details; a bike moved to the other slot is no longer the default of its old one. */
    fun edited(before: Bike, after: Bike, today: String): Bike =
        if (after.isDefault && slotOf(before) != slotOf(after)) after.copy(isDefault = false, defaults = closed(after.defaults, today)) else after

    // --- Bikes --------------------------------------------------------------

    fun slotOf(b: Bike): String = if (b.type == "indoor") "indoor" else "outdoor"

    private fun km1(x: Double): Double = jsRoundDecimals(x, 1)

    fun bikeProblem(b: Bike, today: String? = null): String? {
        if (b.name.isBlank() || b.name.length > 100) return "bad name"
        if (!BIKE_TYPES.contains(b.type)) return "bad type"
        if (b.startDate != null && (!DAY_REGEX.matches(b.startDate) || (today != null && b.startDate > today))) return "bad start date"
        if (!b.initialKm.isFinite() || b.initialKm < 0.0 || b.initialKm > MAX_KM) return "bad start distance"
        if (b.serviceKm != null && (!b.serviceKm.isFinite() || b.serviceKm < 50.0 || b.serviceKm > 20_000.0)) return "bad service interval"
        if (b.servicedAt != null && b.servicedAt <= 0L) return "bad service time"
        if (b.retiredAt != null && !DAY_REGEX.matches(b.retiredAt)) return "bad retire day"
        if (b.addedAt != null && !DAY_REGEX.matches(b.addedAt)) return "bad day added"
        if (b.defaults.size > 100) return "bad default days"
        for (p in b.defaults) {
            if (!DAY_REGEX.matches(p.from) || (p.to != null && (!DAY_REGEX.matches(p.to) || p.to < p.from))) return "bad default days"
        }
        return null
    }

    fun newBike(
        id: String,
        name: String,
        type: String = "road",
        startDate: String? = null,
        initialKm: Double = 0.0,
        serviceKm: Double? = null,
        today: String,
    ): Bike = Bike(
        id = id,
        name = name.trim(),
        type = type,
        isDefault = false,
        startDate = startDate ?: today,
        initialKm = km1(initialKm),
        serviceKm = serviceKm,
        servicedAt = null,
        defaults = emptyList(),
        retiredAt = null,
        addedAt = today,
    )

    fun withDefaultBike(bikes: List<Bike>, id: String, today: String, olderRides: Boolean = false): List<Bike> {
        val me = bikes.firstOrNull { it.id == id } ?: return emptyList()
        val slot = slotOf(me)
        val out = ArrayList<Bike>()
        for (b in bikes) {
            if (slotOf(b) != slot) continue
            val open = b.defaults.firstOrNull { it.to == null && it.older != true }
            if (b.id == id) {
                val extra = if (olderRides && b.startDate != null && b.startDate < today) {
                    listOf(DefaultPeriod(b.startDate, dayBefore(today), older = true))
                } else {
                    emptyList()
                }
                if (open != null && b.isDefault && extra.isEmpty()) continue
                val keep = b.defaults.filter { it !== open }
                out.add(b.copy(isDefault = true, defaults = keep + extra + (open ?: DefaultPeriod(today, null))))
            } else if (open != null || b.isDefault) {
                out.add(b.copy(isDefault = false, defaults = closed(b.defaults, today)))
            }
        }
        return out
    }

    fun retiredBike(b: Bike, today: String): Bike =
        b.copy(isDefault = false, defaults = closed(b.defaults, today), retiredAt = today)

    fun defaultBikeOn(bikes: List<Bike>, day: String, slot: String): Bike? {
        var best: Bike? = null
        var from = ""
        var older = true
        for (b in bikes) {
            if (slotOf(b) != slot) continue
            for (p in b.defaults) {
                if (p.from > day || (p.to != null && day > p.to)) continue
                if (p.older == true && b.startDate != null && day < b.startDate) continue
                val o = p.older == true
                if ((older && !o) || (o == older && p.from >= from)) {
                    best = b
                    from = p.from
                    older = o
                }
            }
        }
        return best
    }

    fun bikeOf(ride: RideSummary, bikes: List<Bike>, chosen: Map<String, String> = emptyMap()): Bike? {
        for (id in listOf(ride.id) + ride.mergedIds) {
            val c = chosen[id] ?: continue
            if (c == "none") return null
            return bikes.firstOrNull { it.id == c }
        }
        if (ride.day.isEmpty()) return null
        val slot = if (Sports.isIndoor(ride)) "indoor" else "outdoor"
        val b = defaultBikeOn(bikes, ride.day, slot)
        return if (b != null && (b.startDate == null || ride.day >= b.startDate)) b else null
    }

    fun bikeTotals(bikes: List<Bike>, rides: List<RideSummary>, chosen: Map<String, String> = emptyMap()): List<BikeTotal> {
        class Acc(var km: Double = 0.0, var sec: Double = 0.0, var rides: Int = 0, var since: Double = 0.0)
        val sum = bikes.associate { it.id to Acc() }
        for (r in rides) {
            if (r.hidden || Sports.familyOf(r) != "cycling") continue
            val b = bikeOf(r, bikes, chosen) ?: continue
            val t = sum[b.id] ?: continue
            val km = if (r.distance != null && r.distance > 0.0) r.distance / 1000.0 else 0.0
            val sec = when {
                r.movingTime != null && r.movingTime > 0.0 -> r.movingTime
                r.duration > 0.0 -> r.duration
                else -> 0.0
            }
            t.km += km
            t.sec += sec
            t.rides += 1
            if (b.servicedAt == null || r.start > b.servicedAt) t.since += km
        }
        return bikes.map { b ->
            val t = sum[b.id] ?: Acc()
            val sinceService = km1(t.since + if (b.servicedAt != null) 0.0 else b.initialKm)
            val interval = b.serviceKm?.takeIf { it > 0.0 }
            val share = interval?.let { sinceService / it }
            val warning = when {
                b.retiredAt != null || share == null -> null
                share >= 1.0 -> "service"
                share >= BIKE_WARN_AT -> "serviceSoon"
                else -> null
            }
            BikeTotal(
                bike = b,
                km = km1(b.initialKm + t.km),
                hours = jsRoundDecimals(t.sec / 3600.0, 1),
                rides = t.rides,
                sinceService = sinceService,
                serviceKm = interval,
                share = share,
                warning = warning,
            )
        }
    }

    // --- Shoes --------------------------------------------------------------

    fun shoeProblem(s: Shoe): String? {
        if (s.name.isBlank() || s.name.length > 100) return "bad name"
        if (s.brand != null && s.brand.length > 100) return "bad brand"
        if (!s.startMeters.isFinite() || s.startMeters < 0.0 || s.startMeters > MAX_METERS) return "bad start distance"
        if (!s.retireMeters.isFinite() || s.retireMeters < 1000.0 || s.retireMeters > MAX_METERS) return "bad retire distance"
        if (s.retiredAt != null && !DAY_REGEX.matches(s.retiredAt)) return "bad retire day"
        if (s.addedAt != null && !DAY_REGEX.matches(s.addedAt)) return "bad day added"
        if (s.defaults.size > 100) return "bad default days"
        for (p in s.defaults) {
            if (!DAY_REGEX.matches(p.from) || (p.to != null && (!DAY_REGEX.matches(p.to) || p.to < p.from))) return "bad default days"
        }
        return null
    }

    fun newShoe(
        id: String,
        name: String,
        brand: String? = null,
        startMeters: Double = 0.0,
        retireMeters: Double = SHOE_RETIRE_METERS,
        isDefault: Boolean = false,
        olderRuns: Boolean = false,
        today: String,
    ): Shoe = Shoe(
        id = id,
        name = name.trim(),
        brand = brand?.trim()?.takeIf { it.isNotEmpty() },
        startMeters = startMeters,
        retireMeters = retireMeters,
        isDefault = isDefault,
        defaults = if (isDefault) listOf(DefaultPeriod(if (olderRuns) EVER else today, null)) else emptyList(),
        retiredAt = null,
        addedAt = today,
    )

    fun withDefaultShoe(shoes: List<Shoe>, id: String?, today: String): List<Shoe> {
        val out = ArrayList<Shoe>()
        for (s in shoes) {
            val open = s.defaults.firstOrNull { it.to == null }
            if (s.id == id) {
                if (open != null && s.isDefault) continue
                out.add(s.copy(isDefault = true, defaults = s.defaults + DefaultPeriod(today, null)))
            } else if (open != null || s.isDefault) {
                out.add(s.copy(isDefault = false, defaults = closed(s.defaults, today)))
            }
        }
        return out
    }

    fun retiredShoe(s: Shoe, today: String): Shoe =
        s.copy(isDefault = false, defaults = closed(s.defaults, today), retiredAt = today)

    fun defaultShoeOn(shoes: List<Shoe>, day: String): Shoe? {
        var best: Shoe? = null
        var from = ""
        for (s in shoes) {
            for (p in s.defaults) {
                if (p.from <= day && (p.to == null || day <= p.to) && p.from >= from) {
                    best = s
                    from = p.from
                }
            }
        }
        return best
    }

    fun shoeOf(run: RideSummary, shoes: List<Shoe>, chosen: Map<String, String> = emptyMap()): Shoe? {
        for (id in listOf(run.id) + run.mergedIds) {
            val c = chosen[id] ?: continue
            if (c == "none") return null
            return shoes.firstOrNull { it.id == c }
        }
        return if (run.day.isNotEmpty()) defaultShoeOn(shoes, run.day) else null
    }

    fun shoeTotals(shoes: List<Shoe>, runs: List<RideSummary>, chosen: Map<String, String> = emptyMap()): List<ShoeTotal> {
        class Acc(var metres: Double = 0.0, var runs: Int = 0)
        val sum = shoes.associate { it.id to Acc() }
        for (r in runs) {
            if (r.hidden || !RunAnalysis.isRunSport(r.sport)) continue
            val s = shoeOf(r, shoes, chosen) ?: continue
            val t = sum[s.id] ?: continue
            t.metres += if (r.distance != null && r.distance > 0.0) r.distance else 0.0
            t.runs += 1
        }
        return shoes.map { s ->
            val t = sum[s.id] ?: Acc()
            val metres = jsRoundInt(s.startMeters + t.metres)
            val limit = if (s.retireMeters > 0.0) s.retireMeters else SHOE_RETIRE_METERS
            val share = metres / limit
            val warning = when {
                s.retiredAt != null -> null
                share >= 1.0 -> "retire"
                share >= SHOE_WARN_AT -> "near"
                else -> null
            }
            ShoeTotal(s, metres, t.runs, limit, share, warning)
        }
    }
}
