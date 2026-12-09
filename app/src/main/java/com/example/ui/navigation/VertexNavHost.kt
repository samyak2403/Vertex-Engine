package com.example.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.R
import com.example.data.AppContainer
import com.example.ui.screens.AddProviderScreen
import com.example.ui.screens.ContentCatalogScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.DiscoveredSourcesScreen
import com.example.ui.screens.DiscoveryProgressScreen
import com.example.ui.screens.MediaDetailsScreen
import com.example.ui.screens.ProviderInfoScreen
import com.example.ui.screens.ProviderSettingsScreen
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SeasonsEpisodesScreen
import com.example.ui.screens.StreamInfoScreen
import com.example.ui.screens.TaskRunnerScreen
import com.example.ui.theme.ThemeMode
import com.example.viewmodel.CatalogBrowserViewModel
import com.example.viewmodel.DashboardViewModel
import com.example.viewmodel.DiscoveryViewModel
import com.example.viewmodel.MediaDetailViewModel
import com.example.viewmodel.ProviderSettingsViewModel
import com.example.viewmodel.TaskRunnerViewModel
import com.example.viewmodel.TaskWorkbenchTab

@Composable
fun VertexEngineApp(
    container: AppContainer,
    onThemeModeChanged: (ThemeMode) -> Unit
) {
    val navController = rememberNavController()

    val dashboardViewModel: DashboardViewModel = viewModel(
        factory = simpleFactory { DashboardViewModel(container.providerRepository, container.themePreferences) }
    )
    val discoveryViewModel: DiscoveryViewModel = viewModel(
        factory = simpleFactory { DiscoveryViewModel(container.providerRepository) }
    )
    val browserViewModel: CatalogBrowserViewModel = viewModel(
        factory = simpleFactory { CatalogBrowserViewModel(container.providerRepository) }
    )
    val detailViewModel: MediaDetailViewModel = viewModel(
        factory = simpleFactory { MediaDetailViewModel(container.providerRepository) }
    )
    val settingsViewModel: ProviderSettingsViewModel = viewModel(
        factory = simpleFactory { ProviderSettingsViewModel(container.providerRepository) }
    )
    val taskRunnerViewModel: TaskRunnerViewModel = viewModel(
        factory = simpleFactory { TaskRunnerViewModel(container.providerRepository) }
    )

    val dashboardState by dashboardViewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(dashboardState.themeMode) {
        onThemeModeChanged(dashboardState.themeMode)
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val isTopLevel = currentDestination?.hasRoute<DashboardRoute>() == true ||
        currentDestination?.hasRoute<AddProviderRoute>() == true

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        val navHostContent: @Composable (Modifier) -> Unit = { hostModifier ->
            NavHost(
                navController = navController,
                startDestination = DashboardRoute,
                modifier = hostModifier
            ) {
                // 1. Provider Dashboard
                composable<DashboardRoute> {
                    LaunchedEffect(Unit) {
                        dashboardViewModel.refreshCacheCount()
                    }
                    DashboardScreen(
                        uiState = dashboardState,
                        onAddProviderClick = { navController.navigate(AddProviderRoute) },
                        onInspectProvider = { id -> navController.navigate(ProviderInfoRoute(id)) },
                        onBrowseCatalog = { id -> navController.navigate(ContentCatalogRoute(id)) },
                        onSearchProvider = { id -> navController.navigate(SearchRoute(id)) },
                        onOpenTaskRunner = { id, tabIndex ->
                            navController.navigate(TaskRunnerRoute(providerId = id, initialTabIndex = tabIndex))
                        },
                        onOpenSettings = { id -> navController.navigate(ProviderSettingsRoute(id)) },
                        onToggleEnabled = dashboardViewModel::toggleProviderEnabled,
                        onToggleTheme = {
                            val next = if (dashboardState.themeMode == ThemeMode.LIGHT) ThemeMode.DARK else ThemeMode.LIGHT
                            dashboardViewModel.setThemeMode(next)
                        },
                        onClearCache = dashboardViewModel::clearCache,
                        onConsumeMessage = dashboardViewModel::consumeStatusMessage
                    )
                }

                // 2. Add Website Provider
                composable<AddProviderRoute> {
                    val discoveryState by discoveryViewModel.uiState.collectAsStateWithLifecycle()
                    AddProviderScreen(
                        uiState = discoveryState,
                        onNavigateBack = { navController.popBackStack() },
                        onUrlChange = discoveryViewModel::onUrlChange,
                        onAllowHttpChange = discoveryViewModel::onAllowHttpChange,
                        onWebViewModeChange = discoveryViewModel::onWebViewModeChange,
                        onUserAgentProfileChange = discoveryViewModel::onUserAgentProfileChange,
                        onDeepDomClusteringChange = discoveryViewModel::onDeepDomClusteringChange,
                        onInspectSitemapChange = discoveryViewModel::onInspectSitemapChange,
                        onInspectFeedsChange = discoveryViewModel::onInspectFeedsChange,
                        onHeaderKeyChange = discoveryViewModel::onHeaderKeyChange,
                        onHeaderValueChange = discoveryViewModel::onHeaderValueChange,
                        onAddHeader = discoveryViewModel::addCustomHeader,
                        onRemoveHeader = discoveryViewModel::removeCustomHeader,
                        onStartDiscovery = {
                            val state = discoveryViewModel.uiState.value
                            navController.navigate(
                                DiscoveryProgressRoute(
                                    targetUrl = state.inputUrl,
                                    allowHttp = state.allowHttp,
                                    inspectSitemap = state.inspectSitemap,
                                    inspectFeeds = state.inspectFeeds
                                )
                            )
                        },
                        onManifestUrlChange = discoveryViewModel::onManifestUrlChange,
                        onFetchManifest = discoveryViewModel::fetchManifest,
                        onImportManifestEntry = discoveryViewModel::importManifestProvider,
                        onImportAllManifestEntries = discoveryViewModel::importAllManifestProviders
                    )
                }

                // 3. Provider Discovery Progress
                composable<DiscoveryProgressRoute> { entry ->
                    val route = entry.toRoute<DiscoveryProgressRoute>()
                    val discoveryState by discoveryViewModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(route.targetUrl, route.allowHttp, route.inspectSitemap, route.inspectFeeds) {
                        discoveryViewModel.startDiscovery(
                            targetUrl = route.targetUrl,
                            allowHttp = route.allowHttp,
                            inspectSitemap = route.inspectSitemap,
                            inspectFeeds = route.inspectFeeds
                        )
                    }
                    DiscoveryProgressScreen(
                        uiState = discoveryState,
                        onNavigateBack = {
                            if (discoveryState.isRunning) discoveryViewModel.cancelDiscovery()
                            navController.popBackStack()
                        },
                        onCancelDiscovery = discoveryViewModel::cancelDiscovery,
                        onRetryDiscovery = {
                            discoveryViewModel.startDiscovery(
                                targetUrl = route.targetUrl,
                                allowHttp = route.allowHttp,
                                inspectSitemap = route.inspectSitemap,
                                inspectFeeds = route.inspectFeeds
                            )
                        },
                        onOpenProviderInfo = { id ->
                            navController.navigate(ProviderInfoRoute(id))
                        },
                        onOpenDiscoveredSources = { id ->
                            navController.navigate(DiscoveredSourcesRoute(id))
                        },
                        onOpenCatalog = { id ->
                            navController.navigate(ContentCatalogRoute(id))
                        },
                        onOpenTaskRunner = { id ->
                            navController.navigate(TaskRunnerRoute(providerId = id, initialTabIndex = 0))
                        }
                    )
                }

                // 4. Provider Information
                composable<ProviderInfoRoute> { entry ->
                    val route = entry.toRoute<ProviderInfoRoute>()
                    val browserState by browserViewModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(route.providerId) {
                        browserViewModel.loadProvider(route.providerId, forceRefresh = true)
                    }
                    ProviderInfoScreen(
                        uiState = browserState,
                        onNavigateBack = { navController.popBackStack() },
                        onOpenSources = { id -> navController.navigate(DiscoveredSourcesRoute(id)) },
                        onOpenCatalog = { id -> navController.navigate(ContentCatalogRoute(id)) },
                        onOpenSearch = { id -> navController.navigate(SearchRoute(id)) },
                        onOpenTaskRunner = { id, tabIndex ->
                            navController.navigate(TaskRunnerRoute(providerId = id, initialTabIndex = tabIndex))
                        },
                        onOpenSettings = { id -> navController.navigate(ProviderSettingsRoute(id)) },
                        onReDiscover = { url, allowHttp ->
                            navController.navigate(DiscoveryProgressRoute(targetUrl = url, allowHttp = allowHttp))
                        }
                    )
                }

                // 5. Discovered API & Data Sources
                composable<DiscoveredSourcesRoute> { entry ->
                    val route = entry.toRoute<DiscoveredSourcesRoute>()
                    val browserState by browserViewModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(route.providerId) {
                        browserViewModel.loadProvider(route.providerId)
                    }
                    DiscoveredSourcesScreen(
                        uiState = browserState,
                        onNavigateBack = { navController.popBackStack() }
                    )
                }

                // 6. Content Catalog
                composable<ContentCatalogRoute> { entry ->
                    val route = entry.toRoute<ContentCatalogRoute>()
                    val browserState by browserViewModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(route.providerId) {
                        browserViewModel.loadProvider(route.providerId)
                    }
                    ContentCatalogScreen(
                        uiState = browserState,
                        onNavigateBack = { navController.popBackStack() },
                        onSelectCatalog = { item -> browserViewModel.selectCatalog(route.providerId, item) },
                        onSelectSubCategory = { sub -> browserViewModel.selectSubCategory(route.providerId, sub) },
                        onRefreshCatalog = { browserViewModel.refreshCurrentView(route.providerId) },
                        onSetLayoutMode = browserViewModel::setLayoutMode,
                        onCategorySearchQueryChange = browserViewModel::onCategorySearchQueryChange,
                        onLoadNextPage = { browserViewModel.loadNextPage(route.providerId) },
                        onOpenSearch = { navController.navigate(SearchRoute(route.providerId)) },
                        onOpenMediaDetails = { post ->
                            navController.navigate(
                                MediaDetailsRoute(
                                    providerId = route.providerId,
                                    contentUrl = post.contentUrl,
                                    fallbackTitle = post.title
                                )
                            )
                        },
                        onQuickPlay = { post ->
                            navController.navigate(
                                StreamInfoRoute(
                                    providerId = route.providerId,
                                    contentUrl = post.contentUrl,
                                    mediaTitle = post.title
                                )
                            )
                        },
                        onOpenCategoryInLiveBrowser = { url, title ->
                            navController.navigate(
                                StreamInfoRoute(
                                    providerId = route.providerId,
                                    contentUrl = url,
                                    mediaTitle = title
                                )
                            )
                        },
                        onOpenCategoryPost = { post ->
                            browserViewModel.drillIntoCategory(route.providerId, post)
                        },
                        onNavigateUpCategoryDrill = {
                            browserViewModel.navigateUpCategoryDrill(route.providerId)
                        }
                    )
                }

                // 7. Search
                composable<SearchRoute> { entry ->
                    val route = entry.toRoute<SearchRoute>()
                    val browserState by browserViewModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(route.providerId) {
                        browserViewModel.loadProvider(route.providerId)
                    }
                    SearchScreen(
                        uiState = browserState,
                        onNavigateBack = { navController.popBackStack() },
                        onQueryChange = browserViewModel::onSearchQueryChange,
                        onSubmitSearch = { browserViewModel.executeSearch(route.providerId, page = 1, append = false) },
                        onLoadNextPage = {
                            browserViewModel.executeSearch(
                                providerId = route.providerId,
                                page = browserState.searchPage + 1,
                                append = true
                            )
                        },
                        onOpenMediaDetails = { post ->
                            navController.navigate(
                                MediaDetailsRoute(
                                    providerId = route.providerId,
                                    contentUrl = post.contentUrl,
                                    fallbackTitle = post.title
                                )
                            )
                        },
                        onQuickPlay = { post ->
                            navController.navigate(
                                StreamInfoRoute(
                                    providerId = route.providerId,
                                    contentUrl = post.contentUrl,
                                    mediaTitle = post.title
                                )
                            )
                        },
                        onOpenCategoryPost = { post ->
                            browserViewModel.drillIntoCategory(route.providerId, post)
                            navController.navigate(ContentCatalogRoute(route.providerId)) {
                                launchSingleTop = true
                            }
                        }
                    )
                }

                // 8. Movie / Series Details
                composable<MediaDetailsRoute> { entry ->
                    val route = entry.toRoute<MediaDetailsRoute>()
                    val detailState by detailViewModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(route.providerId, route.contentUrl, route.fallbackTitle) {
                        detailViewModel.loadMetadata(
                            providerId = route.providerId,
                            contentUrl = route.contentUrl,
                            fallbackTitle = route.fallbackTitle
                        )
                    }
                    MediaDetailsScreen(
                        uiState = detailState,
                        fallbackTitle = route.fallbackTitle,
                        contentUrl = route.contentUrl,
                        onNavigateBack = { navController.popBackStack() },
                        onOpenEpisodes = { seasonUrl, title ->
                            navController.navigate(
                                SeasonsEpisodesRoute(
                                    providerId = route.providerId,
                                    seasonUrl = seasonUrl,
                                    seriesTitle = title
                                )
                            )
                        },
                        onOpenStreams = { url, title ->
                            navController.navigate(
                                StreamInfoRoute(
                                    providerId = route.providerId,
                                    contentUrl = url,
                                    mediaTitle = title
                                )
                            )
                        },
                        onOpenListingPost = { post ->
                            if (post.isCategoryCard) {
                                browserViewModel.drillIntoCategory(route.providerId, post)
                                navController.navigate(ContentCatalogRoute(route.providerId)) {
                                    launchSingleTop = true
                                }
                            } else {
                                navController.navigate(
                                    MediaDetailsRoute(
                                        providerId = route.providerId,
                                        contentUrl = post.contentUrl,
                                        fallbackTitle = post.title
                                    )
                                )
                            }
                        },
                        onQuickPlayListingPost = { post ->
                            navController.navigate(
                                StreamInfoRoute(
                                    providerId = route.providerId,
                                    contentUrl = post.contentUrl,
                                    mediaTitle = post.title
                                )
                            )
                        },
                        onToggleRawDetails = detailViewModel::toggleRawMetadataOverride,
                        onRetry = detailViewModel::retryMetadata,
                        onSearchTitle = { query ->
                            browserViewModel.onSearchQueryChange(query)
                            browserViewModel.executeSearch(route.providerId, page = 1, append = false)
                            navController.navigate(SearchRoute(route.providerId))
                        }
                    )
                }

                // 9. Seasons and Episodes
                composable<SeasonsEpisodesRoute> { entry ->
                    val route = entry.toRoute<SeasonsEpisodesRoute>()
                    val detailState by detailViewModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(route.providerId, route.seasonUrl) {
                        detailViewModel.loadEpisodes(route.providerId, route.seasonUrl)
                    }
                    SeasonsEpisodesScreen(
                        uiState = detailState,
                        seriesTitle = route.seriesTitle,
                        seasonUrl = route.seasonUrl,
                        onNavigateBack = { navController.popBackStack() },
                        onSelectSeason = detailViewModel::selectSeasonFilter,
                        onEpisodeClick = { ep ->
                            navController.navigate(
                                StreamInfoRoute(
                                    providerId = route.providerId,
                                    contentUrl = ep.episodeUrl,
                                    mediaTitle = ep.title
                                )
                            )
                        },
                        onRetry = detailViewModel::retryEpisodes,
                        onOpenLiveBrowser = { url, title ->
                            navController.navigate(
                                StreamInfoRoute(
                                    providerId = route.providerId,
                                    contentUrl = url,
                                    mediaTitle = title
                                )
                            )
                        },
                        onSearchSeries = { query ->
                            if (query.isNotBlank()) {
                                browserViewModel.onSearchQueryChange(query)
                                browserViewModel.executeSearch(route.providerId, page = 1, append = false)
                            }
                            navController.navigate(SearchRoute(route.providerId))
                        }
                    )
                }

                // 10. Stream Information + Embedded Media3 ExoPlayer
                composable<StreamInfoRoute> { entry ->
                    val route = entry.toRoute<StreamInfoRoute>()
                    val detailState by detailViewModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(route.providerId, route.contentUrl, route.mediaTitle) {
                        detailViewModel.loadStreams(
                            providerId = route.providerId,
                            contentUrl = route.contentUrl,
                            fallbackTitle = route.mediaTitle
                        )
                    }
                    StreamInfoScreen(
                        uiState = detailState,
                        mediaTitle = route.mediaTitle,
                        okHttpClient = container.providerRepository.okHttpClient(),
                        onNavigateBack = { navController.popBackStack() },
                        onSelectStream = detailViewModel::selectStream,
                        onSetViewportMode = detailViewModel::setViewportMode,
                        onSelectSnifferUrl = detailViewModel::selectSnifferUrl,
                        onLiveStreamCaptured = detailViewModel::onLiveStreamCaptured,
                        onPlayCapturedInMedia3 = detailViewModel::playCapturedInMedia3,
                        onRetryDeepScan = detailViewModel::retryDeepStreamScan,
                        onSyncCookies = detailViewModel::syncLiveBrowserCookies,
                        onFailoverStreamSelected = detailViewModel::onFailoverStreamSelected,
                        onSearchTitle = { query ->
                            if (query.isNotBlank()) {
                                browserViewModel.onSearchQueryChange(query)
                                browserViewModel.executeSearch(route.providerId, page = 1, append = false)
                            }
                            navController.navigate(SearchRoute(route.providerId))
                        }
                    )
                }

                // 11. Provider Settings
                composable<ProviderSettingsRoute> { entry ->
                    val route = entry.toRoute<ProviderSettingsRoute>()
                    val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(route.providerId) {
                        settingsViewModel.load(route.providerId)
                    }
                    ProviderSettingsScreen(
                        uiState = settingsState,
                        onNavigateBack = { navController.popBackStack() },
                        onNameChange = settingsViewModel::onNameChange,
                        onEnabledChange = settingsViewModel::onEnabledChange,
                        onAllowHttpChange = settingsViewModel::onAllowHttpChange,
                        onWebViewModeChange = settingsViewModel::onWebViewModeChange,
                        onUserAgentProfileChange = settingsViewModel::onUserAgentProfileChange,
                        onDeepDomClusteringChange = settingsViewModel::onDeepDomClusteringChange,
                        onParsingStrategyChange = settingsViewModel::onParsingStrategyChange,
                        onPaginationStrategyChange = settingsViewModel::onPaginationStrategyChange,
                        onCustomRulesChange = settingsViewModel::onCustomRulesChange,
                        onRunLivePreview = settingsViewModel::runLiveRulePreview,
                        onHeaderKeyChange = settingsViewModel::onHeaderKeyChange,
                        onHeaderValueChange = settingsViewModel::onHeaderValueChange,
                        onAddHeader = settingsViewModel::addHeader,
                        onRemoveHeader = settingsViewModel::removeHeader,
                        onSave = settingsViewModel::saveChanges,
                        onClearCache = settingsViewModel::clearCache,
                        onReDiscover = { url, allowHttp ->
                            navController.navigate(DiscoveryProgressRoute(targetUrl = url, allowHttp = allowHttp))
                        },
                        onDelete = settingsViewModel::deleteProvider,
                        onConsumeFeedback = settingsViewModel::consumeFeedback
                    )
                }

                // 12. Interactive 6-Task Runner & Single-File .vertex.json Bundle Workbench
                composable<TaskRunnerRoute> { entry ->
                    val route = entry.toRoute<TaskRunnerRoute>()
                    val taskRunnerState by taskRunnerViewModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(route.providerId, route.initialTabIndex) {
                        if (route.providerId.isNotBlank()) {
                            taskRunnerViewModel.loadProvider(route.providerId)
                        }
                        val tab = if (route.initialTabIndex == 1) {
                            TaskWorkbenchTab.SINGLE_FILE_BUNDLE
                        } else {
                            TaskWorkbenchTab.LIVE_TASK_RUNNER
                        }
                        taskRunnerViewModel.selectTab(tab)
                    }
                    TaskRunnerScreen(
                        uiState = taskRunnerState,
                        onNavigateBack = { navController.popBackStack() },
                        onSelectTab = taskRunnerViewModel::selectTab,
                        onSelectBundleCodeFormat = taskRunnerViewModel::selectBundleCodeFormat,
                        onSelectTask = taskRunnerViewModel::selectTask,
                        onPrimaryInputChange = taskRunnerViewModel::onPrimaryInputChange,
                        onPageChange = taskRunnerViewModel::onPageChange,
                        onRunSelectedTask = taskRunnerViewModel::runSelectedTask,
                        onRunFullPipeline = taskRunnerViewModel::runFullPipeline,
                        onToggleImportDialog = taskRunnerViewModel::toggleImportDialog,
                        onImportJsonInputChange = taskRunnerViewModel::onImportJsonInputChange,
                        onImportBundleJson = { rawJson ->
                            taskRunnerViewModel.importBundleFromJson(rawJson)
                        },
                        onNotifyFeedback = taskRunnerViewModel::notifyFeedback,
                        onConsumeFeedback = taskRunnerViewModel::consumeFeedback,
                        onOpenMediaDetails = { post ->
                            val activeProviderId = taskRunnerState.providerConfig?.id ?: route.providerId
                            if (activeProviderId.isNotBlank()) {
                                navController.navigate(
                                    MediaDetailsRoute(
                                        providerId = activeProviderId,
                                        contentUrl = post.contentUrl,
                                        fallbackTitle = post.title
                                    )
                                )
                            }
                        },
                        onOpenStreamPlayer = { url, title ->
                            val activeProviderId = taskRunnerState.providerConfig?.id ?: route.providerId
                            if (activeProviderId.isNotBlank()) {
                                navController.navigate(
                                    StreamInfoRoute(
                                        providerId = activeProviderId,
                                        contentUrl = url,
                                        mediaTitle = title
                                    )
                                )
                            }
                        }
                    )
                }
            }
        }

        if (useRail && isTopLevel) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail(
                    containerColor = MaterialTheme.colorScheme.surface
                ) {
                    val dashboardSelected = currentDestination?.hasRoute<DashboardRoute>() == true
                    val addSelected = currentDestination?.hasRoute<AddProviderRoute>() == true
                    NavigationRailItem(
                        selected = dashboardSelected,
                        onClick = {
                            navController.navigate(DashboardRoute) {
                                launchSingleTop = true
                                popUpTo(DashboardRoute) { inclusive = false }
                            }
                        },
                        icon = {
                            Icon(
                                if (dashboardSelected) Icons.Filled.Dashboard else Icons.Outlined.Dashboard,
                                contentDescription = stringResource(R.string.nav_dashboard)
                            )
                        },
                        label = { Text(stringResource(R.string.nav_dashboard)) },
                        modifier = Modifier.testTag("rail_dashboard")
                    )
                    NavigationRailItem(
                        selected = addSelected,
                        onClick = {
                            navController.navigate(AddProviderRoute) { launchSingleTop = true }
                        },
                        icon = {
                            Icon(
                                if (addSelected) Icons.Filled.AddCircle else Icons.Outlined.AddCircleOutline,
                                contentDescription = stringResource(R.string.nav_add)
                            )
                        },
                        label = { Text(stringResource(R.string.nav_add)) },
                        modifier = Modifier.testTag("rail_add")
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    navHostContent(Modifier.fillMaxSize())
                }
            }
        } else {
            Scaffold(
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (isTopLevel) {
                        val dashboardSelected = currentDestination?.hasRoute<DashboardRoute>() == true
                        val addSelected = currentDestination?.hasRoute<AddProviderRoute>() == true
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            NavigationBarItem(
                                selected = dashboardSelected,
                                onClick = {
                                    navController.navigate(DashboardRoute) {
                                        launchSingleTop = true
                                        popUpTo(DashboardRoute) { inclusive = false }
                                    }
                                },
                                icon = {
                                    Icon(
                                        if (dashboardSelected) Icons.Filled.Dashboard else Icons.Outlined.Dashboard,
                                        contentDescription = stringResource(R.string.nav_dashboard)
                                    )
                                },
                                label = { Text(stringResource(R.string.nav_dashboard)) },
                                modifier = Modifier.testTag("bottom_nav_dashboard")
                            )
                            NavigationBarItem(
                                selected = addSelected,
                                onClick = {
                                    navController.navigate(AddProviderRoute) { launchSingleTop = true }
                                },
                                icon = {
                                    Icon(
                                        if (addSelected) Icons.Filled.AddCircle else Icons.Outlined.AddCircleOutline,
                                        contentDescription = stringResource(R.string.nav_add)
                                    )
                                },
                                label = { Text(stringResource(R.string.nav_add)) },
                                modifier = Modifier.testTag("bottom_nav_add")
                            )
                        }
                    }
                }
            ) { innerPadding ->
                navHostContent(Modifier.fillMaxSize().padding(innerPadding))
            }
        }
    }
}

private inline fun <reified T : ViewModel> simpleFactory(crossinline creator: () -> T): ViewModelProvider.Factory {
    return object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
    }
}
