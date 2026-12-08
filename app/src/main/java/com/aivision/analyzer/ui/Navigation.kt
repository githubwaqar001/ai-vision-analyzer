package com.aivision.analyzer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.aivision.analyzer.app

object Routes {
    const val HOME = "home"
    const val HISTORY = "history"
    const val REPORTS = "reports"
    const val MODELS = "models"
    const val SETTINGS = "settings"
    fun setup(videoId: Long) = "setup/$videoId"
    fun processing(analysisId: Long) = "processing/$analysisId"
    fun player(analysisId: Long) = "player/$analysisId"
    fun dashboard(analysisId: Long) = "dashboard/$analysisId"
    fun camera(record: Boolean) = "camera/$record"
}

/** Leaves the current flow and shows [route] on top of the home screen. */
fun NavHostController.replaceWith(route: String) = navigate(route) { popUpTo(Routes.HOME) }

@Composable
fun AppRoot() {
    val context = LocalContext.current
    val settings by context.app.settings.settings.collectAsStateWithLifecycle()
    AppTheme(settings.theme) {
        val nav = rememberNavController()
        val back: () -> Unit = { nav.popBackStack() }
        val longId = listOf(navArgument("id") { type = NavType.LongType })
        NavHost(nav, startDestination = Routes.HOME) {
            composable(Routes.HOME) { HomeScreen(nav) }
            composable("setup/{id}", longId) { SetupScreen(nav, it.arguments!!.getLong("id"), back) }
            composable("processing/{id}", longId) { ProcessingScreen(nav, it.arguments!!.getLong("id"), back) }
            composable("player/{id}", longId) { PlayerScreen(nav, it.arguments!!.getLong("id"), back) }
            composable("dashboard/{id}", longId) { DashboardScreen(nav, it.arguments!!.getLong("id"), back) }
            composable("camera/{record}", listOf(navArgument("record") { type = NavType.BoolType })) {
                CameraScreen(nav, it.arguments!!.getBoolean("record"), back)
            }
            composable(Routes.HISTORY) { HistoryScreen(nav, back) }
            composable(Routes.REPORTS) { ReportsScreen(back) }
            composable(Routes.MODELS) { ModelsScreen(back) }
            composable(Routes.SETTINGS) { SettingsScreen(back) }
        }
    }
}
