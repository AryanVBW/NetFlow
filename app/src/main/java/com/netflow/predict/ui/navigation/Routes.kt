package com.netflow.predict.ui.navigation

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.ui.graphics.vector.ImageVector
import com.netflow.predict.R
import com.netflow.predict.ui.state.ActivityFilter
import com.netflow.predict.ui.state.NavArgs

// ═════════════════════════════════════════════════════════════════════════════
//  Routes. Argument names come from NavArgs so SavedStateHandle readers in the
//  ViewModels see the same keys.
// ═════════════════════════════════════════════════════════════════════════════

/** Route patterns and builders. */
object Routes {
    const val HOME = "home"
    const val APPS = "apps"
    const val INSIGHTS = "insights"
    const val SETTINGS = "settings"
    const val PRIVACY_POLICY = "privacy_policy"
    const val HOW_IT_WORKS = "how_it_works"

    /** Activity tab root. */
    const val ACTIVITY = "activity"

    /** Optional argument of [ACTIVITY_FILTERED]: pre-filled search. */
    const val ARG_QUERY = "query"

    /** Optional argument of [ACTIVITY_FILTERED]: an [ActivityFilter] name. */
    const val ARG_FILTER = "filter"

    private const val ACTIVITY_FILTERED_BASE = "activity_filtered"

    /** Activity opened from another screen, narrowed by app, search and/or filter; has a back arrow. */
    const val ACTIVITY_FILTERED = "$ACTIVITY_FILTERED_BASE?${NavArgs.PACKAGE_NAME}={${NavArgs.PACKAGE_NAME}}" +
        "&$ARG_QUERY={$ARG_QUERY}&$ARG_FILTER={$ARG_FILTER}"
    const val CONNECTION = "connection/{${NavArgs.CONNECTION_ID}}"
    const val APP = "app/{${NavArgs.PACKAGE_NAME}}"

    /** Activity narrowed to one app, a search and/or a filter. */
    fun activityFiltered(
        packageName: String? = null,
        query: String? = null,
        filter: ActivityFilter? = null,
    ): String {
        val params = buildList {
            if (packageName != null) add("${NavArgs.PACKAGE_NAME}=${Uri.encode(packageName)}")
            if (query != null) add("$ARG_QUERY=${Uri.encode(query)}")
            if (filter != null) add("$ARG_FILTER=${filter.name}")
        }
        return if (params.isEmpty()) ACTIVITY_FILTERED_BASE else "$ACTIVITY_FILTERED_BASE?${params.joinToString("&")}"
    }

    /** Connection detail for a database connection id. */
    fun connection(connectionId: Long): String = "connection/$connectionId"

    /** App detail for a package (or pseudo-package) name. */
    fun app(packageName: String): String = "app/${Uri.encode(packageName)}"
}

/** The five bottom-bar destinations, in bar order. */
enum class TopLevelDestination(
    val route: String,
    @StringRes val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    HOME(
        route = Routes.HOME,
        labelRes = R.string.nav_home,
        selectedIcon = Icons.Filled.Home,
        unselectedIcon = Icons.Outlined.Home,
    ),
    ACTIVITY(
        route = Routes.ACTIVITY,
        labelRes = R.string.nav_activity,
        selectedIcon = Icons.Filled.SwapVert,
        unselectedIcon = Icons.Outlined.SwapVert,
    ),
    APPS(
        route = Routes.APPS,
        labelRes = R.string.nav_apps,
        selectedIcon = Icons.Filled.Apps,
        unselectedIcon = Icons.Outlined.Apps,
    ),
    INSIGHTS(
        route = Routes.INSIGHTS,
        labelRes = R.string.nav_insights,
        selectedIcon = Icons.Filled.Insights,
        unselectedIcon = Icons.Outlined.Insights,
    ),
    SETTINGS(
        route = Routes.SETTINGS,
        labelRes = R.string.nav_settings,
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
    ),
}
