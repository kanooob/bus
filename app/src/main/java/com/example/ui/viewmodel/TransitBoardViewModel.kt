package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.local.PreferencesManager
import com.example.data.local.YearlyRecapManager
import com.example.data.model.AppUpdateCheckFrequency
import com.example.data.model.BusVehicle
import com.example.data.model.DepartureComparison
import com.example.data.model.GtfsStop
import com.example.data.model.GtfsSyncFrequency
import com.example.data.model.IdeCycleStation
import com.example.data.model.InAppRefreshFrequency
import com.example.data.model.NotServedEntry
import com.example.data.model.ParkAndRide
import com.example.data.model.PrimaryColorMode
import com.example.data.model.RankedLineStat
import com.example.data.model.RouteLineDetail
import com.example.data.model.ThemeMode
import com.example.data.model.TrafficAlert
import com.example.data.model.TrafficRefreshFrequency
import com.example.data.model.UpdateNetworkMode
import com.example.data.model.WidgetLocationFrequency
import com.example.data.model.WidgetRefreshFrequency
import com.example.data.model.YearlyRecapIndexItem
import com.example.data.model.YearlyRecapPresentation
import com.example.data.remote.AppUpdateNotifier
import com.example.data.remote.AppUpdateState
import com.example.data.remote.GitHubReleaseInfo
import com.example.data.remote.IdelisSiriService
import com.example.data.remote.NetworkErrorHelper
import com.example.data.remote.NetworkErrorHelper.rethrowIfCancellation
import com.example.data.remote.TrafficAlertNotifier
import com.example.data.remote.TrafficAlertSyncReceiver
import com.example.data.repository.DeparturesResult
import com.example.data.repository.IdelisRepository
import com.example.ui.widget.IdelisAppWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class AppTab(val title: String) {
    DEPARTURES("Départs"),
    FLEET("Véhicules"),
    ALERTS("Trafic"),
    MOBILITY("P+R & Vélos"),
    API_CONSOLE("APIs & OpenData")
}

data class WelcomeDownloadState(
    val isRunning: Boolean = false,
    val isCompleted: Boolean = false,
    val hasPartialError: Boolean = false,
    val errorMessage: String? = null,
    val progress: Float = 0f,
    val currentStepText: String = "Préparation du réseau Idelis...",
    val routesDone: Boolean = false,
    val stopsDone: Boolean = false,
    val gtfsDone: Boolean = false,
    val departuresDone: Boolean = false
)

data class TransitBoardUiState(
    val showWelcomeScreen: Boolean = false,
    val welcomeState: WelcomeDownloadState = WelcomeDownloadState(),
    val currentTab: AppTab = AppTab.DEPARTURES,
    val selectedStop: GtfsStop? = null,
    val departures: List<DepartureComparison> = emptyList(),
    val filteredDepartures: List<DepartureComparison> = emptyList(),
    val availableLines: List<String> = emptyList(),
    val selectedLineFilter: String? = null,
    val allStops: List<GtfsStop> = emptyList(),
    val searchQuery: String = "",
    val isLoading: Boolean = false,
    val isDeparturesLoading: Boolean = false,
    val isManualRefreshing: Boolean = false,
    val isOfflineFallback: Boolean = false,
    val isTheoreticalFallback: Boolean = false,
    val departuresErrorMessage: String? = null,
    val isSimulationMode: Boolean = false, // Retards simulés désactivés, seuls les passages issus des requêtes réelles sont affichés
    val requestorRef: String = IdelisSiriService.DEFAULT_REQUESTOR_REF,
    val statusMessage: String = "",
    val lastUpdatedFormatted: String = "",
    val secondsUntilRefresh: Int = InAppRefreshFrequency.EVERY_1_MIN.intervalSeconds,
    val isAutoRefreshPaused: Boolean = false,
    val isDarkTheme: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val primaryColorMode: PrimaryColorMode = PrimaryColorMode.APP_DEFAULT,
    val inAppRefreshFrequency: InAppRefreshFrequency = InAppRefreshFrequency.EVERY_1_MIN,
    val widgetRefreshFrequency: WidgetRefreshFrequency = WidgetRefreshFrequency.EVERY_15_MIN,
    val widgetLocationFrequency: WidgetLocationFrequency = WidgetLocationFrequency.EVERY_15_MIN,
    val gtfsSyncFrequency: GtfsSyncFrequency = GtfsSyncFrequency.DAILY_ON_OPEN,
    val trafficRefreshFrequency: TrafficRefreshFrequency = TrafficRefreshFrequency.EVERY_2_HOURS,
    val trafficNotificationsEnabled: Boolean = false,
    val widgetUpdateNotificationsEnabled: Boolean = true,
    val lastTrafficRefreshTimestamp: Long = 0L,
    val appUpdateCheckFrequency: AppUpdateCheckFrequency = AppUpdateCheckFrequency.DAILY_ON_OPEN,
    val updateNetworkMode: UpdateNetworkMode = UpdateNetworkMode.WIFI_AND_CELLULAR,
    val backupRestoreMessage: String? = null,
    val isBackupError: Boolean = false,
    val isDownloadingData: Boolean = false,
    val downloadStatus: String? = null,
    // Données complémentaires Explore v2.1, GTFS & SIRI
    val activePeriod: com.example.data.model.IdelisPeriod = com.example.data.model.IdelisPeriod.VERTE,
    val worksNotes: List<String> = emptyList(),
    val fleetVehicles: List<BusVehicle> = emptyList(),
    val trafficAlerts: List<TrafficAlert> = emptyList(),
    val parkAndRides: List<ParkAndRide> = emptyList(),
    val ideCycleStations: List<IdeCycleStation> = emptyList(),
    val syncSuccessMessage: String? = null,
    // Référentiel GTFS Zip et fichiers supplémentaires
    val isGtfsSyncing: Boolean = false,
    val gtfsSyncReport: com.example.data.model.GtfsSyncReport? = null,
    val supplementaryFilesReport: List<String> = emptyList(),
    val isPeriodicSyncEnabled: Boolean = true,
    val periodicSyncIntervalMinutes: Int = 120,
    val favoriteStopIds: Set<String> = emptySet(),
    val recentStopIds: List<String> = emptyList(),
    // Détail d'itinéraire et liste des arrêts ordonnés de la ligne
    val selectedDepartureForRouteDetail: DepartureComparison? = null,
    val selectedRouteDetail: com.example.data.model.RouteLineDetail? = null,
    // Autocomplétion et recherche en direct idelis.fr (?type=777)
    val webSuggestions: List<com.example.data.model.IdelisWebStop> = emptyList(),
    val nearbyWebStops: List<com.example.data.model.IdelisWebStop> = emptyList(),
    val isWebSearching: Boolean = false,
    val webSearchErrorMessage: String? = null,
    val isLocatingNearest: Boolean = false,
    val nearestStopErrorMessage: String? = null,
    // Paramètres avancés : URLs & Requêtes
    val webMonitoringUrl: String = com.example.data.local.PreferencesManager.DEFAULT_WEB_URL,
    val gtfsZipUrl: String = com.example.data.local.PreferencesManager.DEFAULT_GTFS_ZIP_URL,
    val siriSoapUrl: String = com.example.data.local.PreferencesManager.DEFAULT_SIRI_URL,
    val queryTypeParam: String = com.example.data.local.PreferencesManager.DEFAULT_QUERY_TYPE,
    val githubRepo: String = com.example.data.local.PreferencesManager.DEFAULT_GITHUB_REPO,
    val githubTag: String = com.example.data.local.PreferencesManager.DEFAULT_GITHUB_TAG,
    val lastGtfsSyncTimestamp: Long = 0L,
    // Arrêt non desservi ("Cet arrêt n'est pas desservi...")
    val isStopNotServed: Boolean = false,
    val notServedMessage: String? = null,
    val notServedEntries: List<NotServedEntry> = emptyList(),
    // Info Trafic en direct (?type=777 requete=infostrafic)
    val unreadTrafficAlertCount: Int = 0,
    val isTrafficLoading: Boolean = false,
    val trafficErrorMessage: String? = null,
    val trafficInfoPromptVisible: Boolean = false,
    // Mise à jour automatique GitHub (vérification + téléchargement Wi-Fi + installation APK)
    val appUpdateState: AppUpdateState = AppUpdateState.Idle,
    val updatePromptVisible: Boolean = false,
    val isWifiConnected: Boolean = false,
    val usageStatsEnabled: Boolean = true,
    // Contenu / notes de version de la version actuelle
    val currentVersionRelease: GitHubReleaseInfo? = null,
    val isLoadingCurrentVersionNotes: Boolean = false,
    val currentVersionNotesError: String? = null,
    // Récap de l'année façon Spotify Wrapped (100 % local)
    val currentYear: Int = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR),
    val isDecemberRecapBannerVisible: Boolean = false,
    val currentYearOpeningsCount: Int = 0,
    val currentYearFavoriteLine: RankedLineStat? = null,
    val availableRecapYears: List<YearlyRecapIndexItem> = emptyList(),
    val activeRecapPresentation: YearlyRecapPresentation? = null
)

class TransitBoardViewModel(
    private val repository: IdelisRepository,
    private val preferencesManager: PreferencesManager? = null,
    private val yearlyRecapManager: YearlyRecapManager? = repository.appContext?.let { YearlyRecapManager(it) }
) : ViewModel() {

    private val initialShowWelcome: Boolean =
        preferencesManager?.shouldShowWelcomeOnLaunch() == true

    private val initialStopOnLaunch: GtfsStop = resolveInitialStopSync()

    private fun resolveInitialStopSync(): GtfsStop {
        preferencesManager?.getLastSelectedStopSnapshot()?.let { return it }
        val savedId = preferencesManager?.getLastSelectedStopId()?.takeIf { it.isNotBlank() }
        val targetId = savedId ?: preferencesManager?.getFavoriteStopIds()?.firstOrNull()
        if (!targetId.isNullOrBlank()) {
            com.example.data.local.GtfsDatabaseSeeder.INITIAL_STOPS
                .firstOrNull { it.stopId == targetId }
                ?.let { return it }
            if (targetId == "WEB_Bosquet" || targetId == "ID_BOSQUET") {
                return IdelisRepository.DEFAULT_INITIAL_STOP
            }
            if (targetId.startsWith("WEB_")) {
                val clean = targetId.removePrefix("WEB_").replace('_', ' ').trim()
                return GtfsStop(
                    stopId = targetId,
                    stopName = clean.ifBlank { "Arrêt Idelis" },
                    stopDesc = "Arrêt réseau idelis.fr",
                    parentStation = targetId.removePrefix("WEB_").trim()
                )
            }
        }
        return IdelisRepository.DEFAULT_INITIAL_STOP
    }

    private val _uiState = MutableStateFlow(
        TransitBoardUiState(
            showWelcomeScreen = initialShowWelcome,
            selectedStop = initialStopOnLaunch,
            isLoading = !initialShowWelcome,
            isDarkTheme = preferencesManager?.isDarkThemeEnabled() ?: false,
            themeMode = preferencesManager?.getThemeMode() ?: ThemeMode.SYSTEM,
            primaryColorMode = preferencesManager?.getPrimaryColorMode() ?: PrimaryColorMode.APP_DEFAULT,
            inAppRefreshFrequency = preferencesManager?.getInAppRefreshFrequency() ?: InAppRefreshFrequency.EVERY_1_MIN,
            widgetRefreshFrequency = preferencesManager?.getWidgetRefreshFrequency() ?: WidgetRefreshFrequency.EVERY_15_MIN,
            widgetLocationFrequency = preferencesManager?.getWidgetLocationFrequency() ?: WidgetLocationFrequency.EVERY_15_MIN,
            gtfsSyncFrequency = preferencesManager?.getGtfsSyncFrequency() ?: GtfsSyncFrequency.DAILY_ON_OPEN,
            trafficRefreshFrequency = preferencesManager?.getTrafficRefreshFrequency() ?: TrafficRefreshFrequency.EVERY_2_HOURS,
            trafficNotificationsEnabled = preferencesManager?.isTrafficNotificationsEnabled() ?: false,
            widgetUpdateNotificationsEnabled = preferencesManager?.isWidgetUpdateNotificationsEnabled() ?: true,
            lastTrafficRefreshTimestamp = preferencesManager?.getLastTrafficRefreshTimestamp() ?: 0L,
            appUpdateCheckFrequency = preferencesManager?.getAppUpdateCheckFrequency() ?: AppUpdateCheckFrequency.DAILY_ON_OPEN,
            updateNetworkMode = preferencesManager?.getUpdateNetworkMode() ?: UpdateNetworkMode.WIFI_AND_CELLULAR,
            secondsUntilRefresh = (preferencesManager?.getInAppRefreshFrequency() ?: InAppRefreshFrequency.EVERY_1_MIN).intervalSeconds,
            isSimulationMode = preferencesManager?.isSimulationModeEnabled() ?: true,
            isAutoRefreshPaused = preferencesManager?.isAutoRefreshPaused() ?: false,
            isPeriodicSyncEnabled = preferencesManager?.isPeriodicSyncEnabled() ?: true,
            favoriteStopIds = preferencesManager?.getFavoriteStopIds() ?: emptySet(),
            recentStopIds = preferencesManager?.getRecentStopIds() ?: emptyList(),
            webMonitoringUrl = preferencesManager?.getWebMonitoringUrl() ?: com.example.data.local.PreferencesManager.DEFAULT_WEB_URL,
            gtfsZipUrl = preferencesManager?.getGtfsZipUrl() ?: com.example.data.local.PreferencesManager.DEFAULT_GTFS_ZIP_URL,
            siriSoapUrl = preferencesManager?.getSiriSoapUrl() ?: com.example.data.local.PreferencesManager.DEFAULT_SIRI_URL,
            queryTypeParam = preferencesManager?.getQueryTypeParam() ?: com.example.data.local.PreferencesManager.DEFAULT_QUERY_TYPE,
            githubRepo = preferencesManager?.getGithubRepo() ?: com.example.data.local.PreferencesManager.DEFAULT_GITHUB_REPO,
            githubTag = preferencesManager?.getGithubTag() ?: com.example.data.local.PreferencesManager.DEFAULT_GITHUB_TAG,
            lastGtfsSyncTimestamp = preferencesManager?.getLastGtfsSyncTimestamp() ?: 0L,
            activePeriod = repository.getCurrentPeriod(),
            usageStatsEnabled = preferencesManager?.isUsageStatsEnabled() ?: true,
            currentVersionRelease = null
        )
    )
    val uiState: StateFlow<TransitBoardUiState> = _uiState.asStateFlow()

    private var tickerJob: Job? = null
    private var periodicSyncJob: Job? = null
    private var trafficRefreshJob: Job? = null
    private var webSearchJob: Job? = null
    private var updateJob: Job? = null
    private var currentVersionNotesJob: Job? = null
    private var refreshJob: Job? = null
    private var downloadDataJob: Job? = null
    private var gtfsSyncJob: Job? = null
    private var welcomeJob: Job? = null
    private var usageStatsPingJob: Job? = null
    private var routeDetailLoadJob: Job? = null

    @Volatile
    private var initialDeparturesRequested: Boolean = false

    @Volatile
    private var initialPurgeScheduled: Boolean = false

    @Volatile
    private var lastComplementaryLoadAtMs: Long = 0L

    @Volatile
    private var isTrafficRefreshInProgress: Boolean = false

    @Volatile
    private var isTrafficMenuCurrentlyOpen: Boolean = false

    @Volatile
    private var pendingExternalStopSelection: Boolean = false

    @Volatile
    private var isAppInForeground: Boolean = true

    @Volatile
    private var backgroundedAtMs: Long = 0L

    @Volatile
    private var lastDeparturesRefreshCompletedAtMs: Long = 0L

    @Volatile
    private var remainingRefreshSeconds: Int =
        (preferencesManager?.getInAppRefreshFrequency() ?: InAppRefreshFrequency.EVERY_1_MIN).intervalSeconds

    private val stopUiCache = ConcurrentHashMap<String, Pair<Long, DeparturesResult>>()

    @Volatile
    private var sessionOpenRecorded: Boolean = false

    private val hiddenDecemberRecapYears = ConcurrentHashMap.newKeySet<Int>()

    companion object {
        private const val STOP_UI_CACHE_TTL_MS = 90_000L
        private const val FOREGROUND_REFRESH_MIN_BG_MS = 2_000L
        private const val RECAP_NEW_OPENING_MIN_BG_MS = 5 * 60_000L
    }

    init {
        loadStops()
        startAutoRefreshTicker()
        startPeriodicSyncJob()
        startTrafficRefreshJob()
        viewModelScope.launch(Dispatchers.IO) {
            syncTrafficBackgroundSchedule()
        }
        if (!initialShowWelcome) {
            sessionOpenRecorded = true
            recordAppOpenOffMain(initialStopOnLaunch)
        } else {
            refreshRecapSummaryOffMain()
        }

        if (initialShowWelcome) {
            // Premier lancement : tout télécharger proprement pendant l'écran de bienvenue
            startWelcomeDownload()
        } else {
            // Lancement rapide : afficher immédiatement les derniers passages en cache pendant l'actualisation en direct
            viewModelScope.launch {
                repository.hydrateMetadataFromDiskIfNeeded()
                val targetStop = initialStopOnLaunch
                if (!pendingExternalStopSelection &&
                    _uiState.value.selectedStop?.stopId == targetStop.stopId &&
                    _uiState.value.departures.isEmpty()
                ) {
                    val cached = repository.loadCachedDeparturesSnapshot(targetStop.stopId, targetStop)
                    if (cached != null && (cached.departures.isNotEmpty() || cached.isStopNotServed)) {
                        _uiState.update { current ->
                            if (current.selectedStop?.stopId == targetStop.stopId && current.departures.isEmpty()) {
                                val filter = current.selectedLineFilter
                                val filtered = if (filter != null) {
                                    cached.departures.filter { it.lineRef.equals(filter, ignoreCase = true) }
                                } else {
                                    cached.departures
                                }
                                current.copy(
                                    departures = cached.departures,
                                    filteredDepartures = filtered,
                                    availableLines = cached.departures.map { it.lineRef }.distinct(),
                                    isLoading = false,
                                    isDeparturesLoading = true,
                                    isOfflineFallback = false,
                                    isTheoreticalFallback = cached.isTheoreticalFallback,
                                    isStopNotServed = cached.isStopNotServed,
                                    notServedMessage = cached.notServedMessage,
                                    statusMessage = cached.statusMessage
                                )
                            } else {
                                current
                            }
                        }
                    }
                }
                if (!initialDeparturesRequested && !pendingExternalStopSelection && _uiState.value.selectedStop != null) {
                    initialDeparturesRequested = true
                    refreshDepartures(isManual = false, forceRefresh = false)
                }
            }
            // Hydrater immédiatement en arrière-plan (snapshot binaire ~15ms) sans bloquer le direct
            // afin que les retards et les horaires aux prochains arrêts soient prêts dès l'ouverture.
            viewModelScope.launch(Dispatchers.IO) {
                repository.hydrateScheduleAndStopsFromDiskIfNeeded()
                reenrichCurrentDeparturesInPlace()
            }
            // Différer les synchronisations réseau et tâches secondaires pour laisser le direct s'afficher en priorité
            viewModelScope.launch {
                delay(800L)
                refreshJob?.join()
                yield()
                val cachedRelease = withContext(Dispatchers.IO) {
                    preferencesManager?.getCachedCurrentVersionRelease(BuildConfig.VERSION_NAME)
                }
                if (cachedRelease != null) {
                    _uiState.update { current ->
                        if (current.currentVersionRelease == null) {
                            current.copy(currentVersionRelease = cachedRelease)
                        } else {
                            current
                        }
                    }
                }
                downloadDataOnLaunch()
                delay(750L)
                loadComplementaryData(includeTrafficAutoRefresh = true)
                checkForAppUpdateOnLaunch()
                loadCurrentVersionReleaseNotes(forceRefresh = false)
                sendDailyUsageStatsPingOnLaunch()
            }
        }
    }

    private suspend fun reenrichCurrentDeparturesInPlace() {
        val snapshot = _uiState.value
        if (snapshot.departures.isEmpty() && snapshot.notServedEntries.isEmpty()) {
            if (snapshot.selectedDepartureForRouteDetail != null) {
                refreshOpenRouteDetailOffMain(stillLoading = false)
            }
            return
        }
        val computed = withContext(Dispatchers.Default) {
            val reenriched = repository.reenrichDeparturesWithCurrentCaches(snapshot.departures, snapshot.selectedStop)
            val currentFilter = snapshot.selectedLineFilter
            val reenrichedFiltered = if (currentFilter != null) {
                reenriched.filter { it.lineRef.equals(currentFilter, ignoreCase = true) }
            } else {
                reenriched
            }
            val reenrichedNotServed = repository.reenrichNotServedEntriesWithCurrentCaches(snapshot.notServedEntries)
            Triple(reenriched, reenrichedFiltered, reenrichedNotServed)
        }
        var hasOpenRouteDetail = false
        _uiState.update { current ->
            hasOpenRouteDetail = current.selectedDepartureForRouteDetail != null
            if (current.departures == snapshot.departures &&
                current.notServedEntries == snapshot.notServedEntries &&
                current.selectedLineFilter == snapshot.selectedLineFilter
            ) {
                val refreshedOpenDep = current.selectedDepartureForRouteDetail?.let { prevOpen ->
                    computed.first.firstOrNull { it.id == prevOpen.id } ?: prevOpen
                }
                current.copy(
                    departures = computed.first,
                    filteredDepartures = computed.second,
                    notServedEntries = computed.third,
                    selectedDepartureForRouteDetail = refreshedOpenDep
                )
            } else {
                current
            }
        }
        if (hasOpenRouteDetail) {
            refreshOpenRouteDetailOffMain(stillLoading = false)
        }
    }

    fun startWelcomeDownload() {
        if (welcomeJob?.isActive == true) return
        welcomeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDownloadingData = true,
                    isGtfsSyncing = true,
                    welcomeState = WelcomeDownloadState(
                        isRunning = true,
                        isCompleted = false,
                        hasPartialError = false,
                        errorMessage = null,
                        progress = 0.08f,
                        currentStepText = "Téléchargement des lignes et icônes officielles..."
                    )
                )
            }

            repository.hydrateMetadataFromDiskIfNeeded()

            fun updateWelcomeStep(
                routesDone: Boolean? = null,
                stopsDone: Boolean? = null,
                gtfsDone: Boolean? = null,
                departuresDone: Boolean? = null,
                stepText: String? = null
            ) {
                _uiState.update { state ->
                    val prev = state.welcomeState
                    val r = routesDone ?: prev.routesDone
                    val s = stopsDone ?: prev.stopsDone
                    val g = gtfsDone ?: prev.gtfsDone
                    val d = departuresDone ?: prev.departuresDone
                    val computedProgress = 0.08f +
                        (if (r) 0.22f else 0f) +
                        (if (s) 0.22f else 0f) +
                        (if (g) 0.30f else 0f) +
                        (if (d) 0.18f else 0f)
                    state.copy(
                        welcomeState = prev.copy(
                            routesDone = r,
                            stopsDone = s,
                            gtfsDone = g,
                            departuresDone = d,
                            progress = computedProgress.coerceIn(0f, 1f),
                            currentStepText = stepText ?: prev.currentStepText
                        )
                    )
                }
            }

            var routesErr: Throwable? = null
            var stopsErr: Throwable? = null
            var gtfsReport: com.example.data.model.GtfsSyncReport? = null
            var departuresErr: String? = null

            try {
                coroutineScope {
                    val routesDeferred = async {
                        val rDeferred = async { repository.syncOfficialRoutesForSetup(forceRefresh = false) }
                        val iDeferred = async { repository.syncLineIconsForSetup(forceRefresh = false) }
                        val err = rDeferred.await() ?: iDeferred.await()
                        updateWelcomeStep(
                            routesDone = true,
                            stepText = "Synchronisation des arrêts du réseau..."
                        )
                        err
                    }
                    val stopsDeferred = async {
                        val err = repository.syncStopsCacheForSetup(forceRefresh = false)
                        updateWelcomeStep(
                            stopsDone = true,
                            stepText = "Téléchargement des horaires complets (GTFS)..."
                        )
                        err
                    }
                    val periodDeferred = async {
                        repository.refreshCurrentPeriodFromWeb(forceRefresh = false)
                    }
                    val gtfsDeferred = async {
                        val report = repository.syncGtfsZipArchive(
                            _uiState.value.gtfsZipUrl,
                            isFirstSync = true
                        )
                        if (report.success) {
                            val now = System.currentTimeMillis()
                            preferencesManager?.saveLastGtfsSyncTimestamp(now)
                            _uiState.update {
                                it.copy(
                                    lastGtfsSyncTimestamp = now,
                                    gtfsSyncReport = report,
                                    activePeriod = repository.getCurrentPeriod(),
                                    worksNotes = repository.getWorksAlerts()
                                )
                            }
                        } else {
                            _uiState.update { it.copy(gtfsSyncReport = report) }
                        }
                        updateWelcomeStep(
                            gtfsDone = true,
                            stepText = "Chargement des prochains bus..."
                        )
                        report
                    }
                    val departuresDeferred = async {
                        if (!initialDeparturesRequested && _uiState.value.selectedStop != null) {
                            initialDeparturesRequested = true
                            refreshDepartures(isManual = false, forceRefresh = false)
                            refreshJob?.join()
                        }
                        updateWelcomeStep(departuresDone = true)
                        _uiState.value.departuresErrorMessage
                    }

                    routesErr = routesDeferred.await()
                    stopsErr = stopsDeferred.await()
                    periodDeferred.await()
                    gtfsReport = gtfsDeferred.await()
                    departuresErr = departuresDeferred.await()
                }
            } catch (e: Exception) {
                e.rethrowIfCancellation()
                routesErr = routesErr ?: e
            }

            reenrichCurrentDeparturesInPlace()

            val firstFailure = routesErr ?: stopsErr
            val gtfsErrorMsg = gtfsReport?.takeIf { !it.success }?.errorMessage
            val hasPartialError = firstFailure != null || gtfsErrorMsg != null || !departuresErr.isNullOrBlank()
            val errorText = when {
                firstFailure != null -> NetworkErrorHelper.formatError(
                    firstFailure,
                    fallback = "Certaines données réseau n'ont pas pu être téléchargées."
                )
                !gtfsErrorMsg.isNullOrBlank() -> gtfsErrorMsg
                !departuresErr.isNullOrBlank() -> departuresErr
                else -> null
            }

            if (!hasPartialError) {
                preferencesManager?.setWelcomeCompleted(true)
            }

            _uiState.update {
                it.copy(
                    isDownloadingData = false,
                    isGtfsSyncing = false,
                    downloadStatus = if (hasPartialError) errorText else "Données Idelis prêtes",
                    activePeriod = repository.getCurrentPeriod(),
                    worksNotes = repository.getWorksAlerts(),
                    welcomeState = it.welcomeState.copy(
                        isRunning = false,
                        isCompleted = true,
                        hasPartialError = hasPartialError,
                        errorMessage = errorText,
                        progress = 1f,
                        currentStepText = if (hasPartialError) {
                            "Téléchargement terminé avec avertissements"
                        } else {
                            "Tout est prêt !"
                        },
                        routesDone = routesErr == null,
                        stopsDone = stopsErr == null,
                        gtfsDone = gtfsReport?.success == true,
                        departuresDone = departuresErr == null
                    )
                )
            }

            // Lancer les tâches secondaires discrètement une fois les données principales chargées
            loadComplementaryData(includeTrafficAutoRefresh = true)
            checkForAppUpdateOnLaunch()
            loadCurrentVersionReleaseNotes(forceRefresh = false)
            sendDailyUsageStatsPingOnLaunch()
        }
    }

    fun completeWelcomeScreen() {
        preferencesManager?.setWelcomeCompleted(true)
        _uiState.update { it.copy(showWelcomeScreen = false) }
        if (!sessionOpenRecorded) {
            sessionOpenRecorded = true
            recordAppOpenOffMain(_uiState.value.selectedStop)
        }
        val state = _uiState.value
        if (state.selectedStop != null &&
            state.departures.isEmpty() &&
            !state.isStopNotServed &&
            !state.isDeparturesLoading &&
            refreshJob?.isActive != true
        ) {
            initialDeparturesRequested = true
            refreshDepartures(isManual = false, forceRefresh = false)
        }
    }

    fun retryWelcomeDownload() {
        welcomeJob?.cancel()
        initialDeparturesRequested = false
        startWelcomeDownload()
    }

    private fun sendDailyUsageStatsPingOnLaunch() {
        val pm = preferencesManager ?: return
        if (!pm.isUsageStatsEnabled()) return
        usageStatsPingJob?.cancel()
        usageStatsPingJob = viewModelScope.launch {
            repository.usageStatsPingService.pingIfDue(pm)
        }
    }

    private fun checkForAppUpdateOnLaunch() {
        val freq = _uiState.value.appUpdateCheckFrequency
        if (freq == AppUpdateCheckFrequency.NEVER) return
        val lastCheck = preferencesManager?.getLastAppUpdateCheckTimestamp() ?: 0L
        val now = System.currentTimeMillis()
        if (now - lastCheck >= freq.intervalMs) {
            checkForAppUpdate(autoDownloadAllowed = true, manualCheck = false)
        }
    }

    private fun downloadDataOnLaunch() {
        downloadDataJob?.cancel()
        downloadDataJob = viewModelScope.launch {
            val gtfsFreq = _uiState.value.gtfsSyncFrequency
            val lastDownload = preferencesManager?.getLastGtfsSyncTimestamp() ?: 0L
            val isFirstDownload = lastDownload == 0L
            val now = System.currentTimeMillis()
            val shouldSyncGtfsNow = isFirstDownload ||
                (gtfsFreq != GtfsSyncFrequency.NEVER && gtfsFreq.intervalMs > 0L && now - lastDownload >= gtfsFreq.intervalMs)

            _uiState.update { it.copy(isDownloadingData = true, downloadStatus = "Vérification des données Idelis...") }
            // Éviter de télécharger gtfs.zip deux fois si triggerGtfsZipSync va s'en charger juste après
            val result = repository.downloadOpenDataOnLaunch(
                forceRefresh = false,
                skipGtfsZip = shouldSyncGtfsNow
            )
            val snapshot = _uiState.value
            val reenrichedTriple = withContext(Dispatchers.Default) {
                val reenriched = repository.reenrichDeparturesWithCurrentCaches(snapshot.departures, snapshot.selectedStop)
                val currentFilter = snapshot.selectedLineFilter
                val reenrichedFiltered = if (currentFilter != null) {
                    reenriched.filter { it.lineRef.equals(currentFilter, ignoreCase = true) }
                } else {
                    reenriched
                }
                val reenrichedNotServed = repository.reenrichNotServedEntriesWithCurrentCaches(snapshot.notServedEntries)
                Triple(reenriched, reenrichedFiltered, reenrichedNotServed)
            }
            _uiState.update { current ->
                val sameInputs = current.departures == snapshot.departures &&
                    current.selectedStop?.stopId == snapshot.selectedStop?.stopId &&
                    current.selectedLineFilter == snapshot.selectedLineFilter &&
                    current.notServedEntries == snapshot.notServedEntries
                val reenriched = if (sameInputs) {
                    reenrichedTriple.first
                } else {
                    repository.reenrichDeparturesWithCurrentCaches(current.departures, current.selectedStop)
                }
                val reenrichedFiltered = if (sameInputs) {
                    reenrichedTriple.second
                } else {
                    val currentFilter = current.selectedLineFilter
                    if (currentFilter != null) {
                        reenriched.filter { it.lineRef.equals(currentFilter, ignoreCase = true) }
                    } else {
                        reenriched
                    }
                }
                val reenrichedNotServed = if (sameInputs) {
                    reenrichedTriple.third
                } else {
                    repository.reenrichNotServedEntriesWithCurrentCaches(current.notServedEntries)
                }
                current.selectedStop?.stopId?.let { stopId ->
                    stopUiCache[stopId]?.let { (_, cachedRes) ->
                        stopUiCache[stopId] = System.currentTimeMillis() to cachedRes.copy(
                            departures = reenriched,
                            notServedEntries = reenrichedNotServed
                        )
                    }
                }
                val refreshedOpenDep = current.selectedDepartureForRouteDetail?.let { prevOpen ->
                    reenriched.firstOrNull { it.id == prevOpen.id } ?: prevOpen
                }
                current.copy(
                    departures = reenriched,
                    filteredDepartures = reenrichedFiltered,
                    notServedEntries = reenrichedNotServed,
                    selectedDepartureForRouteDetail = refreshedOpenDep,
                    isDownloadingData = false,
                    downloadStatus = if (result.isSuccess) {
                        result.getOrNull() ?: "Données locales actives"
                    } else {
                        NetworkErrorHelper.formatError(
                            result.exceptionOrNull(),
                            fallback = "Synchronisation OpenData partielle (mode local actif)"
                        )
                    },
                    activePeriod = repository.getCurrentPeriod(),
                    worksNotes = repository.getWorksAlerts()
                )
            }
            val gtfsStillPending = shouldSyncGtfsNow && com.example.data.remote.GtfsScheduleIndex.current == null
            refreshOpenRouteDetailOffMain(stillLoading = gtfsStillPending)

            // Ne re-déclencher stop_monitoring que si aucun départ n'a encore été chargé au démarrage
            val stateAfter = _uiState.value
            if (isAppInForeground &&
                stateAfter.departures.isEmpty() &&
                !stateAfter.isStopNotServed &&
                stateAfter.lastUpdatedFormatted.isBlank() &&
                refreshJob?.isActive != true
            ) {
                refreshDepartures(isManual = false, forceRefresh = false)
            }

            if (shouldSyncGtfsNow) {
                triggerGtfsZipSync(isFirstSync = isFirstDownload, refreshAfter = false)
            }
        }
    }

    private fun loadStops() {
        viewModelScope.launch {
            repository.getAllStops().distinctUntilChanged().collectLatest { stops ->
                _uiState.update { current ->
                    val currentSelected = current.selectedStop
                    val defaultStop = if (currentSelected != null) {
                        val dbMatch = stops.firstOrNull { it.stopId == currentSelected.stopId }
                        if (dbMatch != null && (
                                (currentSelected.stopLat == 0.0 && dbMatch.stopLat != 0.0) ||
                                (currentSelected.parentStation.isNullOrBlank() && !dbMatch.parentStation.isNullOrBlank())
                            )
                        ) {
                            dbMatch
                        } else {
                            currentSelected
                        }
                    } else if (pendingExternalStopSelection) {
                        null
                    } else {
                        val savedStopId = preferencesManager?.getLastSelectedStopId()
                        stops.firstOrNull { it.stopId == savedStopId }
                            ?: stops.firstOrNull { current.favoriteStopIds.contains(it.stopId) }
                            ?: stops.firstOrNull { it.stopId == "WEB_Bosquet" }
                            ?: stops.firstOrNull { it.stopName.contains("Bosquet", true) }
                            ?: stops.firstOrNull()
                            ?: com.example.data.repository.IdelisRepository.DEFAULT_INITIAL_STOP
                    }
                    val initialRecentIds = if (defaultStop != null && current.recentStopIds.isEmpty()) {
                        preferencesManager?.addRecentStopId(defaultStop.stopId)
                            ?: listOf(defaultStop.stopId)
                    } else {
                        current.recentStopIds
                    }
                    current.copy(
                        allStops = stops,
                        selectedStop = defaultStop,
                        recentStopIds = initialRecentIds,
                        activePeriod = repository.getCurrentPeriod()
                    )
                }

                // Déclencher immédiatement le premier chargement des prochains bus (avant toute purge DB)
                if (!initialDeparturesRequested &&
                    !initialShowWelcome &&
                    !_uiState.value.showWelcomeScreen &&
                    !pendingExternalStopSelection &&
                    _uiState.value.selectedStop != null
                ) {
                    initialDeparturesRequested = true
                    refreshDepartures(isManual = false, forceRefresh = false)
                }

                if (!initialPurgeScheduled) {
                    initialPurgeScheduled = true
                    val favs = preferencesManager?.getFavoriteStopIds() ?: emptySet()
                    val recents = preferencesManager?.getRecentStopIds()?.toSet() ?: emptySet()
                    val keepIds = favs + recents
                    if (stops.any { !it.stopId.startsWith("WEB_") && !keepIds.contains(it.stopId) }) {
                        launch {
                            repository.purgeTheoreticalStops(keepIds)
                        }
                    }
                }
            }
        }
    }

    private fun loadComplementaryData(
        includeTrafficAutoRefresh: Boolean = true,
        forceReload: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        if (forceReload || _uiState.value.parkAndRides.isEmpty() || now - lastComplementaryLoadAtMs >= 60_000L) {
            lastComplementaryLoadAtMs = now
            viewModelScope.launch {
                val pr = repository.getParkAndRide()
                val bikes = repository.getIdeCycleStations()
                val fleet = repository.getFleetVehicles()

                _uiState.update {
                    it.copy(
                        parkAndRides = pr,
                        ideCycleStations = bikes,
                        fleetVehicles = fleet,
                        activePeriod = repository.getCurrentPeriod(),
                        worksNotes = repository.getWorksAlerts()
                    )
                }
            }
        }
        if (includeTrafficAutoRefresh) {
            val trafficFreq = _uiState.value.trafficRefreshFrequency
            if (trafficFreq != TrafficRefreshFrequency.NEVER && trafficFreq.intervalMs > 0L) {
                val lastCheck = preferencesManager?.getLastTrafficRefreshTimestamp() ?: 0L
                val isDue = now - lastCheck >= trafficFreq.intervalMs
                if (isDue || _uiState.value.trafficAlerts.isEmpty()) {
                    refreshTrafficAlerts(notifyIfNew = isDue, forceRefresh = false)
                }
            }
        }
    }

    /**
     * Exécute la requête POST https://www.idelis.fr/?type=777 (requete=infostrafic&requete_val[lignesfav]=0)
     * et remplace le contenu de la catégorie info par les alertes parsées (avec anti-spam).
     */
    fun refreshTrafficAlerts(notifyIfNew: Boolean = false, forceRefresh: Boolean = false) {
        if (isTrafficRefreshInProgress) return
        if (!forceRefresh) {
            val current = _uiState.value
            val ageMs = System.currentTimeMillis() - current.lastTrafficRefreshTimestamp
            if (current.trafficAlerts.isNotEmpty() && current.lastTrafficRefreshTimestamp > 0L && ageMs in 0L..60_000L) {
                return
            }
        }

        isTrafficRefreshInProgress = true
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(isTrafficLoading = true, trafficErrorMessage = null) }
                val result = repository.fetchLiveTrafficAlerts(forceRefresh = forceRefresh)
                if (result.isSuccess) {
                    val alerts = result.getOrNull().orEmpty()
                    val now = System.currentTimeMillis()
                    preferencesManager?.saveLastTrafficRefreshTimestamp(now)
                    TrafficAlertNotifier.processAlerts(
                        context = repository.appContext,
                        prefs = preferencesManager,
                        alerts = alerts,
                        allowNotification = notifyIfNew
                    )
                    val unreadCount = if (isTrafficMenuCurrentlyOpen) {
                        TrafficAlertNotifier.markAlertsAsRead(preferencesManager, alerts)
                        0
                    } else {
                        TrafficAlertNotifier.countUnreadAlerts(preferencesManager, alerts)
                    }
                    _uiState.update {
                        it.copy(
                            trafficAlerts = alerts,
                            unreadTrafficAlertCount = unreadCount,
                            activePeriod = repository.getCurrentPeriod(),
                            isTrafficLoading = false,
                            trafficErrorMessage = null,
                            lastTrafficRefreshTimestamp = now
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            activePeriod = repository.getCurrentPeriod(),
                            isTrafficLoading = false,
                            trafficErrorMessage = NetworkErrorHelper.formatError(
                                result.exceptionOrNull(),
                                fallback = "Impossible de récupérer les infos trafic sur idelis.fr."
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                e.rethrowIfCancellation()
                _uiState.update {
                    it.copy(
                        activePeriod = repository.getCurrentPeriod(),
                        isTrafficLoading = false,
                        trafficErrorMessage = NetworkErrorHelper.formatError(
                            e,
                            fallback = "Impossible de récupérer les infos trafic sur idelis.fr."
                        )
                    )
                }
            } finally {
                isTrafficRefreshInProgress = false
            }
        }
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(currentTab = tab) }
        if (tab == AppTab.FLEET || tab == AppTab.MOBILITY) {
            loadComplementaryData(includeTrafficAutoRefresh = false)
        } else if (tab == AppTab.ALERTS) {
            refreshTrafficAlerts(notifyIfNew = false, forceRefresh = false)
        }
    }

    fun setRequestorRef(newRef: String) {
        _uiState.update { it.copy(requestorRef = newRef.trim()) }
        refreshDepartures(isManual = false, forceRefresh = true)
    }

    fun syncStopsFromExploreApi() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, syncSuccessMessage = null) }
            val result = repository.downloadOpenDataOnLaunch(forceRefresh = true)
            _uiState.update {
                it.copy(
                    isLoading = false,
                    syncSuccessMessage = if (result.isSuccess) {
                        result.getOrNull() ?: "Données synchronisées avec succès."
                    } else {
                        NetworkErrorHelper.formatError(
                            result.exceptionOrNull(),
                            fallback = "Échec de la synchronisation des données Idelis."
                        )
                    },
                    activePeriod = repository.getCurrentPeriod(),
                    worksNotes = repository.getWorksAlerts()
                )
            }
            refreshDepartures(isManual = false, forceRefresh = true)
        }
    }

    fun toggleDarkTheme() {
        val next = if (_uiState.value.themeMode == ThemeMode.DARK) ThemeMode.LIGHT else ThemeMode.DARK
        setThemeMode(next)
    }

    fun setThemeMode(mode: ThemeMode) {
        preferencesManager?.saveThemeMode(mode)
        _uiState.update { it.copy(themeMode = mode, isDarkTheme = mode == ThemeMode.DARK) }
    }

    fun setPrimaryColorMode(mode: PrimaryColorMode) {
        preferencesManager?.savePrimaryColorMode(mode)
        _uiState.update { it.copy(primaryColorMode = mode) }
    }

    fun setInAppRefreshFrequency(freq: InAppRefreshFrequency) {
        preferencesManager?.saveInAppRefreshFrequency(freq)
        remainingRefreshSeconds = freq.intervalSeconds
        _uiState.update {
            it.copy(
                inAppRefreshFrequency = freq,
                isAutoRefreshPaused = freq == InAppRefreshFrequency.ON_OPEN_OR_STOP_CHANGE,
                secondsUntilRefresh = freq.intervalSeconds
            )
        }
        startAutoRefreshTicker()
    }

    fun setWidgetRefreshFrequency(freq: WidgetRefreshFrequency) {
        preferencesManager?.saveWidgetRefreshFrequency(freq)
        _uiState.update { it.copy(widgetRefreshFrequency = freq) }
        repository.appContext?.let { IdelisAppWidgetProvider.refreshAllWidgets(it) }
    }

    fun setWidgetLocationFrequency(freq: WidgetLocationFrequency) {
        preferencesManager?.saveWidgetLocationFrequency(freq)
        _uiState.update { it.copy(widgetLocationFrequency = freq) }
        repository.appContext?.let { IdelisAppWidgetProvider.refreshAllWidgets(it) }
    }

    fun setGtfsSyncFrequency(freq: GtfsSyncFrequency) {
        preferencesManager?.saveGtfsSyncFrequency(freq)
        _uiState.update {
            it.copy(
                gtfsSyncFrequency = freq,
                isPeriodicSyncEnabled = freq != GtfsSyncFrequency.NEVER
            )
        }
        startPeriodicSyncJob()
    }

    fun setTrafficRefreshFrequency(freq: TrafficRefreshFrequency) {
        preferencesManager?.saveTrafficRefreshFrequency(freq)
        _uiState.update { it.copy(trafficRefreshFrequency = freq) }
        startTrafficRefreshJob()
        syncTrafficBackgroundSchedule()
    }

    fun setTrafficNotificationsEnabled(enabled: Boolean) {
        preferencesManager?.setTrafficNotificationsEnabled(enabled)
        _uiState.update { it.copy(trafficNotificationsEnabled = enabled) }
        if (enabled && preferencesManager != null && !preferencesManager.hasTrafficBaselineInitialized()) {
            val currentAlerts = _uiState.value.trafficAlerts
            if (currentAlerts.isNotEmpty()) {
                preferencesManager.saveKnownTrafficAlertKeys(
                    currentAlerts.map { TrafficAlertNotifier.alertFingerprint(it) }.toSet()
                )
                preferencesManager.setTrafficBaselineInitialized(true)
            } else {
                // Établir la baseline silencieusement pour n'envoyer que les futures nouvelles infos
                refreshTrafficAlerts(notifyIfNew = false, forceRefresh = false)
            }
        }
        syncTrafficBackgroundSchedule()
    }

    fun setWidgetUpdateNotificationsEnabled(enabled: Boolean) {
        preferencesManager?.setWidgetUpdateNotificationsEnabled(enabled)
        _uiState.update { it.copy(widgetUpdateNotificationsEnabled = enabled) }
    }

    fun setTrafficMenuOpen(isOpen: Boolean) {
        isTrafficMenuCurrentlyOpen = isOpen
        if (isOpen) {
            markTrafficAlertsAsRead()
        }
    }

    fun markTrafficAlertsAsRead() {
        val currentAlerts = _uiState.value.trafficAlerts
        if (currentAlerts.isNotEmpty()) {
            TrafficAlertNotifier.markAlertsAsRead(preferencesManager, currentAlerts)
        }
        _uiState.update { it.copy(unreadTrafficAlertCount = 0) }
    }

    fun openTrafficInfoFromNotification() {
        _uiState.update { it.copy(trafficInfoPromptVisible = true) }
    }

    fun consumeTrafficInfoPrompt() {
        _uiState.update { it.copy(trafficInfoPromptVisible = false) }
    }

    private fun syncTrafficBackgroundSchedule() {
        val ctx = repository.appContext ?: return
        val prefs = preferencesManager ?: return
        TrafficAlertSyncReceiver.scheduleOrCancel(ctx, prefs)
    }

    private fun startTrafficRefreshJob() {
        trafficRefreshJob?.cancel()
        val freq = _uiState.value.trafficRefreshFrequency
        if (freq == TrafficRefreshFrequency.NEVER || freq.intervalMs <= 0L) {
            return
        }
        trafficRefreshJob = viewModelScope.launch {
            while (isActive) {
                val intervalMs = _uiState.value.trafficRefreshFrequency.intervalMs
                if (intervalMs <= 0L) break
                delay(intervalMs)
                if (_uiState.value.trafficRefreshFrequency != TrafficRefreshFrequency.NEVER) {
                    refreshTrafficAlerts(notifyIfNew = true)
                }
            }
        }
    }

    fun setAppUpdateCheckFrequency(freq: AppUpdateCheckFrequency) {
        preferencesManager?.saveAppUpdateCheckFrequency(freq)
        _uiState.update { it.copy(appUpdateCheckFrequency = freq) }
    }

    fun setUpdateNetworkMode(mode: UpdateNetworkMode) {
        preferencesManager?.saveUpdateNetworkMode(mode)
        _uiState.update { it.copy(updateNetworkMode = mode) }
    }

    fun setUsageStatsEnabled(enabled: Boolean) {
        preferencesManager?.setUsageStatsEnabled(enabled)
        _uiState.update { it.copy(usageStatsEnabled = enabled) }
        if (!enabled) {
            usageStatsPingJob?.cancel()
        }
    }

    fun exportBackupJson(): String {
        val recapObj = yearlyRecapManager?.exportBackupJsonObject()
        return preferencesManager?.exportBackupJson(yearlyRecapJson = recapObj) ?: "{}"
    }

    fun importBackupJson(json: String) {
        val pm = preferencesManager ?: return
        var restoredRecap = false
        val result = pm.importBackupJson(json) { recapObj ->
            restoredRecap = yearlyRecapManager?.importBackupJsonObject(recapObj) == true
            restoredRecap
        }
        if (result.isSuccess) {
            val count = result.getOrDefault(0)
            val theme = pm.getThemeMode()
            val primaryColor = pm.getPrimaryColorMode()
            val inAppFreq = pm.getInAppRefreshFrequency()
            val widgetFreq = pm.getWidgetRefreshFrequency()
            val widgetLocFreq = pm.getWidgetLocationFrequency()
            val gtfsFreq = pm.getGtfsSyncFrequency()
            val trafficFreq = pm.getTrafficRefreshFrequency()
            val trafficNotifEnabled = pm.isTrafficNotificationsEnabled()
            val widgetNotifEnabled = pm.isWidgetUpdateNotificationsEnabled()
            val updateFreq = pm.getAppUpdateCheckFrequency()
            val networkMode = pm.getUpdateNetworkMode()
            val webUrl = pm.getWebMonitoringUrl()
            val gtfsUrl = pm.getGtfsZipUrl()
            val siriUrl = pm.getSiriSoapUrl()
            val queryParam = pm.getQueryTypeParam()
            val ghRepo = pm.getGithubRepo()
            val ghTag = pm.getGithubTag()
            val favs = pm.getFavoriteStopIds()

            repository.webScraperService.customBaseUrl = webUrl
            repository.webScraperService.customQueryParam = queryParam
            repository.siriService.customEndpoint = siriUrl

            remainingRefreshSeconds = inAppFreq.intervalSeconds
            hiddenDecemberRecapYears.clear()
            pm.getHiddenDecemberRecapYears().forEach { yearStr ->
                yearStr.toIntOrNull()?.let { hiddenDecemberRecapYears.add(it) }
            }
            val message = if (restoredRecap) {
                "Sauvegarde restaurée ($count favori(s), paramètres et récaps appliqués)"
            } else {
                "Sauvegarde restaurée ($count favori(s), paramètres appliqués)"
            }
            _uiState.update {
                it.copy(
                    themeMode = theme,
                    isDarkTheme = theme == ThemeMode.DARK,
                    primaryColorMode = primaryColor,
                    inAppRefreshFrequency = inAppFreq,
                    isAutoRefreshPaused = inAppFreq == InAppRefreshFrequency.ON_OPEN_OR_STOP_CHANGE,
                    secondsUntilRefresh = inAppFreq.intervalSeconds,
                    widgetRefreshFrequency = widgetFreq,
                    widgetLocationFrequency = widgetLocFreq,
                    gtfsSyncFrequency = gtfsFreq,
                    isPeriodicSyncEnabled = gtfsFreq != GtfsSyncFrequency.NEVER,
                    trafficRefreshFrequency = trafficFreq,
                    trafficNotificationsEnabled = trafficNotifEnabled,
                    widgetUpdateNotificationsEnabled = widgetNotifEnabled,
                    appUpdateCheckFrequency = updateFreq,
                    updateNetworkMode = networkMode,
                    webMonitoringUrl = webUrl,
                    gtfsZipUrl = gtfsUrl,
                    siriSoapUrl = siriUrl,
                    queryTypeParam = queryParam,
                    githubRepo = ghRepo,
                    githubTag = ghTag,
                    favoriteStopIds = favs,
                    recentStopIds = pm.getRecentStopIds(),
                    usageStatsEnabled = pm.isUsageStatsEnabled(),
                    backupRestoreMessage = message,
                    isBackupError = false
                )
            }
            refreshRecapSummaryOffMain()
            startAutoRefreshTicker()
            startPeriodicSyncJob()
            startTrafficRefreshJob()
            syncTrafficBackgroundSchedule()
            pm.getLastSelectedStopId()?.let { selectStopById(it) } ?: refreshDepartures()
            repository.appContext?.let { IdelisAppWidgetProvider.refreshAllWidgets(it) }
        } else {
            _uiState.update {
                it.copy(
                    backupRestoreMessage = "Échec de l'import : ${result.exceptionOrNull()?.localizedMessage ?: "JSON invalide"}",
                    isBackupError = true
                )
            }
        }
    }

    fun clearBackupRestoreMessage() {
        _uiState.update { it.copy(backupRestoreMessage = null, isBackupError = false) }
    }

    fun toggleFavoriteStop(stopId: String) {
        val current = _uiState.value.favoriteStopIds.toMutableSet()
        if (current.contains(stopId)) {
            current.remove(stopId)
        } else {
            current.add(stopId)
        }
        preferencesManager?.saveFavoriteStopIds(current)
        _uiState.update { it.copy(favoriteStopIds = current) }
    }

    /**
     * Permet d'ajouter ou de retirer des favoris un arrêt reçu par requête de recherche/autocomplétion.
     * Enregistre l'arrêt dans la base et met à jour les favoris utilisateur.
     */
    fun toggleFavoriteWebStop(webStop: com.example.data.model.IdelisWebStop) {
        viewModelScope.launch {
            val stop = repository.saveWebStop(webStop)
            toggleFavoriteStop(stop.stopId)
        }
    }

    /**
     * Permet de mettre en favori l'arrêt actuellement affiché à l'écran.
     */
    fun toggleFavoriteCurrentStop() {
        val stop = _uiState.value.selectedStop ?: return
        toggleFavoriteStop(stop.stopId)
    }

    fun selectStop(stop: GtfsStop) {
        preferencesManager?.saveLastSelectedStop(stop)
        val updatedRecentIds = preferencesManager?.addRecentStopId(stop.stopId)
            ?: (listOf(stop.stopId) + _uiState.value.recentStopIds)
                .distinct()
                .take(PreferencesManager.MAX_RECENT_STOPS)
        val interval = _uiState.value.inAppRefreshFrequency.intervalSeconds
        val cachedPair = stopUiCache[stop.stopId]?.takeIf { (ts, res) ->
            !res.isError && !res.isTheoreticalFallback && System.currentTimeMillis() - ts < STOP_UI_CACHE_TTL_MS
        }
        val cachedResult = cachedPair?.second

        remainingRefreshSeconds = interval
        _uiState.update { current ->
            if (cachedResult != null) {
                val reenriched = repository.reenrichDeparturesWithCurrentCaches(cachedResult.departures, stop)
                val reenrichedNotServed = repository.reenrichNotServedEntriesWithCurrentCaches(cachedResult.notServedEntries)
                current.copy(
                    selectedStop = stop,
                    recentStopIds = updatedRecentIds,
                    departures = reenriched,
                    filteredDepartures = reenriched,
                    availableLines = reenriched.map { it.lineRef }.distinct(),
                    selectedLineFilter = null,
                    isLoading = false,
                    isDeparturesLoading = false,
                    isManualRefreshing = false,
                    isOfflineFallback = cachedResult.isOfflineFallback,
                    isTheoreticalFallback = cachedResult.isTheoreticalFallback,
                    departuresErrorMessage = null,
                    statusMessage = cachedResult.statusMessage,
                    isStopNotServed = cachedResult.isStopNotServed,
                    notServedMessage = cachedResult.notServedMessage,
                    notServedEntries = reenrichedNotServed,
                    secondsUntilRefresh = interval
                )
            } else {
                current.copy(
                    selectedStop = stop,
                    recentStopIds = updatedRecentIds,
                    departures = emptyList(),
                    filteredDepartures = emptyList(),
                    availableLines = emptyList(),
                    selectedLineFilter = null,
                    isLoading = true,
                    isDeparturesLoading = true,
                    isManualRefreshing = false,
                    isOfflineFallback = false,
                    isTheoreticalFallback = false,
                    departuresErrorMessage = null,
                    isStopNotServed = false,
                    notServedMessage = null,
                    notServedEntries = emptyList(),
                    statusMessage = "Chargement des prochains passages...",
                    secondsUntilRefresh = interval
                )
            }
        }
        viewModelScope.launch {
            repository.ensureStopSaved(stop)
        }
        recordStopSelectedOffMain(stop)
        initialDeparturesRequested = true
        refreshDepartures(isManual = false, forceRefresh = true)
    }

    fun selectStopById(stopId: String, fallbackStopName: String? = null) {
        pendingExternalStopSelection = true
        val cleanFallbackName = fallbackStopName
            ?.replace("📍", "")
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("Arrêt le plus proche", ignoreCase = true) }

        val allLocalStops = _uiState.value.allStops
        val servingsCache = IdelisRepository.globalDownloadedStopsCache

        fun findInServingsById(id: String): GtfsStop? {
            val match = servingsCache.firstOrNull { serving ->
                val poleOrName = serving.pole?.takeIf { it.isNotBlank() } ?: serving.stopName
                val built = IdelisRepository.buildWebStop(
                    com.example.data.model.IdelisWebStop(name = serving.stopName, pole = poleOrName),
                    lat = serving.lat,
                    lon = serving.lon
                )
                built.stopId == id
            } ?: return null
            val poleOrName = match.pole?.takeIf { it.isNotBlank() } ?: match.stopName
            return IdelisRepository.buildWebStop(
                com.example.data.model.IdelisWebStop(name = match.stopName, pole = poleOrName),
                lat = match.lat,
                lon = match.lon
            )
        }

        fun findInServingsByName(name: String): GtfsStop? {
            val match = servingsCache.firstOrNull { it.stopName.equals(name, ignoreCase = true) }
                ?: return null
            val poleOrName = match.pole?.takeIf { it.isNotBlank() } ?: match.stopName
            return IdelisRepository.buildWebStop(
                com.example.data.model.IdelisWebStop(name = match.stopName, pole = poleOrName),
                lat = match.lat,
                lon = match.lon
            )
        }

        val nameMatchedStop = if (cleanFallbackName != null) {
            allLocalStops.firstOrNull { it.stopName.equals(cleanFallbackName, ignoreCase = true) }
                ?: findInServingsByName(cleanFallbackName)
                ?: com.example.data.local.GtfsDatabaseSeeder.INITIAL_STOPS.firstOrNull {
                    it.stopName.equals(cleanFallbackName, ignoreCase = true)
                }
        } else {
            null
        }

        val immediateStop = allLocalStops.firstOrNull { it.stopId == stopId }
            ?: findInServingsById(stopId)
            ?: if (!stopId.startsWith("WEB_")) nameMatchedStop else null
            ?: if (stopId == "WEB_Bosquet" || stopId == "ID_BOSQUET") {
                com.example.data.repository.IdelisRepository.DEFAULT_INITIAL_STOP
            } else {
                com.example.data.local.GtfsDatabaseSeeder.INITIAL_STOPS.firstOrNull { it.stopId == stopId }
            }

        if (immediateStop != null) {
            initialDeparturesRequested = true
            selectStop(immediateStop)
            pendingExternalStopSelection = false
            return
        }

        if (stopId.startsWith("WEB_") || cleanFallbackName != null) {
            val derivedName = cleanFallbackName
                ?: stopId.removePrefix("WEB_").replace('_', ' ').trim().ifBlank { "Arrêt Idelis" }
            val derivedPole = nameMatchedStop?.parentStation?.takeIf { it.isNotBlank() }
                ?: if (stopId.startsWith("WEB_")) {
                    stopId.removePrefix("WEB_").trim()
                } else {
                    derivedName
                }
            val preliminaryStop = GtfsStop(
                stopId = stopId,
                stopName = derivedName,
                stopDesc = "Arrêt réseau idelis.fr",
                parentStation = derivedPole,
                stopLat = nameMatchedStop?.stopLat ?: 0.0,
                stopLon = nameMatchedStop?.stopLon ?: 0.0
            )
            initialDeparturesRequested = true
            selectStop(preliminaryStop)
        }

        viewModelScope.launch {
            try {
                val dbStop = repository.getStopById(stopId)
                if (dbStop != null) {
                    val currentSelected = _uiState.value.selectedStop
                    if (currentSelected == null) {
                        initialDeparturesRequested = true
                        selectStop(dbStop)
                    } else if (currentSelected.stopId == dbStop.stopId &&
                        (dbStop.stopLat != 0.0 || dbStop.stopLon != 0.0)
                    ) {
                        _uiState.update { state ->
                            if (state.selectedStop?.stopId == dbStop.stopId) {
                                state.copy(selectedStop = dbStop)
                            } else {
                                state
                            }
                        }
                    }
                } else {
                    val queryName = cleanFallbackName
                        ?: stopId.removePrefix("WEB_").replace('_', ' ').trim()
                    val preferredPole = stopId.takeIf { it.startsWith("WEB_") }
                        ?.removePrefix("WEB_")
                        ?.trim()
                    if (queryName.isNotBlank()) {
                        val webMatch = repository.resolveWebStopByName(
                            rawStopName = queryName,
                            fallbackPole = preferredPole
                        )
                        if (webMatch != null) {
                            val resolvedStop = if (stopId.startsWith("WEB_")) {
                                repository.ensureStopSaved(
                                    GtfsStop(
                                        stopId = stopId,
                                        stopName = cleanFallbackName ?: webMatch.name,
                                        stopDesc = "Arrêt réseau idelis.fr (Pôle : ${webMatch.pole})",
                                        parentStation = webMatch.pole
                                    )
                                )
                            } else {
                                repository.saveWebStop(webMatch)
                            }
                            val currentSelected = _uiState.value.selectedStop
                            if (currentSelected == null) {
                                initialDeparturesRequested = true
                                selectStop(resolvedStop)
                            } else if (currentSelected.stopId == stopId) {
                                selectStop(resolvedStop)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                e.rethrowIfCancellation()
            } finally {
                pendingExternalStopSelection = false
            }
        }
    }

    /**
     * Met à jour la requête de recherche sans la réinitialiser lors de la sélection.
     */
    fun updatePickerSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        searchWebAutocomplete(query)
    }

    /**
     * Recherche en direct des arrêts/pôles via l'autocomplétion officielle idelis.fr (?type=777).
     * Renvoie les arrêts avec le bon nom et l'attribut data-pole correspondant.
     */
    fun searchWebAutocomplete(query: String) {
        webSearchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            _uiState.update {
                it.copy(
                    webSuggestions = emptyList(),
                    isWebSearching = false,
                    webSearchErrorMessage = null
                )
            }
            return
        }

        webSearchJob = viewModelScope.launch {
            _uiState.update { it.copy(isWebSearching = true, webSearchErrorMessage = null) }
            try {
                delay(350L) // Débounce pour fluidité de frappe
                val result = repository.searchWebStops(trimmed)
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            webSuggestions = result.getOrNull().orEmpty(),
                            isWebSearching = false,
                            webSearchErrorMessage = null
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isWebSearching = false,
                            webSearchErrorMessage = NetworkErrorHelper.formatError(
                                result.exceptionOrNull(),
                                fallback = "Impossible de rechercher l'arrêt sur idelis.fr."
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                e.rethrowIfCancellation()
                _uiState.update {
                    it.copy(
                        isWebSearching = false,
                        webSearchErrorMessage = NetworkErrorHelper.formatError(
                            e,
                            fallback = "Impossible de rechercher l'arrêt sur idelis.fr."
                        )
                    )
                }
            }
        }
    }

    /**
     * Sélectionne un arrêt renvoyé par l'autocomplétion idelis.fr.
     * Enregistre l'arrêt avec son pôle exact et lance la requête des prochains passages direct (?type=777),
     * tout en conservant le texte recherché ET les résultats de recherche.
     */
    fun selectWebStop(webStop: com.example.data.model.IdelisWebStop) {
        val stop = IdelisRepository.buildWebStop(webStop)
        selectStop(stop)
    }

    fun clearWebSuggestions() {
        webSearchJob?.cancel()
        _uiState.update {
            it.copy(
                webSuggestions = emptyList(),
                isWebSearching = false,
                webSearchErrorMessage = null
            )
        }
    }

    fun clearNearestStopError() {
        _uiState.update { it.copy(nearestStopErrorMessage = null) }
    }

    /**
     * Recherche et sélectionne l'arrêt le plus proche de la position GPS fournie
     * via l'endpoint AJAX interne d'Idelis (`requete=autocomplete_byLatLng`),
     * puis déclenche `stop_monitoring` pour le pôle sélectionné (ou le premier résultat par défaut).
     */
    fun selectNearestStopAsync(
        userLat: Double,
        userLon: Double,
        selectedPole: String? = null,
        onResolved: (GtfsStop?, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLocatingNearest = true, nearestStopErrorMessage = null) }
            try {
                val resolution = repository.resolveAndSaveNearestStop(
                    userLat = userLat,
                    userLon = userLon,
                    selectedPole = selectedPole
                )
                if (resolution != null) {
                    selectStop(resolution.stop)
                    val feedback = "Arrêt le plus proche : ${resolution.stop.stopName}"
                    _uiState.update {
                        it.copy(
                            isLocatingNearest = false,
                            nearestStopErrorMessage = null,
                            nearbyWebStops = resolution.nearbyStops
                        )
                    }
                    onResolved(resolution.stop, feedback)
                } else {
                    _uiState.update {
                        it.copy(
                            isLocatingNearest = false,
                            nearbyWebStops = emptyList(),
                            nearestStopErrorMessage = "Aucun arrêt trouvé à proximité pour votre position GPS."
                        )
                    }
                    onResolved(null, null)
                }
            } catch (e: Exception) {
                e.rethrowIfCancellation()
                val errMsg = NetworkErrorHelper.formatError(
                    e,
                    fallback = "Impossible de trouver l'arrêt le plus proche."
                )
                _uiState.update {
                    it.copy(
                        isLocatingNearest = false,
                        nearestStopErrorMessage = errMsg
                    )
                }
                onResolved(null, null)
            }
        }
    }

    fun setLineFilter(line: String?) {
        _uiState.update { current ->
            val filtered = if (line == null) {
                current.departures
            } else {
                current.departures.filter { it.lineRef.equals(line, ignoreCase = true) || it.lineName.contains(line, ignoreCase = true) }
            }
            current.copy(
                selectedLineFilter = line,
                filteredDepartures = filtered
            )
        }
    }

    private fun buildSkeletonRouteDetail(departure: DepartureComparison): RouteLineDetail {
        val lineCode = departure.lineRef.trim().ifBlank { departure.lineName.trim() }
        val cleanLabel = when {
            com.example.data.remote.GtfsScheduleIndex.isOvaligneLineCode(lineCode) ->
                com.example.data.remote.GtfsScheduleIndex.OVALIGNE_DISPLAY_NAME
            departure.lineName.isNotBlank() -> departure.lineName
            lineCode.isNotBlank() -> com.example.ui.components.IdelisDisplayFormatter.formatLineLabel(lineCode)
            else -> "Ligne de bus"
        }
        val cleanDest = departure.destinationName.trim().ifBlank { cleanLabel }
        return RouteLineDetail(
            lineCode = lineCode,
            lineLabel = cleanLabel,
            routeLongName = cleanLabel,
            colorHex = departure.routeColorHex,
            textColorHex = departure.routeTextColorHex,
            iconUrl = departure.iconUrl,
            availableDirections = emptyList(),
            selectedDirection = cleanDest,
            terminusName = cleanDest,
            startName = "",
            totalStopsCount = 0,
            stops = emptyList(),
            isTerminusAtTop = false,
            quaiLabel = com.example.data.remote.IdelisWebScraperService.extractQuaiLabel(departure.destinationName),
            waitMinutes = departure.minutesUntilDeparture,
            aimedTimeFormatted = departure.aimedDepartureTimeFormatted.takeIf { it.isNotBlank() },
            expectedTimeFormatted = departure.expectedDepartureTimeFormatted?.takeIf { it.isNotBlank() },
            delayMinutes = departure.delayMinutes,
            departureStatus = departure.status,
            isRealTime = departure.isRealTime,
            isDelayIndeterminate = departure.isDelayIndeterminate,
            rawDelayMinutes = departure.rawDelayMinutes,
            stopsRemainingToTerminus = null,
            isLoadingStops = true
        )
    }

    private suspend fun refreshOpenRouteDetailOffMain(
        stillLoading: Boolean,
        expectedDepartureId: String? = null,
        errorMessage: String? = null
    ) {
        val stateSnapshot = _uiState.value
        val activeDep = stateSnapshot.selectedDepartureForRouteDetail ?: return
        if (expectedDepartureId != null && activeDep.id != expectedDepartureId) return
        val stopName = stateSnapshot.selectedStop?.stopName ?: "Pôle Bosquet"
        val isTerminusAtTop = false

        val computed = withContext(Dispatchers.Default) {
            repository.getRouteDetail(
                departure = activeDep,
                currentStopName = stopName,
                chosenDirection = activeDep.destinationName,
                isTerminusAtTop = isTerminusAtTop,
                isLoadingStops = stillLoading
            ).let { detail ->
                if (!stillLoading && detail.stops.isEmpty() && !errorMessage.isNullOrBlank()) {
                    detail.copy(errorMessage = errorMessage)
                } else {
                    detail
                }
            }
        }

        _uiState.update { latest ->
            if (latest.selectedDepartureForRouteDetail?.id == activeDep.id) {
                latest.copy(selectedRouteDetail = computed)
            } else {
                latest
            }
        }
    }

    /**
     * Ouvre la vue des arrêts d'une ligne lors d'un appui sur un bus sur le premier écran.
     * Affiche immédiatement l'en-tête puis calcule l'itinéraire complet hors du thread principal.
     */
    fun selectDepartureForRouteDetail(departure: DepartureComparison) {
        routeDetailLoadJob?.cancel()
        val needsHydrateOrFetch = com.example.data.remote.GtfsScheduleIndex.current == null ||
            IdelisRepository.globalDownloadedStopsCache.isEmpty()

        _uiState.update {
            it.copy(
                selectedDepartureForRouteDetail = departure,
                selectedRouteDetail = buildSkeletonRouteDetail(departure)
            )
        }
        recordLineInteractionOffMain(departure)

        routeDetailLoadJob = viewModelScope.launch {
            var lastFetchError: Throwable? = null

            // 0. Calcul immédiat hors thread principal à partir des caches déjà en mémoire
            refreshOpenRouteDetailOffMain(
                stillLoading = needsHydrateOrFetch,
                expectedDepartureId = departure.id
            )
            if (!needsHydrateOrFetch) {
                return@launch
            }

            // 1. Hydrater depuis le disque (rapide)
            try {
                repository.hydrateCachesFromDiskIfNeeded()
            } catch (e: Exception) {
                e.rethrowIfCancellation()
                lastFetchError = e
            }
            refreshOpenRouteDetailOffMain(
                stillLoading = com.example.data.remote.GtfsScheduleIndex.current == null ||
                    IdelisRepository.globalDownloadedStopsCache.isEmpty(),
                expectedDepartureId = departure.id
            )

            // 2. Télécharger les arrêts OpenDataSoft si absents (contient toutes les lignes et arrêts)
            if (IdelisRepository.globalDownloadedStopsCache.isEmpty()) {
                try {
                    repository.ensureStopsCacheLoaded(forceRefresh = true)
                    repository.ensureOfficialRoutesLoaded(forceRefresh = false)
                } catch (e: Exception) {
                    e.rethrowIfCancellation()
                    lastFetchError = e
                }
                refreshOpenRouteDetailOffMain(
                    stillLoading = com.example.data.remote.GtfsScheduleIndex.current == null,
                    expectedDepartureId = departure.id
                )
            }

            // 3. Télécharger / indexer le GTFS ZIP si encore absent (ordre stop_sequence exact)
            if (com.example.data.remote.GtfsScheduleIndex.current == null) {
                try {
                    val res = repository.downloadOpenDataOnLaunch(forceRefresh = false, skipGtfsZip = false)
                    if (res.isFailure && lastFetchError == null) {
                        lastFetchError = res.exceptionOrNull()
                    }
                } catch (e: Exception) {
                    e.rethrowIfCancellation()
                    lastFetchError = e
                }
            }

            val formattedError = lastFetchError?.let { err ->
                NetworkErrorHelper.formatError(
                    err,
                    fallback = "Impossible de charger les arrêts de la ligne. Vérifiez votre connexion."
                )
            }
            refreshOpenRouteDetailOffMain(
                stillLoading = false,
                expectedDepartureId = departure.id,
                errorMessage = formattedError
            )
        }
    }

    /**
     * Ferme la modale du détail des arrêts de la ligne.
     */
    fun clearSelectedRouteDetail() {
        routeDetailLoadJob?.cancel()
        _uiState.update {
            it.copy(
                selectedDepartureForRouteDetail = null,
                selectedRouteDetail = null
            )
        }
    }

    /**
     * Permet à l'utilisateur de cliquer sur n'importe quel arrêt de l'itinéraire
     * pour voir immédiatement la page des prochains bus qui y arrivent.
     * Utilise le matching générique (abréviations, accents, préfixes génériques comme "Lycée", "Place", etc.)
     * pour retrouver l'arrêt officiel même lorsque le libellé diffère entre sources.
     */
    fun selectStopFromRouteDetail(stopName: String) {
        val match = resolveStopForRouteSelection(
            stopName = stopName,
            allStops = _uiState.value.allStops,
            downloadedStopsCache = IdelisRepository.globalDownloadedStopsCache,
            servingsByStopName = IdelisRepository.globalServingsByStopName
        )
        clearSelectedRouteDetail()
        selectStop(match)
    }

    internal fun resolveStopForRouteSelection(
        stopName: String,
        allStops: List<GtfsStop>,
        downloadedStopsCache: List<com.example.data.remote.StopServing> = IdelisRepository.globalDownloadedStopsCache,
        servingsByStopName: Map<String, List<com.example.data.remote.StopServing>> = IdelisRepository.globalServingsByStopName
    ): GtfsStop {
        val canonical = IdelisRepository.getCanonicalStopName(stopName)
        val canonLower = canonical.lowercase(Locale.ROOT)

        // 1. Correspondance exacte / canonique dans les arrêts déjà chargés
        allStops.firstOrNull {
            it.stopName.equals(stopName, ignoreCase = true) ||
                it.stopName.equals(canonical, ignoreCase = true) ||
                IdelisRepository.getCanonicalStopName(it.stopName).equals(canonical, ignoreCase = true)
        }?.let { return it }

        // 2. Correspondance souple par similarité (ex: "Saint-John Perse" -> "Lycée Saint John Perse", "St Jammes" -> "Saint-Jammes")
        com.example.data.repository.StopSearchMatcher.selectBestMatchingItem(
            targetStopName = stopName,
            items = allStops,
            nameSelector = { it.stopName },
            secondaryNameSelector = { it.parentStation }
        )?.let { return it }

        // 3. Correspondance exacte / souple dans le référentiel OpenDataSoft
        val exactServing = servingsByStopName[canonLower]?.firstOrNull { !it.pole.isNullOrBlank() }
            ?: servingsByStopName[canonLower]?.firstOrNull()
        val cachedServing = exactServing
            ?: com.example.data.repository.StopSearchMatcher.selectBestMatchingItem(
                targetStopName = stopName,
                items = downloadedStopsCache.sortedByDescending { !it.pole.isNullOrBlank() && it.lat != 0.0 && it.lon != 0.0 },
                nameSelector = { it.stopName },
                secondaryNameSelector = { it.pole }
            )
        if (cachedServing != null) {
            val resolvedName = cachedServing.stopName.trim().ifBlank { stopName }
            val resolvedPole = cachedServing.pole?.trim()?.takeIf { it.isNotBlank() }
                ?: IdelisRepository.getCanonicalStopName(resolvedName)
            return IdelisRepository.buildWebStop(
                webStop = com.example.data.model.IdelisWebStop(
                    pole = resolvedPole,
                    name = resolvedName
                ),
                lat = cachedServing.lat,
                lon = cachedServing.lon
            )
        }

        // 4. Repli ultime si absent de tous les caches locaux (l'autocomplétion idelis.fr résoudra ensuite)
        return IdelisRepository.buildWebStop(
            webStop = com.example.data.model.IdelisWebStop(
                pole = canonical,
                name = stopName
            ),
            lat = 0.0,
            lon = 0.0
        )
    }


    fun toggleSimulationMode() {
        val next = !_uiState.value.isSimulationMode
        preferencesManager?.setSimulationModeEnabled(next)
        _uiState.update { it.copy(isSimulationMode = next) }
        refreshDepartures(isManual = false, forceRefresh = true)
    }

    fun toggleAutoRefresh() {
        val next = !_uiState.value.isAutoRefreshPaused
        preferencesManager?.setAutoRefreshPaused(next)
        _uiState.update { it.copy(isAutoRefreshPaused = next) }
    }

    fun onAppBackgrounded() {
        isAppInForeground = false
        if (backgroundedAtMs == 0L) {
            backgroundedAtMs = System.currentTimeMillis()
        }
    }

    fun onAppForegrounded() {
        val wasBackgrounded = !isAppInForeground || backgroundedAtMs > 0L
        val bgDurationMs = if (backgroundedAtMs > 0L) {
            (System.currentTimeMillis() - backgroundedAtMs).coerceAtLeast(0L)
        } else {
            0L
        }
        isAppInForeground = true
        backgroundedAtMs = 0L

        if (!wasBackgrounded) return

        repository.evictStaleConnections()
        val freq = _uiState.value.inAppRefreshFrequency
        if (freq != InAppRefreshFrequency.ON_OPEN_OR_STOP_CHANGE && freq.intervalSeconds > 0 && tickerJob?.isActive != true) {
            startAutoRefreshTicker()
        }

        val state = _uiState.value
        if (state.selectedStop != null) {
            val elapsedSinceLastRefresh = System.currentTimeMillis() - lastDeparturesRefreshCompletedAtMs
            val shouldRefresh = state.departuresErrorMessage != null ||
                (state.departures.isEmpty() && !state.isStopNotServed) ||
                bgDurationMs >= FOREGROUND_REFRESH_MIN_BG_MS ||
                lastDeparturesRefreshCompletedAtMs == 0L ||
                elapsedSinceLastRefresh >= 5_000L

            if (shouldRefresh && (refreshJob?.isActive != true || bgDurationMs >= 5_000L)) {
                refreshDepartures(isManual = false, forceRefresh = true)
            }
        }

        if (usageStatsPingJob?.isActive != true) {
            sendDailyUsageStatsPingOnLaunch()
        }
        if (!_uiState.value.showWelcomeScreen && bgDurationMs >= RECAP_NEW_OPENING_MIN_BG_MS) {
            recordAppOpenOffMain(state.selectedStop)
        } else {
            refreshRecapSummaryOffMain()
        }
    }

    fun dismissDeparturesError() {
        _uiState.update { it.copy(departuresErrorMessage = null) }
    }

    fun refreshDepartures(isManual: Boolean = false, forceRefresh: Boolean = isManual) {
        val stop = _uiState.value.selectedStop ?: return
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.update { current ->
                current.copy(
                    isLoading = current.departures.isEmpty() && !current.isStopNotServed,
                    isDeparturesLoading = !isManual,
                    isManualRefreshing = isManual
                )
            }
            try {
                val result = repository.getDeparturesForStop(
                    stopId = stop.stopId,
                    useSimulationMode = false,
                    forceOffline = false,
                    requestorRef = _uiState.value.requestorRef,
                    stopOverride = stop,
                    forceRefresh = forceRefresh
                )

                if (_uiState.value.selectedStop?.stopId != stop.stopId) {
                    return@launch
                }

                val nextInterval = _uiState.value.inAppRefreshFrequency.intervalSeconds
                remainingRefreshSeconds = nextInterval

                if (result.isError) {
                    val errMsg = result.errorMessage ?: result.statusMessage
                    _uiState.update { current ->
                        val hasLiveExisting = current.departures.any { it.isRealTime } || current.isStopNotServed
                        if (hasLiveExisting) {
                            current.copy(
                                isLoading = false,
                                isDeparturesLoading = false,
                                isManualRefreshing = false,
                                isOfflineFallback = true,
                                departuresErrorMessage = errMsg,
                                statusMessage = current.statusMessage,
                                secondsUntilRefresh = nextInterval
                            )
                        } else if (result.departures.isNotEmpty()) {
                            val lines = result.departures.map { it.lineRef }.distinct()
                            val currentFilter = current.selectedLineFilter
                            val filtered = if (currentFilter != null) {
                                result.departures.filter { it.lineRef.equals(currentFilter, ignoreCase = true) }
                            } else {
                                result.departures
                            }
                            current.copy(
                                departures = result.departures,
                                filteredDepartures = filtered,
                                availableLines = lines,
                                isLoading = false,
                                isDeparturesLoading = false,
                                isManualRefreshing = false,
                                isOfflineFallback = true,
                                isTheoreticalFallback = result.isTheoreticalFallback,
                                departuresErrorMessage = errMsg,
                                statusMessage = result.statusMessage,
                                secondsUntilRefresh = nextInterval
                            )
                        } else {
                            current.copy(
                                isLoading = false,
                                isDeparturesLoading = false,
                                isManualRefreshing = false,
                                isOfflineFallback = true,
                                isTheoreticalFallback = false,
                                departuresErrorMessage = errMsg,
                                statusMessage = errMsg,
                                secondsUntilRefresh = nextInterval
                            )
                        }
                    }
                    return@launch
                }

                lastDeparturesRefreshCompletedAtMs = System.currentTimeMillis()
                if (!result.isOfflineFallback && !result.isTheoreticalFallback) {
                    stopUiCache[stop.stopId] = System.currentTimeMillis() to result
                }

                val lines = result.departures.map { it.lineRef }.distinct()
                val currentFilter = _uiState.value.selectedLineFilter
                val filtered = if (currentFilter != null) {
                    result.departures.filter { it.lineRef.equals(currentFilter, ignoreCase = true) }
                } else {
                    result.departures
                }

                val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.FRANCE)
                val updatedStr = timeFormat.format(Date())
                val updatedDbStop = repository.getStopById(stop.stopId)

                _uiState.update { current ->
                    val currentStop = current.selectedStop
                    val refreshedSelectedStop = if (
                        currentStop != null &&
                        updatedDbStop != null &&
                        currentStop.stopId == updatedDbStop.stopId &&
                        (currentStop.parentStation != updatedDbStop.parentStation ||
                            currentStop.stopLat != updatedDbStop.stopLat ||
                            currentStop.stopLon != updatedDbStop.stopLon)
                    ) {
                        updatedDbStop
                    } else {
                        currentStop
                    }
                    val refreshedOpenDep = current.selectedDepartureForRouteDetail?.let { openDep ->
                        val normOpenDir = IdelisRepository.normalizeDirection(openDep.destinationName)
                        result.departures.firstOrNull { it.id == openDep.id }
                            ?: result.departures.firstOrNull {
                                it.lineRef.equals(openDep.lineRef, ignoreCase = true) &&
                                    IdelisRepository.normalizeDirection(it.destinationName) == normOpenDir &&
                                    kotlin.math.abs(it.minutesUntilDeparture - openDep.minutesUntilDeparture) <= 2
                            }
                    }
                    current.copy(
                        selectedStop = refreshedSelectedStop,
                        departures = result.departures,
                        filteredDepartures = filtered,
                        availableLines = lines,
                        isLoading = false,
                        isDeparturesLoading = false,
                        isManualRefreshing = false,
                        isOfflineFallback = result.isOfflineFallback,
                        isTheoreticalFallback = result.isTheoreticalFallback,
                        departuresErrorMessage = null,
                        statusMessage = result.statusMessage,
                        lastUpdatedFormatted = updatedStr,
                        secondsUntilRefresh = nextInterval,
                        isStopNotServed = result.isStopNotServed,
                        notServedMessage = result.notServedMessage,
                        notServedEntries = result.notServedEntries,
                        selectedDepartureForRouteDetail = refreshedOpenDep ?: current.selectedDepartureForRouteDetail
                    )
                }
                val gtfsStillPending = com.example.data.remote.GtfsScheduleIndex.current == null &&
                    _uiState.value.selectedRouteDetail?.isLoadingStops == true
                refreshOpenRouteDetailOffMain(stillLoading = gtfsStillPending)
                if (result.departures.isNotEmpty()) {
                    recordDeparturesObservedOffMain(stop, result.departures)
                }
            } catch (e: Exception) {
                e.rethrowIfCancellation()
                if (_uiState.value.selectedStop?.stopId != stop.stopId) {
                    return@launch
                }
                val errMsg = NetworkErrorHelper.formatError(
                    e,
                    fallback = "Impossible de récupérer les prochains passages. Vérifiez votre connexion."
                )
                val nextInterval = _uiState.value.inAppRefreshFrequency.intervalSeconds
                remainingRefreshSeconds = nextInterval
                _uiState.update { current ->
                    val hasExistingData = current.departures.isNotEmpty() || current.isStopNotServed
                    current.copy(
                        isLoading = false,
                        isDeparturesLoading = false,
                        isManualRefreshing = false,
                        isOfflineFallback = true,
                        departuresErrorMessage = errMsg,
                        statusMessage = if (hasExistingData) current.statusMessage else errMsg,
                        secondsUntilRefresh = nextInterval
                    )
                }
            }
        }
    }

    private fun startAutoRefreshTicker() {
        tickerJob?.cancel()
        val freq = _uiState.value.inAppRefreshFrequency
        if (freq == InAppRefreshFrequency.ON_OPEN_OR_STOP_CHANGE || freq.intervalSeconds <= 0) {
            return
        }
        tickerJob = viewModelScope.launch {
            while (isActive) {
                delay(1000L)
                val state = _uiState.value
                val currentFreq = state.inAppRefreshFrequency
                val isPaused = !isAppInForeground ||
                    state.isAutoRefreshPaused ||
                    currentFreq == InAppRefreshFrequency.ON_OPEN_OR_STOP_CHANGE ||
                    currentFreq.intervalSeconds <= 0
                if (!isPaused) {
                    val remaining = remainingRefreshSeconds - 1
                    if (remaining <= 0) {
                        remainingRefreshSeconds = currentFreq.intervalSeconds
                        _uiState.update { it.copy(secondsUntilRefresh = currentFreq.intervalSeconds) }
                        refreshDepartures(isManual = false, forceRefresh = true)
                    } else {
                        remainingRefreshSeconds = remaining
                    }
                }
            }
        }
    }


    /**
     * Déclenche manuellement ou via le bouton le téléchargement et l'analyse du ZIP GTFS Idelis.
     */
    fun triggerGtfsZipSync(
        customUrl: String? = null,
        isFirstSync: Boolean = false,
        refreshAfter: Boolean = true
    ) {
        if (gtfsSyncJob?.isActive == true && customUrl == null) return
        gtfsSyncJob?.cancel()
        gtfsSyncJob = viewModelScope.launch {
            _uiState.update { it.copy(isGtfsSyncing = true, syncSuccessMessage = null) }
            val effectiveUrl = customUrl?.takeIf { it.isNotBlank() } ?: _uiState.value.gtfsZipUrl
            val firstSync = isFirstSync || (preferencesManager?.getLastGtfsSyncTimestamp() ?: 0L) == 0L
            val report = repository.syncGtfsZipArchive(effectiveUrl, isFirstSync = firstSync)

            if (report.success) {
                val now = System.currentTimeMillis()
                preferencesManager?.saveLastGtfsSyncTimestamp(now)
                _uiState.update { it.copy(lastGtfsSyncTimestamp = now) }
            }

            val snapshot = _uiState.value
            val reenrichedTriple = withContext(Dispatchers.Default) {
                val reenriched = repository.reenrichDeparturesWithCurrentCaches(snapshot.departures, snapshot.selectedStop)
                val currentFilter = snapshot.selectedLineFilter
                val reenrichedFiltered = if (currentFilter != null) {
                    reenriched.filter { it.lineRef.equals(currentFilter, ignoreCase = true) }
                } else {
                    reenriched
                }
                val reenrichedNotServed = repository.reenrichNotServedEntriesWithCurrentCaches(snapshot.notServedEntries)
                Triple(reenriched, reenrichedFiltered, reenrichedNotServed)
            }
            _uiState.update { current ->
                val sameInputs = current.departures == snapshot.departures &&
                    current.selectedStop?.stopId == snapshot.selectedStop?.stopId &&
                    current.selectedLineFilter == snapshot.selectedLineFilter &&
                    current.notServedEntries == snapshot.notServedEntries
                val reenriched = if (sameInputs) {
                    reenrichedTriple.first
                } else {
                    repository.reenrichDeparturesWithCurrentCaches(current.departures, current.selectedStop)
                }
                val reenrichedFiltered = if (sameInputs) {
                    reenrichedTriple.second
                } else {
                    val currentFilter = current.selectedLineFilter
                    if (currentFilter != null) {
                        reenriched.filter { it.lineRef.equals(currentFilter, ignoreCase = true) }
                    } else {
                        reenriched
                    }
                }
                val reenrichedNotServed = if (sameInputs) {
                    reenrichedTriple.third
                } else {
                    repository.reenrichNotServedEntriesWithCurrentCaches(current.notServedEntries)
                }
                current.selectedStop?.stopId?.let { stopId ->
                    stopUiCache[stopId]?.let { (_, cachedRes) ->
                        stopUiCache[stopId] = System.currentTimeMillis() to cachedRes.copy(
                            departures = reenriched,
                            notServedEntries = reenrichedNotServed
                        )
                    }
                }
                val refreshedOpenDep = current.selectedDepartureForRouteDetail?.let { prevOpen ->
                    reenriched.firstOrNull { it.id == prevOpen.id } ?: prevOpen
                }
                current.copy(
                    departures = reenriched,
                    filteredDepartures = reenrichedFiltered,
                    notServedEntries = reenrichedNotServed,
                    selectedDepartureForRouteDetail = refreshedOpenDep,
                    isGtfsSyncing = false,
                    gtfsSyncReport = report,
                    activePeriod = repository.getCurrentPeriod(),
                    worksNotes = repository.getWorksAlerts(),
                    syncSuccessMessage = if (report.success) {
                        val viaSuffix = if (report.usedWaybackFallback) {
                            val dateStr = com.example.data.remote.WaybackGtfsFetcher.formatWaybackTimestamp(report.archiveTimestamp)
                            if (dateStr != null) " via Wayback Machine ($dateStr)" else " via Wayback Machine"
                        } else {
                            ""
                        }
                        "GTFS synchronisé$viaSuffix : ${report.stopsCount} arrêts, ${report.routesCount} lignes (${report.activePeriod.label})"
                    } else {
                        "Échec GTFS : ${report.errorMessage}"
                    }
                )
            }
            refreshOpenRouteDetailOffMain(stillLoading = false)
            if (refreshAfter ||
                _uiState.value.isTheoreticalFallback ||
                (_uiState.value.departures.isEmpty() && !_uiState.value.isStopNotServed && _uiState.value.lastUpdatedFormatted.isBlank())
            ) {
                refreshDepartures(
                    isManual = false,
                    forceRefresh = refreshAfter || _uiState.value.isTheoreticalFallback
                )
            }
        }
    }

    /**
     * Sauvegarde les URLs et requêtes personnalisées dans Paramètres > Avancé
     */
    fun saveAdvancedSettings(
        webUrl: String,
        gtfsUrl: String,
        siriUrl: String,
        queryParam: String,
        githubRepo: String,
        githubTag: String
    ) {
        val lockedGithubRepo = com.example.data.local.PreferencesManager.DEFAULT_GITHUB_REPO
        preferencesManager?.apply {
            saveWebMonitoringUrl(webUrl)
            saveGtfsZipUrl(gtfsUrl)
            saveSiriSoapUrl(siriUrl)
            saveQueryTypeParam(queryParam)
            saveGithubRepo(lockedGithubRepo)
            saveGithubTag(githubTag)
        }
        repository.webScraperService.customBaseUrl = webUrl
        repository.webScraperService.customQueryParam = queryParam
        repository.siriService.customEndpoint = siriUrl

        _uiState.update {
            it.copy(
                webMonitoringUrl = webUrl,
                gtfsZipUrl = gtfsUrl,
                siriSoapUrl = siriUrl,
                queryTypeParam = queryParam,
                githubRepo = lockedGithubRepo,
                githubTag = githubTag,
                syncSuccessMessage = "Paramètres avancés sauvegardés"
            )
        }
        refreshDepartures(isManual = false, forceRefresh = true)
    }

    /**
     * Réinitialise les URLs par défaut du réseau officiel Idelis
     */
    fun resetAdvancedUrlsToDefault() {
        preferencesManager?.resetAdvancedUrlsToDefaults()
        val defWeb = com.example.data.local.PreferencesManager.DEFAULT_WEB_URL
        val defGtfs = com.example.data.local.PreferencesManager.DEFAULT_GTFS_ZIP_URL
        val defSiri = com.example.data.local.PreferencesManager.DEFAULT_SIRI_URL
        val defParam = com.example.data.local.PreferencesManager.DEFAULT_QUERY_TYPE

        repository.webScraperService.customBaseUrl = defWeb
        repository.webScraperService.customQueryParam = defParam
        repository.siriService.customEndpoint = defSiri

        _uiState.update {
            it.copy(
                webMonitoringUrl = defWeb,
                gtfsZipUrl = defGtfs,
                siriSoapUrl = defSiri,
                queryTypeParam = defParam,
                syncSuccessMessage = "URLs réinitialisées par défaut"
            )
        }
        refreshDepartures(isManual = false, forceRefresh = true)
    }

    /**
     * Télécharge les autres fichiers de données ouvertes (P+R, stations vélos, véhicules du parc).
     */
    fun triggerSupplementaryFilesDownload() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val results = repository.downloadSupplementaryDataFiles()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    supplementaryFilesReport = results
                )
            }
            loadComplementaryData()
        }
    }

    fun togglePeriodicSync(enabled: Boolean) {
        preferencesManager?.setPeriodicSyncEnabled(enabled)
        _uiState.update { it.copy(isPeriodicSyncEnabled = enabled) }
        if (enabled) {
            startPeriodicSyncJob()
        } else {
            periodicSyncJob?.cancel()
        }
    }

    private fun startPeriodicSyncJob() {
        periodicSyncJob?.cancel()
        val gtfsFreq = _uiState.value.gtfsSyncFrequency
        if (!gtfsFreq.isPeriodic || gtfsFreq.intervalMs <= 0L) {
            return
        }
        periodicSyncJob = viewModelScope.launch {
            while (isActive) {
                val intervalMs = _uiState.value.gtfsSyncFrequency.intervalMs
                if (intervalMs <= 0L) break
                delay(intervalMs)
                if (_uiState.value.gtfsSyncFrequency.isPeriodic) {
                    triggerGtfsZipSync()
                }
            }
        }
    }

    fun refreshWifiStatus() {
        val ctx = repository.appContext ?: return
        val wifi = repository.updaterService.isWifiConnected(ctx)
        _uiState.update { it.copy(isWifiConnected = wifi) }
    }

    /**
     * Vérifie s'il existe une nouvelle version sur GitHub (https://github.com/kanooob/bus).
     * Respecte le mode réseau autorisé (Wi-Fi uniquement vs Wi-Fi et données mobiles).
     */
    fun checkForAppUpdate(autoDownloadAllowed: Boolean = true, manualCheck: Boolean = false) {
        val ctx = repository.appContext
        val wifiConnected = ctx?.let { repository.updaterService.isWifiConnected(it) } ?: false
        _uiState.update {
            it.copy(
                appUpdateState = AppUpdateState.Checking,
                isWifiConnected = wifiConnected
            )
        }

        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            val repoUrl = _uiState.value.githubRepo.ifBlank {
                com.example.data.local.PreferencesManager.DEFAULT_GITHUB_REPO
            }
            val targetTag = _uiState.value.githubTag.ifBlank {
                com.example.data.local.PreferencesManager.DEFAULT_GITHUB_TAG
            }
            val currentVersion = BuildConfig.VERSION_NAME
            val checkRes = repository.updaterService.checkLatestRelease(
                repoUrl = repoUrl,
                currentVersion = currentVersion,
                targetTag = targetTag
            )
            preferencesManager?.saveLastAppUpdateCheckTimestamp(System.currentTimeMillis())

            if (checkRes.isFailure) {
                val errMsg = NetworkErrorHelper.formatError(
                    checkRes.exceptionOrNull(),
                    fallback = "Impossible de vérifier les mises à jour sur GitHub."
                )
                _uiState.update {
                    it.copy(
                        appUpdateState = if (manualCheck) AppUpdateState.Error(errMsg) else AppUpdateState.Idle
                    )
                }
                return@launch
            }

            val release = checkRes.getOrNull()!!
            if (release.versionName.equals(currentVersion, ignoreCase = true) ||
                release.tagName.removePrefix("v").removePrefix("V").equals(currentVersion, ignoreCase = true)
            ) {
                preferencesManager?.saveCachedCurrentVersionRelease(currentVersion, release)
                _uiState.update {
                    it.copy(
                        currentVersionRelease = release,
                        currentVersionNotesError = null
                    )
                }
            }
            if (!release.isNewerThanCurrent) {
                _uiState.update {
                    it.copy(
                        appUpdateState = AppUpdateState.UpToDate(currentVersion),
                        updatePromptVisible = false
                    )
                }
                return@launch
            }

            if (ctx != null) {
                val lastNotifiedTag = preferencesManager?.getLastNotifiedUpdateTag()
                if (manualCheck || lastNotifiedTag != release.tagName) {
                    AppUpdateNotifier.notifyUpdateAvailable(ctx, release)
                    preferencesManager?.saveLastNotifiedUpdateTag(release.tagName)
                }
            }

            val isWifiNow = ctx?.let { repository.updaterService.isWifiConnected(it) } ?: false
            val networkAllowed = _uiState.value.updateNetworkMode == UpdateNetworkMode.WIFI_AND_CELLULAR || isWifiNow
            _uiState.update { it.copy(isWifiConnected = isWifiNow, updatePromptVisible = true) }

            if (autoDownloadAllowed && networkAllowed && ctx != null && !release.apkDownloadUrl.isNullOrBlank()) {
                startApkDownload(ctx, release)
            } else {
                _uiState.update {
                    it.copy(
                        appUpdateState = AppUpdateState.UpdateAvailableWaitingWifi(release),
                        updatePromptVisible = true
                    )
                }
            }
        }
    }

    /**
     * Télécharge l'APK de la release détectée (en vérifiant le réseau autorisé sauf si l'utilisateur force le téléchargement).
     */
    fun downloadPendingUpdate(forceWithoutWifi: Boolean = false) {
        val ctx = repository.appContext ?: return
        val release: GitHubReleaseInfo = when (val st = _uiState.value.appUpdateState) {
            is AppUpdateState.UpdateAvailableWaitingWifi -> st.release
            is AppUpdateState.Error -> st.release ?: run {
                checkForAppUpdate(autoDownloadAllowed = true, manualCheck = true)
                return
            }
            is AppUpdateState.ReadyToInstall -> return
            is AppUpdateState.Downloading -> return
            else -> return
        }

        val isWifiNow = repository.updaterService.isWifiConnected(ctx)
        val networkAllowed = _uiState.value.updateNetworkMode == UpdateNetworkMode.WIFI_AND_CELLULAR || isWifiNow
        _uiState.update { it.copy(isWifiConnected = isWifiNow) }
        if (!forceWithoutWifi && !networkAllowed) {
            _uiState.update {
                it.copy(
                    appUpdateState = AppUpdateState.UpdateAvailableWaitingWifi(release),
                    updatePromptVisible = true
                )
            }
            return
        }

        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            startApkDownload(ctx, release)
        }
    }

    private suspend fun startApkDownload(ctx: android.content.Context, release: GitHubReleaseInfo) {
        _uiState.update {
            it.copy(
                appUpdateState = AppUpdateState.Downloading(
                    release = release,
                    progressPercent = 0,
                    downloadedBytes = 0L,
                    totalBytes = release.apkSizeBytes
                ),
                updatePromptVisible = true
            )
        }

        val dlResult = repository.updaterService.downloadApk(
            context = ctx,
            release = release
        ) { percent, downloaded, total ->
            _uiState.update {
                it.copy(
                    appUpdateState = AppUpdateState.Downloading(
                        release = release,
                        progressPercent = percent,
                        downloadedBytes = downloaded,
                        totalBytes = total
                    )
                )
            }
        }

        if (dlResult.isSuccess) {
            val file = dlResult.getOrNull()!!
            AppUpdateNotifier.notifyUpdateReadyToInstall(ctx, release)
            _uiState.update {
                it.copy(
                    appUpdateState = AppUpdateState.ReadyToInstall(
                        release = release,
                        apkFilePath = file.absolutePath
                    ),
                    updatePromptVisible = true
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    appUpdateState = AppUpdateState.Error(
                        message = NetworkErrorHelper.formatError(
                            dlResult.exceptionOrNull(),
                            fallback = "Échec du téléchargement de la mise à jour."
                        ),
                        release = release
                    ),
                    updatePromptVisible = true
                )
            }
        }
    }

    fun openUpdatePrompt() {
        val state = _uiState.value.appUpdateState
        if (state is AppUpdateState.UpdateAvailableWaitingWifi ||
            state is AppUpdateState.Downloading ||
            state is AppUpdateState.ReadyToInstall ||
            state is AppUpdateState.Error
        ) {
            _uiState.update { it.copy(updatePromptVisible = true) }
        } else {
            checkForAppUpdate(autoDownloadAllowed = true, manualCheck = true)
        }
    }

    fun reportUpdateError(message: String) {
        val existingRelease = when (val st = _uiState.value.appUpdateState) {
            is AppUpdateState.UpdateAvailableWaitingWifi -> st.release
            is AppUpdateState.Downloading -> st.release
            is AppUpdateState.ReadyToInstall -> st.release
            is AppUpdateState.Error -> st.release
            else -> null
        }
        _uiState.update {
            it.copy(
                appUpdateState = AppUpdateState.Error(message = message, release = existingRelease),
                updatePromptVisible = true
            )
        }
    }

    fun hasAskedNotificationPermission(): Boolean =
        preferencesManager?.hasAskedNotificationPermission() ?: false

    fun markNotificationPermissionAsked() {
        preferencesManager?.setNotificationPermissionAsked()
    }

    fun dismissUpdatePrompt() {
        _uiState.update { it.copy(updatePromptVisible = false) }
    }

    fun loadCurrentVersionReleaseNotes(forceRefresh: Boolean = false) {
        val currentVersion = BuildConfig.VERSION_NAME
        val existing = _uiState.value.currentVersionRelease
        if (!forceRefresh && existing != null && existing.releaseNotes.isNotBlank()) {
            return
        }
        if (currentVersionNotesJob?.isActive == true && !forceRefresh) return

        currentVersionNotesJob?.cancel()
        currentVersionNotesJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingCurrentVersionNotes = true,
                    currentVersionNotesError = null
                )
            }
            val repoUrl = _uiState.value.githubRepo.ifBlank {
                com.example.data.local.PreferencesManager.DEFAULT_GITHUB_REPO
            }
            val result = repository.updaterService.fetchReleaseForVersion(
                repoUrl = repoUrl,
                currentVersion = currentVersion
            )
            if (result.isSuccess) {
                val release = result.getOrNull()!!
                preferencesManager?.saveCachedCurrentVersionRelease(currentVersion, release)
                _uiState.update {
                    it.copy(
                        currentVersionRelease = release,
                        isLoadingCurrentVersionNotes = false,
                        currentVersionNotesError = null
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingCurrentVersionNotes = false,
                        currentVersionNotesError = NetworkErrorHelper.formatError(
                            result.exceptionOrNull(),
                            fallback = "Impossible de charger les notes de version."
                        )
                    )
                }
            }
        }
    }

    private fun recordAppOpenOffMain(stop: GtfsStop?) {
        val manager = yearlyRecapManager ?: return
        viewModelScope.launch(Dispatchers.IO) {
            manager.recordAppOpen(stop)
            updateRecapSummaryState(manager)
        }
    }

    private fun recordStopSelectedOffMain(stop: GtfsStop) {
        val manager = yearlyRecapManager ?: return
        viewModelScope.launch(Dispatchers.IO) {
            manager.recordStopSelected(stop)
            updateRecapSummaryState(manager)
        }
    }

    private fun recordLineInteractionOffMain(departure: DepartureComparison) {
        val manager = yearlyRecapManager ?: return
        viewModelScope.launch(Dispatchers.IO) {
            manager.recordLineInteraction(departure)
            updateRecapSummaryState(manager)
        }
    }

    private fun recordDeparturesObservedOffMain(stop: GtfsStop, departures: List<DepartureComparison>) {
        val manager = yearlyRecapManager ?: return
        viewModelScope.launch(Dispatchers.IO) {
            manager.recordDeparturesObserved(stop, departures)
            updateRecapSummaryState(manager)
        }
    }

    private fun refreshRecapSummaryOffMain() {
        val manager = yearlyRecapManager ?: return
        viewModelScope.launch(Dispatchers.IO) {
            manager.compactElapsedYearsIfNeeded()
            updateRecapSummaryState(manager)
        }
    }

    private fun isDecemberBannerHidden(year: Int): Boolean {
        return hiddenDecemberRecapYears.contains(year) ||
            preferencesManager?.isDecemberRecapBannerHiddenForYear(year) == true
    }

    private fun markDecemberBannerHidden(year: Int) {
        hiddenDecemberRecapYears.add(year)
        preferencesManager?.markDecemberRecapBannerHiddenForYear(year)
    }

    private fun updateRecapSummaryState(manager: YearlyRecapManager) {
        val currentYear = manager.getCurrentYear()
        val years = manager.getAvailableRecapYears()
        val currentEntry = years.firstOrNull { it.year == currentYear }
        val showBanner = manager.isDecember() && !isDecemberBannerHidden(currentYear) && !_uiState.value.showWelcomeScreen
        _uiState.update { state ->
            state.copy(
                currentYear = currentYear,
                isDecemberRecapBannerVisible = showBanner,
                currentYearOpeningsCount = currentEntry?.totalOpenings ?: state.currentYearOpeningsCount,
                currentYearFavoriteLine = currentEntry?.favoriteLine ?: state.currentYearFavoriteLine,
                availableRecapYears = years
            )
        }
    }

    fun openYearlyRecap(year: Int = _uiState.value.currentYear) {
        markDecemberBannerHidden(year)
        val manager = yearlyRecapManager
        if (manager == null) {
            if (year == _uiState.value.currentYear) {
                _uiState.update { it.copy(isDecemberRecapBannerVisible = false) }
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val presentation = manager.getOrGenerateRecap(year)
            val years = manager.getAvailableRecapYears()
            val currentYear = manager.getCurrentYear()
            val currentEntry = years.firstOrNull { it.year == currentYear }
            val showBanner = manager.isDecember() &&
                !isDecemberBannerHidden(currentYear) &&
                !_uiState.value.showWelcomeScreen
            _uiState.update { state ->
                state.copy(
                    currentYear = currentYear,
                    isDecemberRecapBannerVisible = showBanner,
                    currentYearOpeningsCount = currentEntry?.totalOpenings ?: state.currentYearOpeningsCount,
                    currentYearFavoriteLine = currentEntry?.favoriteLine ?: state.currentYearFavoriteLine,
                    availableRecapYears = years,
                    activeRecapPresentation = presentation
                )
            }
        }
    }

    fun closeYearlyRecap() {
        _uiState.update { it.copy(activeRecapPresentation = null) }
    }

    fun dismissDecemberRecapBanner() {
        val currentYear = _uiState.value.currentYear
        markDecemberBannerHidden(currentYear)
        _uiState.update { it.copy(isDecemberRecapBannerVisible = false) }
    }

    override fun onCleared() {
        super.onCleared()
        tickerJob?.cancel()
        periodicSyncJob?.cancel()
        trafficRefreshJob?.cancel()
        webSearchJob?.cancel()
        updateJob?.cancel()
        currentVersionNotesJob?.cancel()
        refreshJob?.cancel()
        downloadDataJob?.cancel()
        gtfsSyncJob?.cancel()
        welcomeJob?.cancel()
        usageStatsPingJob?.cancel()
        routeDetailLoadJob?.cancel()
    }

    internal fun onClearedForTesting() {
        onCleared()
    }
}

class TransitBoardViewModelFactory(
    private val repository: IdelisRepository,
    private val preferencesManager: PreferencesManager? = null
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(TransitBoardViewModel::class.java)) {
            return TransitBoardViewModel(repository, preferencesManager) as T
        }
        throw IllegalArgumentException("Classe ViewModel inconnue: ${modelClass.name}")
    }
}
