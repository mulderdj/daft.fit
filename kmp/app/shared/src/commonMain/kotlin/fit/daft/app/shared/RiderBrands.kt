package fit.daft.app.shared

import fit.daft.connectors.Brand
import fit.daft.connectors.BrandConnector
import fit.daft.connectors.BrandSyncResult
import fit.daft.connectors.GarminConnector
import fit.daft.connectors.HealthConnector
import fit.daft.connectors.HealthReadings
import fit.daft.connectors.IntervalsStatus
import fit.daft.feature.settings.BrandActions
import fit.daft.training.fit.FileSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The rider's watch and bike computer brands and Health Connect: signing in, and one sync at a time for each. */
internal class RiderBrands(
    private val brands: Map<Brand, BrandConnector>,
    private val health: HealthConnector?,
    private val riderId: String,
    private val today: () -> String,
    private val openBrowser: (String) -> Unit,
    private val profileByDay: suspend () -> (String) -> FileSummary.Profile,
    private val refresh: suspend () -> Unit,
    private val line: (service: String, r: BrandSyncResult) -> String,
) : BrandActions {
    private val locks = (brands.keys.map { it.service } + HealthReadings.SERVICE).associateWith { Mutex() }
    private var signIn: Deferred<Unit> = CompletableDeferred(Unit)

    override val offered: List<String> = brands.keys.map { it.service } + listOfNotNull(health?.let { HealthReadings.SERVICE })

    override fun titleOf(service: String): String = Brand.of(service)?.title ?: "Health Connect"

    private fun of(service: String): BrandConnector = brands.getValue(requireNotNull(Brand.of(service)))

    override fun status(service: String): IntervalsStatus =
        if (service == HealthReadings.SERVICE) requireNotNull(health).status() else of(service).status()

    override suspend fun connect(service: String, clientId: String, clientSecret: String): Unit = supervisorScope {
        signIn.cancel()
        signIn.join()
        val job = async {
            if (service == HealthReadings.SERVICE) requireNotNull(health).connect() else of(service).connect(clientId, clientSecret, openBrowser)
        }
        signIn = job
        job.await()
    }

    override fun cancelConnect() = signIn.cancel()

    override fun disconnect(service: String) {
        if (service == HealthReadings.SERVICE) health?.disconnect() else of(service).disconnect()
    }

    override suspend fun sync(service: String): String = run(service, manual = true).let { r ->
        refresh()
        line(titleOf(service), r)
    }

    private suspend fun run(service: String, manual: Boolean): BrandSyncResult = locks.getValue(service).withLock {
        if (service == HealthReadings.SERVICE) return@withLock BrandSyncResult(healthDays = requireNotNull(health).sync(riderId, today()))
        val c = of(service)
        val got = c.sync(riderId, today())
        // What came in shows at once; the files can take a while the first time.
        refresh()
        c.profileOn = profileByDay()
        got.copy(files = c.downloadMissingFiles(if (manual) Int.MAX_VALUE else GarminConnector.FILES_BACKGROUND, onBatch = refresh))
    }

    /** Every connected one that isn't syncing or asked to wait; [failed] gets what went wrong. */
    suspend fun syncAll(failed: (Throwable) -> Unit): Int = offered.sumOf { service ->
        if (status(service).state != "active" || locks.getValue(service).isLocked) return@sumOf 0
        if (service == HealthReadings.SERVICE && health?.source?.canReadNow() != true) return@sumOf 0
        runCatching { run(service, manual = false).activities }.onFailure(failed).getOrDefault(0)
    }

    /** The file of an activity of one of these brands; null when the id isn't theirs. */
    suspend fun fetchActivityFile(id: String): Pair<Boolean, String?>? {
        val c = brands.entries.firstOrNull { (b, _) -> id.startsWith("${b.service}-") }?.value ?: return null
        c.profileOn = profileByDay()
        return c.fetchActivityFile(id)
    }
}
