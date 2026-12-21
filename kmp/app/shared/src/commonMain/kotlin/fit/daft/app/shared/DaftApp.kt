package fit.daft.app.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import fit.daft.feature.analysis.AnalysisScreen
import fit.daft.feature.devices.SensorStatusPillBar
import fit.daft.feature.devices.SensorTraySheet
import fit.daft.feature.ride.RideScreen
import fit.daft.feature.settings.SettingsController
import fit.daft.feature.settings.SettingsScreen
import fit.daft.feature.social.DeepLinkPreviewDialog
import fit.daft.feature.social.SocialIntent
import fit.daft.feature.social.SocialScreen
import fit.daft.feature.social.PrivacyMatrixEditor
import fit.daft.feature.social.YouExtraTab
import fit.daft.feature.training.feed.FeedScreen
import fit.daft.feature.training.plan.PlanScreen
import fit.daft.feature.training.progress.ProgressScreen
import fit.daft.ui.designsystem.DaftNavDestination
import fit.daft.ui.designsystem.DaftNavigationShell
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlinx.coroutines.launch

/** Top-level destinations, in navigation order. */
object DaftTabs {
    const val RIDE = "ride"
    const val FEED = "feed"
    const val PLAN = "plan"
    const val PROGRESS = "progress"
    const val YOU = "you"
    /** Not a bottom tab any more: Settings is a tab inside You ([YouPanes.SETTINGS]). Kept so old deep links resolve. */
    const val SETTINGS = "settings"
    val ALL: List<String> = listOf(RIDE, FEED, PLAN, PROGRESS, YOU)
}

/** Panes the app shell adds to the You tab row after the social tabs. */
object YouPanes {
    const val SETTINGS = "settings"
}

/**
 * Root composable shared by Android and Desktop. Hosts the adaptive navigation shell
 * (bottom bar / narrow rail / labelled rail), the six tabs, the pushed Ride Analysis view,
 * the Devices sheet, and the global deep-link preview (which never joins or pairs by itself).
 */
@Composable
fun DaftApp(
    container: AppContainer,
    modifier: Modifier = Modifier,
    initialTab: String = DaftTabs.FEED,
    forcedSizeClass: DaftWindowSizeClass? = null,
    preferNativeMap: Boolean = true,
    onStatus: (String) -> Unit = {},
) {
    val theme by container.theme.collectAsState()
    val rider by container.rider.collectAsState()
    DaftTheme(
        mode = theme.mode,
        seedColor = theme.seedColorArgb?.let { Color(it.toInt()) },
        locale = container.localeController.locale,
    ) {
        val scope = rider
        // Android 15 draws edge to edge: keep the app clear of the status bar, navigation bar and cutouts.
        Box(
            modifier.fillMaxSize().background(DaftThemeTokens.colors.bg)
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            if (scope == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("DAFT.fit", color = DaftThemeTokens.colors.ink)
                }
            } else {
                DaftAppContent(container, scope, Modifier, initialTab, forcedSizeClass, preferNativeMap, onStatus)
            }
        }
    }
}

@Composable
private fun DaftAppContent(
    container: AppContainer,
    rider: RiderScope,
    modifier: Modifier,
    initialTab: String,
    forcedSizeClass: DaftWindowSizeClass?,
    preferNativeMap: Boolean,
    onStatus: (String) -> Unit,
) {
    val services = container.services
    val ui = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(if (initialTab == DaftTabs.SETTINGS) DaftTabs.YOU else initialTab) }
    var youPane by rememberSaveable { mutableStateOf(if (initialTab == DaftTabs.SETTINGS) YouPanes.SETTINGS else null) }
    var privacyOpen by remember(rider) { mutableStateOf(false) }
    val openSettings: () -> Unit = {
        tab = DaftTabs.YOU
        youPane = YouPanes.SETTINGS
    }
    val openRequest by container.openRequest.collectAsState()
    LaunchedEffect(openRequest) {
        val open = container.consumeOpenRequest() ?: return@LaunchedEffect
        tabForTarget(open)?.let {
            tab = it
            youPane = youPaneForTarget(open)
        }
    }
    var openRideId by remember(rider) { mutableStateOf<String?>(null) }
    var devicesOpen by remember(rider) { mutableStateOf(false) }

    val rideState by rider.ride.state.collectAsState()
    val devicesState by rider.devices.state.collectAsState()
    val autoBackupPassphraseSet by rider.autoBackupPassphraseSet.collectAsState()
    val feedState by rider.feed.state.collectAsState()
    val planState by rider.plan.state.collectAsState()
    val progressState by rider.progress.state.collectAsState()
    val socialState by rider.social.state.collectAsState()
    val layoutDoc by rider.layoutStore.document.collectAsState()

    val destinations = listOf(
        DaftNavDestination(DaftTabs.RIDE, daftString("nav.ride"), DaftIcons.DirectionsBike),
        DaftNavDestination(DaftTabs.FEED, daftString("nav.feed"), DaftIcons.Home),
        DaftNavDestination(DaftTabs.PLAN, daftString("nav.plan"), DaftIcons.CalendarMonth),
        DaftNavDestination(DaftTabs.PROGRESS, daftString("nav.progress"), DaftIcons.TrendingUp),
        DaftNavDestination(DaftTabs.YOU, daftString("nav.you"), DaftIcons.ChatBubble),
    )

    fun report(result: Result<String>) {
        result.onSuccess(onStatus).onFailure { onStatus(it.message ?: "Something went wrong") }
    }

    val importActivity: () -> Unit = {
        ui.launch {
            val picked = services.pickImportFile() ?: return@launch
            report(container.importFile(picked.name, picked.bytes))
        }
    }
    val startWorkout: (fit.daft.domain.model.Workout) -> Unit = { workout ->
        container.startWorkout(workout)
        tab = DaftTabs.RIDE
    }
    val scanQr: () -> Unit = {
        ui.launch {
            val raw = services.scanQrCode() ?: return@launch
            container.handleDeepLink(raw)
        }
    }

    Box(modifier.fillMaxSize()) {
        DaftNavigationShell(
            destinations = destinations,
            selectedId = tab,
            onSelect = { tab = it; openRideId = null },
            forcedSizeClass = forcedSizeClass,
        ) { sizeClass ->
            when (tab) {
                DaftTabs.RIDE -> {
                    @Suppress("UNUSED_VARIABLE")
                    val doc = layoutDoc
                    RideScreen(
                        state = rideState,
                        layoutScreens = rider.layoutStore.screensFor(sizeClass),
                        windowSizeClass = sizeClass,
                        onIntent = rider.ride::dispatch,
                        sensorHeaderSlot = {
                            SensorStatusPillBar(state = devicesState, onOpenDevices = { devicesOpen = true })
                        },
                        preferNativeMap = preferNativeMap,
                        onAddTile = { s, t -> rider.layoutStore.addTile(sizeClass, s, t) },
                        onRemoveTile = { s, t -> rider.layoutStore.removeTile(sizeClass, s, t) },
                        onMoveTile = { s, from, to -> rider.layoutStore.moveTile(sizeClass, s, from, to) },
                        onResizeTile = { s, t, size -> rider.layoutStore.resizeTile(sizeClass, s, t, size) },
                        onResetLayout = { rider.layoutStore.reset(sizeClass) },
                    )
                }
                DaftTabs.FEED -> FeedScreen(
                    state = feedState,
                    windowSizeClass = sizeClass,
                    onIntent = rider.feed::dispatch,
                    onOpenRide = { openRideId = it },
                    onStartWorkout = startWorkout,
                    onImportFileRequest = importActivity,
                )
                DaftTabs.PLAN -> PlanScreen(
                    state = planState,
                    windowSizeClass = sizeClass,
                    onIntent = rider.plan::dispatch,
                    onStartWorkout = startWorkout,
                    onImportWorkoutRequest = importActivity,
                    ftp = rider.ftp,
                )
                DaftTabs.PROGRESS -> ProgressScreen(
                    state = progressState,
                    windowSizeClass = sizeClass,
                    onIntent = rider.progress::dispatch,
                )
                else -> SocialScreen(
                    controller = rider.social,
                    windowSizeClass = sizeClass,
                    onOpenRide = { openRideId = it },
                    onScanQrRequest = scanQr,
                    onOpenExternalUri = services::openExternalUri,
                    preferNativeMap = preferNativeMap,
                    extraTabs = listOf(
                        YouExtraTab(YouPanes.SETTINGS, daftString("nav.settings")) {
                            SettingsScreen(
                                controller = rider.settings,
                                windowSizeClass = sizeClass,
                                onPickBackupFolder = {
                                    ui.launch {
                                        val label = services.pickBackupFolder() ?: return@launch
                                        rider.store.kvPut(SettingsController.BACKUP_FOLDER_KV_KEY, label)
                                        rider.settings.load()
                                    }
                                },
                                onExportBackup = { passphrase, useForAutoBackup ->
                                    ui.launch { report(container.exportBackup(passphrase, useForAutoBackup)) }
                                },
                                onImportBackup = { passphrase ->
                                    ui.launch {
                                        val picked = services.importBackupFile() ?: return@launch
                                        report(container.importBackup(picked.bytes, passphrase))
                                    }
                                },
                                autoBackupPassphraseSet = autoBackupPassphraseSet,
                                onSwitchRider = { id -> ui.launch { container.switchRider(id) } },
                                onScanQrRequest = scanQr,
                                onOpenExternalUri = services::openExternalUri,
                                coachVoices = remember(rider) { rider.coachVoices() },
                                onPreviewVoice = rider::previewCoachVoice,
                                onOpenDevices = { devicesOpen = true },
                                onOpenPrivacy = {
                                    rider.refreshShareSettings()
                                    privacyOpen = true
                                },
                            )
                        },
                    ),
                    selectedExtraTab = youPane,
                    onSelectExtraTab = { youPane = it },
                )
            }
        }

        openRideId?.let { rideId ->
            LaunchedEffect(rider, rideId) { rider.analysis.load(rideId) }
            Box(Modifier.fillMaxSize().background(DaftThemeTokens.colors.bg)) {
                AnalysisScreen(
                    controller = rider.analysis,
                    windowSizeClass = forcedSizeClass ?: DaftWindowSizeClass.EXPANDED,
                    onBack = { openRideId = null },
                    onShareRide = { id ->
                        ui.launch {
                            if (rider.prepareRideShare(id)) {
                                openRideId = null
                                tab = DaftTabs.YOU
                            }
                        }
                    },
                    onExportFit = { _, fileName, bytes ->
                        ui.launch { services.exportFile(fileName, "application/vnd.ant.fit", bytes) }
                    },
                    onDeleteRide = { id ->
                        ui.launch {
                            feedState.rides.firstOrNull { it.summary.id == id }?.let { rider.feed.deleteRide(it) }
                            openRideId = null
                        }
                    },
                    preferNativeMap = preferNativeMap,
                )
            }
        }

        if (privacyOpen) {
            Box(Modifier.fillMaxSize().background(DaftThemeTokens.colors.bg)) {
                PrivacyMatrixEditor(
                    controller = rider.privacy,
                    windowSizeClass = forcedSizeClass ?: DaftWindowSizeClass.EXPANDED,
                    onBack = { privacyOpen = false },
                )
            }
        }

        if (devicesOpen) {
            SensorTraySheet(
                state = devicesState,
                onIntent = rider.devices::dispatch,
                onDismiss = { devicesOpen = false },
            )
        }

        // Global deep-link preview: SocialScreen shows its own copy while the You tab is open.
        val pending = socialState.pendingDeepLink
        if (pending != null && tab != DaftTabs.YOU) {
            DeepLinkPreviewDialog(
                preview = pending,
                onCancel = { ui.launch { rider.social.handle(SocialIntent.CancelPendingDeepLink) } },
                onConfirm = { ui.launch { rider.social.handle(SocialIntent.ConfirmPendingDeepLink) } },
            )
        }
    }
}

/** The tab a notification target lives on (`circles`/`feed` -> Feed, `challenges` -> You, ...). */
internal fun tabForTarget(open: String): String? = when {
    open == "circles" || open == "feed" -> DaftTabs.FEED
    open == "plan" -> DaftTabs.PLAN
    open == "progress" -> DaftTabs.PROGRESS
    open == "challenges" || open == "you" -> DaftTabs.YOU
    open == "settings" || open.startsWith("settings/") -> DaftTabs.YOU
    else -> null
}

/** The You pane a target opens (`settings`, `settings/...` -> Settings), or null for the social tabs. */
internal fun youPaneForTarget(open: String): String? =
    if (open == "settings" || open.startsWith("settings/")) YouPanes.SETTINGS else null
