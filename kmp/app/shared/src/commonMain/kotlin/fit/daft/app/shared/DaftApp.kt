package fit.daft.app.shared

import fit.daft.feature.settings.SettingsController
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.runtime.SideEffect
import fit.daft.domain.tests.FitnessTests
import fit.daft.storage.db.DaftStore
import fit.daft.ui.designsystem.DaftDefaultMaterialSeed
import fit.daft.ui.designsystem.DaftPalette
import fit.daft.feature.social.SharingSettings
import fit.daft.feature.social.ChallengeActions
import fit.daft.feature.social.ChallengeKit
import fit.daft.feature.social.LocalChallenges
import fit.daft.feature.social.RideChallengesCard
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import fit.daft.sync.social.CircleRide
import fit.daft.feature.analysis.SharedRideSections
import fit.daft.feature.analysis.SharedRide
import fit.daft.feature.training.feed.FeedShares
import fit.daft.feature.social.reading
import fit.daft.feature.social.SocialPickers
import fit.daft.feature.social.ShareDraft
import fit.daft.feature.social.ShareDialog
import fit.daft.feature.social.LiveNow
import fit.daft.feature.social.FollowingFeed
import fit.daft.feature.social.CircleFeed
import fit.daft.feature.social.CirclePostPage
import fit.daft.feature.social.CirclesController
import fit.daft.feature.settings.SettingsSection
import fit.daft.feature.settings.ConnectScreen
import fit.daft.feature.settings.PhoneLinkSection
import fit.daft.feature.settings.RideBikePicker
import fit.daft.feature.ride.RideIntent
import fit.daft.domain.model.TimerStatus
import fit.daft.feature.ride.RideLayoutActions
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.LocalDaftUnits
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.ui.graphics.Brush
import fit.daft.ui.designsystem.daftPageInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import fit.daft.feature.settings.SettingsIntent
import fit.daft.ui.designsystem.LocalSportsChoice
import fit.daft.ui.designsystem.LocalSportsChoiceChange
import fit.daft.ui.maps.LocalMapBasemap
import fit.daft.ui.maps.LocalMapBasemapChange
import fit.daft.ui.maps.MapBasemapSettings
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import fit.daft.feature.analysis.AnalysisScreen
import fit.daft.feature.devices.SensorPanelDialog
import fit.daft.feature.devices.SensorStatusPillBar
import fit.daft.feature.devices.SensorTraySheet
import fit.daft.feature.ride.RideScreen
import fit.daft.feature.ride.RideTrainerControls
import fit.daft.hardware.ble.SensorRole
import fit.daft.feature.settings.SettingsScreen
import fit.daft.feature.social.DeepLinkPreviewDialog
import fit.daft.feature.social.LocalOpenRider
import fit.daft.feature.social.RiderProfilePage
import fit.daft.feature.social.WhatOthersSeePage
import fit.daft.feature.social.SocialIntent
import fit.daft.feature.social.PrivacyMatrixEditor
import fit.daft.ui.designsystem.DaftPhotoPill
import fit.daft.feature.training.feed.FeedScreen
import fit.daft.feature.training.plan.PlanIntent
import fit.daft.feature.training.plan.PlanScreen
import fit.daft.feature.training.plan.PlanTab
import fit.daft.feature.training.progress.ProgressScreen
import fit.daft.ui.designsystem.DaftNavDestination
import fit.daft.ui.designsystem.DaftNavigationShell
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.OnBack
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlinx.coroutines.launch

/** Top-level destinations, in navigation order. */
object DaftTabs {
    const val RIDE = "ride"
    const val FEED = "feed"
    const val PLAN = "plan"
    const val PROGRESS = "progress"
    /** Not a tab: You opens from the photo pill at the top left of every page (Capacitor layout). */
    const val YOU = "you"
    /** Not a tab: the gear on You, and pinned at the bottom of the desktop rail. */
    const val SETTINGS = "settings"
    /** The four tabs of the bottom bar and rail. */
    val BAR: List<String> = listOf(RIDE, FEED, PLAN, PROGRESS)
    /** Every top-level page (tabs plus You). */
    val ALL: List<String> = BAR + YOU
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
) {
    val theme by container.theme.collectAsState()
    val rider by container.rider.collectAsState()
    val firstStart by container.firstStart.collectAsState()
    DaftTheme(
        mode = theme.mode,
        palette = theme.palette,
        seedColor = if (theme.palette == DaftPalette.MATERIAL) seedOf(theme.seedColorArgb, container.services) else null,
        locale = container.localeController.locale,
    ) {
        val scope = rider
        // Android 15 draws edge to edge: the shell and each page keep clear of the bars and cutouts themselves.
        Box(modifier.fillMaxSize().background(DaftThemeTokens.colors.bg)) {
            if (scope == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("DAFT.fit", color = DaftThemeTokens.colors.ink)
                }
            } else if (firstStart == FirstStart.WELCOME) {
                Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) { WelcomeScreen(container, scope) }
            } else if (firstStart == FirstStart.SETUP) {
                Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) { SetupScreen(container, scope) }
            } else {
                // Every map draws the basemap the rider chose in Settings > Appearance.
                val settingsState by scope.settings.state.collectAsState()
                val uiScope = rememberCoroutineScope()
                val saveBasemap = remember(scope) {
                    { m: MapBasemapSettings -> scope.settings.dispatch(SettingsIntent.UpdateMapBasemap(m), uiScope) }
                }
                val sports by scope.sports.collectAsState()
                CompositionLocalProvider(
                    LocalSportsChoice provides sports,
                    LocalSportsChoiceChange provides scope::saveSports,
                    LocalDaftUnits provides DaftUnits.of(settingsState.rideBehaviour.units),
                    LocalMapBasemap provides settingsState.mapBasemap,
                    LocalMapBasemapChange provides saveBasemap,
                ) {
                    DaftAppContent(container, scope, Modifier, initialTab, forcedSizeClass, preferNativeMap)
                }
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
) {
    val services = container.services
    val ui = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    var youView by remember(rider) { mutableStateOf<YouView?>(null) }
    var privacyOpen by remember(rider) { mutableStateOf(false) }
    val circles = rider.circlesUi
    val pickers = remember(services) { SocialPickers(photos = services::pickPhotos, file = { services.pickImportFile()?.let { it.name to it.bytes } }) }
    var sharing by remember(rider) { mutableStateOf<ShareDraft?>(null) }
    val messages = remember { SnackbarHostState() }
    LaunchedEffect(container) { container.messages.collect { launch { messages.showSnackbar(it) } } }
    LaunchedEffect(rider) { circles.messages.collect { launch { messages.showSnackbar(it) } } }
    LaunchedEffect(rider) {
        rider.ride.laps.collect { (n, seconds) ->
            container.say(DaftStrings.t("kb.lapToast", mapOf("n" to n, "time" to "${(seconds / 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}"), container.localeController.locale))
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(rider, lifecycle) { lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) }.distinctUntilChanged().collectLatest { if (it) rider.whileInView() } }
    val openSettings: () -> Unit = { tab = DaftTabs.SETTINGS }
    var openRideId by remember(rider) { mutableStateOf<String?>(null) }
    // A rider's profile and What others see lie over the tabs; a profile opened from an activity lies over that.
    var openRider by remember(rider) { mutableStateOf<String?>(null) }
    var riderOverRide by remember(rider) { mutableStateOf(false) }
    var othersSee by remember(rider) { mutableStateOf(false) }
    val showRider: (String) -> Unit = {
        riderOverRide = openRideId != null
        openRider = it
    }
    val closePages: () -> Unit = {
        openRideId = null
        openRider = null
        othersSee = false
    }
    val openRequest by container.openRequest.collectAsState()
    LaunchedEffect(openRequest) {
        val open = container.consumeOpenRequest() ?: return@LaunchedEffect
        tabForTarget(open)?.let {
            tab = it
            closePages()
            youView = if (it == DaftTabs.YOU) youViewForTarget(open) else null
            if (open == "circles" && circles.active().isNotEmpty()) circles.setFeedView("circles")
            if (open == "settings/connectors") rider.settings.handle(SettingsIntent.SelectSection(SettingsSection.CONNECTORS))
            if (open == "settings/account") rider.settings.handle(SettingsIntent.SelectSection(SettingsSection.ACCOUNT))
            if (open == "settings/devices") rider.settings.handle(SettingsIntent.SelectSection(SettingsSection.DEVICES))
        }
    }
    // Full screen belongs to the Ride page: leaving it brings the bars back.
    var wantsFullScreen by rememberSaveable { mutableStateOf(false) }
    val fullScreen = wantsFullScreen && tab == DaftTabs.RIDE && openRideId == null
    LaunchedEffect(tab) { if (tab != DaftTabs.RIDE) wantsFullScreen = false }
    LaunchedEffect(fullScreen) { services.setFullScreen(fullScreen) }
    // Back: first what is open on the page, then the pages visited before it, then out of the app.
    val visited = remember(rider) { mutableStateListOf<String>() }
    var shownTab by remember(rider) { mutableStateOf(tab) }
    LaunchedEffect(tab) {
        if (tab == shownTab) return@LaunchedEffect
        visited.remove(tab)
        visited.add(shownTab)
        shownTab = tab
    }
    OnBack(visited.isNotEmpty()) {
        shownTab = visited.removeAt(visited.lastIndex)
        tab = shownTab
    }
    OnBack(tab == DaftTabs.YOU && youView != null) { youView = null }
    OnBack(fullScreen) { wantsFullScreen = false }
    var devicesOpen by remember(rider) { mutableStateOf(false) }
    var sensorOpen by remember(rider) { mutableStateOf<SensorRole?>(null) }

    val rideState by rider.ride.state.collectAsState()
    val devicesState by rider.devices.state.collectAsState()
    val autoBackupPassphraseSet by rider.autoBackupPassphraseSet.collectAsState()
    val backupActions = remember(rider, autoBackupPassphraseSet) { RiderBackupActions(container, rider, autoBackupPassphraseSet, container::say) }
    val feedState by rider.feed.state.collectAsState()
    val planState by rider.plan.state.collectAsState()
    val progressState by rider.progress.state.collectAsState()
    val socialState by rider.social.state.collectAsState()
    val layoutDoc by rider.layoutStore.document.collectAsState()

    val settingsState by rider.settings.state.collectAsState()
    // Capacitor layout: four tabs (Ride has the house icon, Feed the list); Settings pinned at the rail bottom.
    val destinations = listOf(
        DaftNavDestination(DaftTabs.RIDE, daftString("nav.ride"), DaftIcons.Home, DaftIcons.HomeFilled),
        DaftNavDestination(DaftTabs.FEED, daftString("nav.feed"), DaftIcons.List, DaftIcons.ListFilled),
        DaftNavDestination(DaftTabs.PLAN, daftString("nav.plan"), DaftIcons.CalendarMonth, DaftIcons.CalendarFilled),
        DaftNavDestination(DaftTabs.PROGRESS, daftString("nav.progress"), DaftIcons.TrendingUp, DaftIcons.TrendingUpFilled),
    )
    val pinned = listOf(DaftNavDestination(DaftTabs.SETTINGS, daftString("nav.settings"), DaftIcons.Settings))
    val riders by container.riders.doc.collectAsState()
    val riderEntry = riders.find(rider.riderId)
    val riderName = riderEntry?.name ?: daftString("rider.me")
    val riderPhoto = rememberRiderPhoto(riderEntry?.avatar)
    LaunchedEffect(rider, riderEntry?.avatar, riderEntry?.name) { rider.syncCirclePhoto() }
    val youLabel = daftString("you.open", mapOf("name" to riderName))
    // The photo pill: top left of every page (in the ride header on Ride), opens You. Hidden on You itself.
    val photoPill: @Composable () -> Unit = {
        DaftPhotoPill(name = riderName, photo = riderPhoto, contentDescription = youLabel, onClick = { tab = DaftTabs.YOU; youView = null; closePages() })
    }

    val locale = container.localeController.locale
    var riderMessage by remember(rider, youView) { mutableStateOf<String?>(null) }
    val riderActions = remember(rider, youView, locale) {
        fun say(key: String, params: Map<String, String> = emptyMap()) { riderMessage = DaftStrings.t(key, params, locale) }
        RiderActions(
            switchTo = { id -> ui.launch { container.switchRider(id) } },
            add = { name -> say("kmp.athletes.added", mapOf("name" to container.riders.add(name).name)) },
            rename = container.riders::rename,
            pickPhoto = { id ->
                ui.launch {
                    services.pickRiderPhoto()
                        ?.onSuccess { container.riders.setAvatar(id, it); say("photo.updated") }
                        ?.onFailure { say("photo.failed") }
                }
            },
            removePhoto = { id -> container.riders.setAvatar(id, null); say("photo.removed") },
            remove = { id ->
                ui.launch {
                    runCatching { container.removeRider(id) }
                        .onSuccess { say("riders.removed") }
                        .onFailure { riderMessage = it.message }
                }
            },
        )
    }

    val importActivity: () -> Unit = {
        ui.launch {
            container.importFiles(services.pickImportFiles())
        }
    }
    val openPlanDay: (String) -> Unit = { day ->
        rider.plan.dispatch(PlanIntent.SelectTab(PlanTab.CALENDAR))
        rider.plan.dispatch(PlanIntent.JumpToDay(day))
        rider.plan.dispatch(PlanIntent.SelectDay(day))
        tab = DaftTabs.PLAN
    }
    val startWorkout: (fit.daft.domain.model.Workout) -> Unit = { workout ->
        rider.rideDay.pickedByHand()
        container.startWorkout(workout)
        tab = DaftTabs.RIDE
    }
    val scanQr: () -> Unit = {
        ui.launch {
            val raw = services.scanQrCode() ?: return@launch
            container.handleDeepLink(raw)
        }
    }

    val challenges = rider.challengesUi
    val challengeActions = remember(rider, preferNativeMap) {
        ChallengeActions(
            scan = scanQr,
            openRide = { openRideId = it },
            saveFile = { name, mime, bytes -> ui.launch { services.exportFile(name, mime, bytes) } },
            pickFile = { services.pickImportFile()?.let { it.name to it.bytes } },
            preferNativeMap = preferNativeMap,
        )
    }
    CompositionLocalProvider(
        LocalChallenges provides remember(rider, challengeActions) { ChallengeKit(challenges, challengeActions) },
        LocalOpenRider provides showRider,
    ) {
    var progressEditing by remember { mutableStateOf(false) }
    var shortcutsOpen by remember { mutableStateOf(false) }
    val windowClass = remember { mutableStateOf(forcedSizeClass ?: DaftWindowSizeClass.COMPACT) }
    val onKey: (KeyEvent, Boolean) -> Boolean = { e, typing ->
        val page = pageForKey(e, services.isDesktop)
        val onRide = tab == DaftTabs.RIDE && openRideId == null && !privacyOpen
        when {
            page != null -> { tab = page; youView = null; closePages(); true }
            typing -> false
            isHelpKey(e) -> { shortcutsOpen = true; true }
            fullScreen && e.key == Key.Escape -> { wantsFullScreen = false; true }
            onRide -> rideKey(e, rideState, rider.layoutStore.screensFor(windowClass.value, rideState.activityKind.isRun).size)?.let { hit ->
                rider.ride.dispatch(hit.intent)
                hit.messageKey?.let { container.say(DaftStrings.t(it, locale = container.localeController.locale)) }
            } != null
            else -> false
        }
    }
    ShortcutRoot(modifier.fillMaxSize(), onKey) {
        DaftNavigationShell(
            destinations = destinations,
            selectedId = tab,
            onSelect = { tab = it; youView = null; openRideId = null },
            forcedSizeClass = forcedSizeClass,
            pinnedBottom = pinned,
            hideNavigation = fullScreen,
            hideBottomBar = if (tab == DaftTabs.RIDE) rideState.showLayoutEditor else progressEditing && tab == DaftTabs.PROGRESS,
            belowContent = {
                val riding = rideState.watchStatus == TimerStatus.STARTED || rideState.watchStatus == TimerStatus.PAUSED
                if (riding && tab != DaftTabs.RIDE) RideLiveBar(rideState, onOpenRide = { tab = DaftTabs.RIDE; youView = null; openRideId = null })
            },
        ) { sizeClass ->
            SideEffect { windowClass.value = sizeClass }
            when (tab) {
                // Nothing bounces while riding.
                DaftTabs.RIDE -> MaterialTheme(motionScheme = MotionScheme.standard()) {
                    val run = rideState.activityKind.isRun
                    // Read here, so that a change of the layout draws the page again.
                    val screens = remember(layoutDoc, sizeClass, run) { rider.layoutStore.screensFor(sizeClass, run) }
                    RideScreen(
                        state = rideState,
                        layoutScreens = screens,
                        windowSizeClass = sizeClass,
                        onIntent = {
                            if (it is RideIntent.SelectWorkout) rider.rideDay.pickedByHand()
                            rider.ride.dispatch(it)
                        },
                        sensorHeaderSlot = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                photoPill()
                                SensorStatusPillBar(state = devicesState, onOpenSensor = { sensorOpen = it })
                            }
                        },
                        preferNativeMap = preferNativeMap,
                        onOpenPrivacy = {
                            rider.refreshShareSettings()
                            privacyOpen = true
                        },
                        layoutActions = remember(rider, sizeClass, run) { RideLayoutActions(rider.layoutStore, sizeClass, run) },
                        fullScreen = fullScreen,
                        onFullScreen = { wantsFullScreen = !fullScreen },
                        noteSlot = {
                            if (rideState.watchStatus == TimerStatus.STOPPED && !run) {
                                RideBikePicker(rider.gear, rideState.activityKind.isIndoor, onOpenEquipment = { tab = DaftTabs.YOU; youView = YouView.EQUIPMENT })
                            }
                            ReadinessNote(rider.rideDay)
                        },
                    )
                }
                DaftTabs.FEED -> {
                    val feedHeader: @Composable () -> Unit = {
                        Column(Modifier.daftPageInsets()) {
                            FeedTitle(photoPill)
                            FeedSwitch(circles)
                            LiveNow(circles, preferNativeMap = preferNativeMap)
                        }
                    }
                    when (circles.reading { feedView() }) {
                        "circles" -> CircleFeed(circles, pickers, riderPhoto, onOpen = { openRideId = it }, header = feedHeader)
                        "following" -> FollowingFeed(circles, onOpen = { openRideId = it }, header = feedHeader)
                        else -> FeedScreen(
                            state = feedState,
                            windowSizeClass = sizeClass,
                            onIntent = rider.feed::dispatch,
                            onOpenRide = { openRideId = it },
                            onStartWorkout = startWorkout,
                            onImportFileRequest = importActivity,
                            headerLeading = photoPill,
                            onOpenDay = openPlanDay,
                            onOpenConnectors = { container.openTarget("settings/connectors") },
                            topContent = {
                                Column {
                                    FeedSwitch(circles)
                                    LiveNow(circles, preferNativeMap = preferNativeMap)
                                }
                            },
                            shares = circles.reading {
                                FeedShares(
                                    of = sharedIndex().mapValues { (_, to) -> to.map { it.key to it.short } },
                                    audiences = sharedAudiences().associate { it.to.key to "${it.to.name} (${it.rides.size})" },
                                    filter = feedSharedFilter(),
                                    onFilter = ::setFeedSharedFilter,
                                )
                            },
                        )
                    }
                }
                DaftTabs.PLAN -> PlanScreen(
                    state = planState,
                    windowSizeClass = sizeClass,
                    onIntent = rider.plan::dispatch,
                    onStartWorkout = startWorkout,
                    onImportWorkoutRequest = {
                        ui.launch {
                            val picked = services.pickImportFile() ?: return@launch
                            // Plan shows its own message; only a failure needs one here.
                            container.importFile(picked.name, picked.bytes, toLibrary = true).onFailure { container.say(it.message ?: DaftStrings.t("open.failed", locale = locale)) }
                        }
                    },
                    onOpenActivity = { openRideId = it },
                    onPickFile = { onPicked -> ui.launch { services.pickImportFile()?.let { onPicked(it.name, it.bytes) } } },
                    onExportFile = { name, text -> ui.launch { services.exportFile(name, "application/xml", text.encodeToByteArray()) } },
                    headerLeading = photoPill,
                )
                DaftTabs.PROGRESS -> ProgressScreen(
                    state = progressState,
                    windowSizeClass = sizeClass,
                    onIntent = rider.progress::dispatch,
                    headerLeading = photoPill,
                    onOpenDay = openPlanDay,
                    layout = rider.progressLayout,
                    onEditing = { progressEditing = it },
                    onRideTest = if (rideState.watchStatus == TimerStatus.STOPPED) ({ startWorkout(FitnessTests.threeTwelve { key, params -> DaftStrings.t(key, params, container.localeController.locale) }) }) else null,
                )
                DaftTabs.SETTINGS -> SettingsScreen(
                    controller = rider.settings,
                    windowSizeClass = sizeClass,
                    backupActions = backupActions,
                    accountNotice = { VaultBanner(rider, onRecover = null) },
                    wallpaperColour = remember { services.wallpaperColour() },
                    onColourFromPicture = { services.pickPhotos(1).firstOrNull()?.let { colourOf(it.bytes) } },
                    onSwitchRider = { id -> ui.launch { container.switchRider(id) } },
                    onScanQrRequest = scanQr,
                    onOpenExternalUri = services::openExternalUri,
                    coachVoices = remember(rider) { rider.coachVoices() },
                    onPreviewVoice = rider::previewCoachVoice,
                    onOpenDevices = { devicesOpen = true },
                    sharingContent = {
                        LaunchedEffect(rider) { rider.refreshShareSettings() }
                        SharingSettings(rider.privacy)
                    },
                    phoneContent = {
                        ShareRequestsCard(rider)
                        PhoneLinkSection(
                            controller = rider.phoneLink,
                            nowMs = services::nowMs,
                            onOpenPicture = {
                                ui.launch {
                                    val raw = services.scanQrCode()
                                    if (raw != null) rider.phoneLink.showLink(raw) else rider.phoneLink.go(ConnectScreen.Paste(noCode = true))
                                }
                            },
                        )
                    },
                    storageContent = {
                        var stored by remember(rider) { mutableStateOf<DaftStore.FileUsage?>(null) }
                        var kept by remember(rider) { mutableStateOf(0) }
                        LaunchedEffect(rider, feedState.rides) {
                            kept = rider.ridesKept()
                            stored = rider.store.fileUsage()
                        }
                        StorageSection(
                            rides = feedState.rides,
                            usage = stored,
                            freeSpace = remember(stored) { services.freeSpace() },
                            kept = kept,
                            onKeep = { n ->
                                ui.launch {
                                    rider.keepRides(n)
                                    kept = n
                                    stored = rider.store.fileUsage()
                                }
                            },
                            onOpen = { openRideId = it },
                            onSaveFile = { item ->
                                ui.launch {
                                    val file = rider.store.getActivityFitBlob(item.summary.id)
                                    if (file == null) container.say(DaftStrings.t("kmp.storage.noFile", locale = container.localeController.locale))
                                    else services.exportFile("${item.summary.id}.fit", "application/vnd.ant.fit", file)
                                }
                            },
                            onDelete = { item -> ui.launch { rider.feed.deleteRide(item) } },
                        )
                    },
                    appVersion = services.appVersion,
                    onShowWelcome = container::showWelcome,
                    onSetUpAgain = container::setUpAgain,
                    headerLeading = photoPill,
                )
                else -> YouPane(
                    view = youView,
                    onView = { youView = it },
                    rider = rider,
                    riderName = riderName,
                    sizeClass = sizeClass,
                    onOpenSettings = openSettings,
                    onOpenRequests = {
                        ui.launch { rider.settings.handle(SettingsIntent.SelectSection(SettingsSection.DEVICES)) }
                        tab = DaftTabs.SETTINGS
                    },
                    onOpenAccount = { container.openTarget("settings/account") },
                    onShowShared = {
                        circles.setFeedSharedFilter(it)
                        circles.setFeedView("mine")
                        youView = null
                        tab = DaftTabs.FEED
                    },
                    onScanQr = scanQr,
                    riders = riders,
                    riderMessage = riderMessage,
                    riderActions = riderActions,
                    challengeActions = challengeActions,
                    onOpenRide = { openRideId = it },
                    onOthersSee = { othersSee = true },
                    onGetOlder = { container.openTarget("settings/connectors") },
                )
            }
        }

        if (othersSee) {
            OnBack { othersSee = false }
            WhatOthersSeePage(rider.profiles, riderPhoto.takeIf { rider.sharesPhoto }, onBack = { othersSee = false })
        }
        val riderPage: @Composable () -> Unit = {
            openRider?.let { pubkey ->
                OnBack { openRider = null }
                RiderProfilePage(rider.profiles, pubkey, onBack = { openRider = null }, onOpen = {
                    riderOverRide = false
                    openRideId = it
                })
            }
        }
        if (!riderOverRide) riderPage()

        if (openRideId != null) OnBack { openRideId = null }
        openRideId?.takeIf { it.startsWith(CirclesController.ITEM_PREFIX) }?.let { id ->
            BoxWithConstraints(Modifier.fillMaxSize().background(DaftThemeTokens.colors.bg).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                val size = forcedSizeClass ?: DaftWindowSizeClass.fromWidth(maxWidth)
                CirclePostPage(circles, id, riderPhoto, onBack = { openRideId = null }, preferNativeMap = preferNativeMap) { ride, bytes ->
                    var readable by remember(ride.sharedId) { mutableStateOf(false) }
                    LaunchedEffect(ride.sharedId, bytes) { readable = withContext(Dispatchers.Default) { rider.analysis.showShared(ride.toShared(rider.dayOf(ride.summary.startMs)), bytes) } }
                    if (readable) SharedRideSections(rider.analysis, size, preferNativeMap)
                }
            }
        }

        openRideId?.takeIf { !it.startsWith(CirclesController.ITEM_PREFIX) }?.let { rideId ->
            LaunchedEffect(rider, rideId) { rider.analysis.load(rideId) }
            // The activity page sits outside the shell, so it measures its own width (it was always laid out as desktop).
            BoxWithConstraints(Modifier.fillMaxSize().background(DaftThemeTokens.colors.bg).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                AnalysisScreen(
                    controller = rider.analysis,
                    windowSizeClass = forcedSizeClass ?: DaftWindowSizeClass.fromWidth(maxWidth),
                    onBack = { openRideId = null },
                    onShareRide = { id -> ui.launch { sharing = circles.shareDraft(id) } },
                    onCreateSegment = { id, from, to ->
                        challenges.startSegment(id, from, to)
                        openRideId = null
                        tab = DaftTabs.YOU
                        youView = YouView.CHALLENGES
                    },
                    challengesSlot = { RideChallengesCard(challenges, rideId) },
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
                    headerLeading = photoPill,
                )
            }
        }

        if (riderOverRide) riderPage()

        sharing?.let { draft -> ShareDialog(circles, draft, pickers, onClose = { sharing = null }) }

        if (privacyOpen) {
            OnBack { privacyOpen = false }
            Box(Modifier.fillMaxSize().background(DaftThemeTokens.colors.bg).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                PrivacyMatrixEditor(
                    controller = rider.privacy,
                    windowSizeClass = forcedSizeClass ?: DaftWindowSizeClass.EXPANDED,
                    onBack = { privacyOpen = false },
                )
            }
        }

        sensorOpen?.let { role ->
            SensorPanelDialog(
                role = role,
                state = devicesState,
                onIntent = rider.devices::dispatch,
                onAllSensors = {
                    sensorOpen = null
                    devicesOpen = true
                },
                onDismiss = { sensorOpen = null },
                trainerControls = { RideTrainerControls(state = rideState, onIntent = rider.ride::dispatch) },
                log = rider.devices.log,
                onSaveFile = { name, json -> ui.launch { services.exportFile(name, "application/json", json.encodeToByteArray()) } },
            )
        }

        if (devicesOpen) {
            SensorTraySheet(
                state = devicesState,
                onIntent = rider.devices::dispatch,
                onDismiss = { devicesOpen = false },
            )
        }

        if (shortcutsOpen) ShortcutsDialog(services.isDesktop) { shortcutsOpen = false }

        val opened by container.openedFile.collectAsState()
        opened?.let { file ->
            OpenFileDialog(file.name) { asActivity -> container.appScope.launch { container.answerOpenedFile(asActivity) } }
        }

        val pending = socialState.pendingDeepLink
        if (pending != null) {
            DeepLinkPreviewDialog(
                preview = pending,
                onCancel = { ui.launch { rider.social.handle(SocialIntent.CancelPendingDeepLink) } },
                onConfirm = { ui.launch { rider.social.handle(SocialIntent.ConfirmPendingDeepLink) } },
            )
        }
        // Not over Pause, Lap and End while riding.
        val onRidePage = tab == DaftTabs.RIDE && openRideId == null
        StatusBarShade()
        SnackbarHost(
            messages,
            if (onRidePage) Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 72.dp) else Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 72.dp),
        )
    }
    }
}

private fun seedOf(saved: Long?, services: PlatformAppServices): Color {
    val argb = if (saved == SettingsController.SEED_FROM_WALLPAPER) services.wallpaperColour() else saved
    return argb?.let { Color(it.toInt()) } ?: DaftDefaultMaterialSeed
}

/** Text that scrolls behind the status bar fades out there, so that the clock stays readable. */
@Composable
private fun StatusBarShade() {
    val bg = DaftThemeTokens.colors.bg
    Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(Brush.verticalGradient(listOf(bg.copy(alpha = 0.92f), bg.copy(alpha = 0.6f)))))
}

private val CircleRide.sharedId: String get() = "$circle:$author:$post"

private fun CircleRide.toShared(day: String) = SharedRide(
    id = sharedId,
    name = summary.name,
    sport = summary.sport,
    day = day,
    startMs = summary.startMs,
    ftp = summary.thresholds?.ftpW?.toDouble(),
    cp = summary.thresholds?.cpW?.toDouble(),
    wprime = summary.thresholds?.wPrimeJ?.toDouble(),
    lthr = summary.thresholds?.lthrBpm?.toDouble(),
    runPaceSecPerKm = summary.thresholds?.paceSPerKm?.toDouble(),
)

/** The page a notification target lives on (`circles`/`feed` -> Feed, `challenges` -> You, `settings/...` -> Settings). */
internal fun tabForTarget(open: String): String? = when {
    open == "circles" || open == "feed" -> DaftTabs.FEED
    open == "plan" -> DaftTabs.PLAN
    open == "progress" -> DaftTabs.PROGRESS
    open == "settings" || open.startsWith("settings/") -> DaftTabs.SETTINGS
    open == "challenges" || open == "you" || open.startsWith("you/") -> DaftTabs.YOU
    else -> null
}
