package com.netflow.predict.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import com.netflow.predict.ui.screens.about.HowItWorksScreen
import com.netflow.predict.ui.screens.about.PrivacyPolicyScreen
import com.netflow.predict.ui.screens.activity.ActivityRoute
import com.netflow.predict.ui.screens.apps.AppDetailRoute
import com.netflow.predict.ui.screens.apps.AppsRoute
import com.netflow.predict.ui.screens.connection.ConnectionDetailRoute
import com.netflow.predict.ui.screens.home.HomeRoute
import com.netflow.predict.ui.screens.insights.InsightsRoute
import com.netflow.predict.ui.screens.settings.SettingsRoute
import com.netflow.predict.ui.state.ActivityFilter
import com.netflow.predict.ui.state.NavArgs
import com.netflow.predict.ui.theme.*

// ═════════════════════════════════════════════════════════════════════════════
//  App shell: bottom navigation bar and the NavHost with every screen.
//  Tabs keep their own state; everything opened from a screen is pushed on top
//  of it with a back arrow and no bottom bar.
// ═════════════════════════════════════════════════════════════════════════════

/** Horizontal offset fraction of the shared-axis transition used for pushed screens. */
private const val PushOffsetFraction = 10

/**
 * Main UI after onboarding. [pendingDestination] is a [NavArgs.EXTRA_DESTINATION] value from
 * a launch or notification intent; it is opened once, then [onPendingDestinationHandled] runs.
 */
@Composable
fun NetFlowAppShell(
    navController: NavHostController,
    pendingDestination: String?,
    onPendingDestinationHandled: () -> Unit,
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val selected = TopLevelDestination.entries.firstOrNull { backStackEntry?.destination.isOn(it.route) }
    // Before the graph is set there is no entry yet; the start destination is a tab.
    val showBar = backStackEntry == null || selected != null
    // Keeps the bar's highlight stable while it animates away towards a pushed screen.
    val lastSelected = remember { LastValue(TopLevelDestination.HOME) }
    val shownSelection = selected?.also { lastSelected.value = it } ?: lastSelected.value

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            AnimatedVisibility(
                visible = showBar,
                enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                NetFlowBottomBar(
                    selected = shownSelection,
                    onSelect = { destination ->
                        if (destination != selected) navController.navigateToTopLevel(destination)
                    },
                )
            }
        },
    ) { padding ->
        NetFlowNavHost(
            navController = navController,
            pendingDestination = pendingDestination,
            onPendingDestinationHandled = onPendingDestinationHandled,
            modifier = Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        )
    }
}

/** Plain holder for a value remembered across compositions without triggering recomposition. */
private class LastValue<T>(var value: T)

// ── Bottom bar ───────────────────────────────────────────────────────────────

@Composable
private fun NetFlowBottomBar(
    selected: TopLevelDestination,
    onSelect: (TopLevelDestination) -> Unit,
) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        TopLevelDestination.entries.forEach { destination ->
            val isSelected = destination == selected
            NavigationBarItem(
                selected = isSelected,
                onClick = { onSelect(destination) },
                icon = {
                    Icon(
                        imageVector = if (isSelected) destination.selectedIcon else destination.unselectedIcon,
                        contentDescription = null,
                    )
                },
                label = { Text(stringResource(destination.labelRes), maxLines = 1) },
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                    selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

// ── Navigation helpers ───────────────────────────────────────────────────────

private fun NavDestination?.isOn(route: String): Boolean =
    this?.hierarchy?.any { it.route == route } == true

/** Switches tabs, keeping each tab's state (standard bottom-navigation behaviour). */
private fun NavHostController.navigateToTopLevel(destination: TopLevelDestination) {
    navigate(destination.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Opens a [NavArgs.EXTRA_DESTINATION] value; unknown values are ignored. */
private fun NavHostController.openExternalDestination(target: String) {
    when {
        target == NavArgs.DESTINATION_INSIGHTS -> navigateToTopLevel(TopLevelDestination.INSIGHTS)
        target == NavArgs.DESTINATION_ACTIVITY -> navigateToTopLevel(TopLevelDestination.ACTIVITY)
        target.startsWith(NavArgs.DESTINATION_CONNECTION_PREFIX) -> {
            val id = target.removePrefix(NavArgs.DESTINATION_CONNECTION_PREFIX).toLongOrNull() ?: return
            navigate(Routes.connection(id)) { launchSingleTop = true }
        }
    }
}

// ── Transitions ──────────────────────────────────────────────────────────────

private val PushedRoutes = setOf(
    Routes.CONNECTION,
    Routes.APP,
    Routes.ACTIVITY_FILTERED,
    Routes.PRIVACY_POLICY,
    Routes.HOW_IT_WORKS,
)

private fun NavBackStackEntry.isPushed(): Boolean = destination.route in PushedRoutes

private fun AnimatedContentTransitionScope<NavBackStackEntry>.enter(): EnterTransition =
    if (targetState.isPushed()) {
        slideIntoContainer(
            towards = AnimatedContentTransitionScope.SlideDirection.Start,
            animationSpec = tween(Motion.DurationMedium, easing = Motion.EnterEasing),
            initialOffset = { it / PushOffsetFraction },
        ) + fadeIn(tween(Motion.DurationMedium))
    } else {
        fadeIn(tween(Motion.DurationMedium))
    }

private fun AnimatedContentTransitionScope<NavBackStackEntry>.exit(): ExitTransition =
    if (targetState.isPushed()) {
        slideOutOfContainer(
            towards = AnimatedContentTransitionScope.SlideDirection.Start,
            animationSpec = tween(Motion.DurationMedium, easing = Motion.EnterEasing),
            targetOffset = { it / PushOffsetFraction },
        ) + fadeOut(tween(Motion.DurationShort))
    } else {
        fadeOut(tween(Motion.DurationShort))
    }

private fun AnimatedContentTransitionScope<NavBackStackEntry>.popEnter(): EnterTransition =
    if (initialState.isPushed()) {
        slideIntoContainer(
            towards = AnimatedContentTransitionScope.SlideDirection.End,
            animationSpec = tween(Motion.DurationMedium, easing = Motion.EnterEasing),
            initialOffset = { it / PushOffsetFraction },
        ) + fadeIn(tween(Motion.DurationMedium))
    } else {
        fadeIn(tween(Motion.DurationMedium))
    }

private fun AnimatedContentTransitionScope<NavBackStackEntry>.popExit(): ExitTransition =
    if (initialState.isPushed()) {
        slideOutOfContainer(
            towards = AnimatedContentTransitionScope.SlideDirection.End,
            animationSpec = tween(Motion.DurationMedium, easing = Motion.EnterEasing),
            targetOffset = { it / PushOffsetFraction },
        ) + fadeOut(tween(Motion.DurationShort))
    } else {
        fadeOut(tween(Motion.DurationShort))
    }

// ── Graph ────────────────────────────────────────────────────────────────────

@Composable
private fun NetFlowNavHost(
    navController: NavHostController,
    pendingDestination: String?,
    onPendingDestinationHandled: () -> Unit,
    modifier: Modifier,
) {
    // Guarded so a quick double tap cannot pop the last tab and leave an empty screen.
    val back: () -> Unit = { if (navController.previousBackStackEntry != null) navController.popBackStack() }
    val openConnection: (Long) -> Unit = { navController.navigate(Routes.connection(it)) }
    val openApp: (String) -> Unit = { navController.navigate(Routes.app(it)) }
    val openDomainActivity: (String) -> Unit = { navController.navigate(Routes.activityFiltered(query = it)) }

    NavHost(
        navController = navController,
        startDestination = Routes.HOME,
        modifier = modifier,
        enterTransition = { enter() },
        exitTransition = { exit() },
        popEnterTransition = { popEnter() },
        popExitTransition = { popExit() },
    ) {
        composable(Routes.HOME) {
            HomeRoute(
                viewModel = hiltViewModel(),
                onNavigateToActivity = { filter ->
                    if (filter == null) {
                        navController.navigateToTopLevel(TopLevelDestination.ACTIVITY)
                    } else {
                        navController.navigate(Routes.activityFiltered(filter = filter))
                    }
                },
                onNavigateToInsights = { navController.navigateToTopLevel(TopLevelDestination.INSIGHTS) },
                onNavigateToApps = { navController.navigateToTopLevel(TopLevelDestination.APPS) },
                onNavigateToApp = openApp,
                onNavigateToConnection = openConnection,
                onNavigateToDomain = openDomainActivity,
            )
        }
        composable(Routes.ACTIVITY) {
            ActivityRoute(
                viewModel = hiltViewModel(),
                initialPackageName = null,
                initialQuery = null,
                initialFilter = null,
                onBack = null,
                onNavigateToConnection = openConnection,
            )
        }
        composable(
            route = Routes.ACTIVITY_FILTERED,
            arguments = listOf(
                navArgument(NavArgs.PACKAGE_NAME) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument(Routes.ARG_QUERY) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument(Routes.ARG_FILTER) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { entry ->
            val arguments = entry.arguments
            ActivityRoute(
                viewModel = hiltViewModel(),
                initialPackageName = arguments?.getString(NavArgs.PACKAGE_NAME),
                initialQuery = arguments?.getString(Routes.ARG_QUERY),
                initialFilter = arguments?.getString(Routes.ARG_FILTER)?.let { name ->
                    ActivityFilter.entries.firstOrNull { it.name == name }
                },
                onBack = back,
                onNavigateToConnection = openConnection,
            )
        }
        composable(Routes.APPS) {
            AppsRoute(viewModel = hiltViewModel(), onNavigateToApp = openApp)
        }
        composable(Routes.INSIGHTS) {
            InsightsRoute(
                viewModel = hiltViewModel(),
                onNavigateToConnection = openConnection,
                onNavigateToApp = openApp,
                onNavigateToDomain = openDomainActivity,
            )
        }
        composable(Routes.SETTINGS) {
            SettingsRoute(
                viewModel = hiltViewModel(),
                onNavigateToPrivacyPolicy = { navController.navigate(Routes.PRIVACY_POLICY) },
                onNavigateToHowItWorks = { navController.navigate(Routes.HOW_IT_WORKS) },
            )
        }
        composable(
            route = Routes.CONNECTION,
            arguments = listOf(navArgument(NavArgs.CONNECTION_ID) { type = NavType.LongType }),
        ) {
            ConnectionDetailRoute(
                viewModel = hiltViewModel(),
                onBack = back,
                onNavigateToApp = openApp,
            )
        }
        composable(
            route = Routes.APP,
            arguments = listOf(navArgument(NavArgs.PACKAGE_NAME) { type = NavType.StringType }),
        ) {
            AppDetailRoute(
                viewModel = hiltViewModel(),
                onBack = back,
                onNavigateToConnection = openConnection,
                onNavigateToActivity = { packageName ->
                    navController.navigate(Routes.activityFiltered(packageName = packageName))
                },
            )
        }
        composable(Routes.PRIVACY_POLICY) { PrivacyPolicyScreen(onBack = back) }
        composable(Routes.HOW_IT_WORKS) { HowItWorksScreen(onBack = back) }
    }

    // After NavHost in the same composition, so the graph is set when this runs.
    LaunchedEffect(pendingDestination) {
        val target = pendingDestination ?: return@LaunchedEffect
        navController.openExternalDestination(target)
        onPendingDestinationHandled()
    }
}
