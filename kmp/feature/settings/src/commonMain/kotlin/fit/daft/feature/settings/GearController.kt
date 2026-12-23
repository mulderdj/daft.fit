package fit.daft.feature.settings

import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.training.history.Gear
import fit.daft.training.history.KeyValueStore
import fit.daft.training.history.Merge
import fit.daft.training.model.Bike
import fit.daft.training.model.Shoe
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive

/** A service that was just logged, and what it replaced, for Undo. */
data class ServiceLogged(val bikeId: String, val before: Long?)

data class GearUiState(
    val today: String = "",
    val bikes: List<Gear.BikeTotal> = emptyList(),
    val shoes: List<Gear.ShoeTotal> = emptyList(),
    val serviceLogged: ServiceLogged? = null,
    /** The bike picked for the next ride: an id, `none`, or null for the default. */
    val nextBike: String? = null,
)

/** What the rider typed about a bike, in km. */
data class BikeFields(val name: String, val type: String, val startDate: String, val initialKm: Double, val serviceKm: Double?)

/** What the rider typed about shoes, in metres. */
data class ShoeFields(val name: String, val brand: String?, val startMeters: Double, val retireMeters: Double)

/**
 * The rider's bikes and shoes with their distance (`src/training/history.js`, bikes and shoes): add, edit,
 * default, service, retire, and the bike picked for the next ride.
 */
class GearController(
    private val repo: RoomTrainingHistoryRepository,
    private val kv: KeyValueStore,
    private val today: () -> String,
    private val nowMs: () -> Long,
    /** Bikes or shoes changed: rides elsewhere show other gear now. */
    private val onChanged: suspend () -> Unit = {},
) {
    private val _state = MutableStateFlow(GearUiState())
    val state: StateFlow<GearUiState> = _state.asStateFlow()
    private val changes = Mutex()

    suspend fun load() {
        val ignored = repo.ignoredExternalIds()
        val hidden = repo.hiddenRideIds()
        val rides = Merge.mergeRides(repo.ownSummaries(), repo.externalRides().filterNot { it.id in ignored }).filterNot { it.id in hidden }
        val bikes = Gear.bikeTotals(repo.bikes(), rides, repo.chosenGear(RoomTrainingHistoryRepository.BIKE))
        val shoes = Gear.shoeTotals(repo.shoes(), rides, repo.chosenGear(RoomTrainingHistoryRepository.SHOE))
        _state.update { it.copy(today = today(), bikes = bikes, shoes = shoes, nextBike = pickedBike(bikes.map { b -> b.bike })) }
    }

    // --- Bikes --------------------------------------------------------------

    suspend fun addBike(f: BikeFields, isDefault: Boolean, olderRides: Boolean) = changeBikes { all ->
        val bike = Gear.newBike("bike_${nowMs()}_${all.size + 1}", f.name, f.type, f.startDate, f.initialKm, f.serviceKm, today())
        val changed = if (isDefault) Gear.withDefaultBike(listOf(bike) + all, bike.id, today(), olderRides) else emptyList()
        if (changed.any { it.id == bike.id }) changed else changed + bike
    }

    suspend fun editBike(id: String, f: BikeFields) = changeBikes { all ->
        val b = all.first { it.id == id }
        val next = b.copy(name = f.name.trim(), type = f.type, startDate = f.startDate, initialKm = f.initialKm, serviceKm = f.serviceKm)
        listOf(Gear.edited(b, next, today()))
    }

    suspend fun makeDefaultBike(id: String) = changeBikes { Gear.withDefaultBike(it, id, today()) }

    suspend fun retireBike(id: String) {
        changeBikes { all -> all.filter { it.id == id && it.retiredAt == null }.map { Gear.retiredBike(it, today()) } }
        if (kv.getString(NEXT_BIKE_KEY) == id) pickNextBike(null)
    }

    suspend fun logService(id: String) {
        val before = _state.value.bikes.firstOrNull { it.bike.id == id }?.bike ?: return
        changeBikes { all -> all.filter { it.id == id }.map { it.copy(servicedAt = nowMs()) } }
        _state.update { it.copy(serviceLogged = ServiceLogged(id, before.servicedAt)) }
    }

    suspend fun undoService() {
        val logged = _state.value.serviceLogged ?: return
        _state.update { it.copy(serviceLogged = null) }
        changeBikes { all -> all.filter { it.id == logged.bikeId }.map { it.copy(servicedAt = logged.before) } }
    }

    fun dismissServiceLogged() = _state.update { it.copy(serviceLogged = null) }

    private suspend fun changeBikes(change: (List<Bike>) -> List<Bike>) = changes.withLock {
        change(repo.bikes()).forEach { repo.saveBike(it.copy(updatedAt = nowMs())) }
        load()
        onChanged()
    }

    // --- Shoes --------------------------------------------------------------

    suspend fun addShoe(f: ShoeFields, isDefault: Boolean, olderRuns: Boolean) = changeShoes { all ->
        val shoe = Gear.newShoe("shoe_${nowMs()}_${all.size + 1}", f.name, f.brand, f.startMeters, f.retireMeters, isDefault, olderRuns, today())
        (if (isDefault) Gear.withDefaultShoe(all, null, today()) else emptyList()) + shoe
    }

    suspend fun editShoe(id: String, f: ShoeFields) = changeShoes { all ->
        all.filter { it.id == id }.map {
            it.copy(name = f.name.trim(), brand = f.brand?.trim()?.ifEmpty { null }, startMeters = f.startMeters, retireMeters = f.retireMeters)
        }
    }

    suspend fun makeDefaultShoe(id: String) = changeShoes { Gear.withDefaultShoe(it, id, today()) }

    suspend fun retireShoe(id: String) = changeShoes { all ->
        all.filter { it.id == id && it.retiredAt == null }.map { Gear.retiredShoe(it, today()) }
    }

    private suspend fun changeShoes(change: (List<Shoe>) -> List<Shoe>) = changes.withLock {
        change(repo.shoes()).forEach { repo.saveShoe(it.copy(updatedAt = nowMs())) }
        load()
        onChanged()
    }

    // --- The next ride ------------------------------------------------------

    fun pickNextBike(id: String?) {
        kv.putString(NEXT_BIKE_KEY, id.orEmpty())
        _state.update { it.copy(nextBike = id) }
    }

    /** Gives a finished ride the bike picked before it, once. */
    suspend fun onRideSaved(rideId: String, isRun: Boolean) {
        if (isRun) return
        val picked = pickedBike(repo.bikes())
        pickNextBike(null)
        if (picked != null) repo.putRating(rideId, mapOf(RoomTrainingHistoryRepository.BIKE to JsonPrimitive(picked)))
    }

    private fun pickedBike(bikes: List<Bike>): String? = kv.getString(NEXT_BIKE_KEY)?.takeIf { p ->
        p == RoomTrainingHistoryRepository.NO_GEAR || bikes.any { it.id == p && it.retiredAt == null }
    }

    companion object {
        const val NEXT_BIKE_KEY: String = "daft.training.nextBike"
    }
}
