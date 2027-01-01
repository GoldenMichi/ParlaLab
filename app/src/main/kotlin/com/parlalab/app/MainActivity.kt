package com.parlalab.app

import android.media.AudioManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.parlalab.app.ui.*
import com.parlalab.app.ui.chat.*
import com.parlalab.app.ui.practice.*
import com.parlalab.app.ui.setup.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_MUSIC
        val container = (application as ParlaApp).container
        setContent { ParlaTheme { AppNavigation(container) } }
    }
}

private object Routes {
    const val HOME = "home"
    const val ROLEPLAY = "roleplay"
    const val ROLEPLAY_PRACTICE = "roleplay/practice"
    const val QA = "qa"
    const val QA_PRACTICE = "qa/practice"
    const val CHAT = "chat"
    const val CHAT_ROOM = "chat/{id}"
    const val QUICK = "quick"
    const val QUICK_PRACTICE = "quick/practice"
    const val STATS = "stats"
    const val SETTINGS = "settings"
}

@Composable
internal fun AppNavigation(container: AppContainer, nav: NavHostController = rememberNavController()) {
    val back: () -> Unit = { nav.popBackStack() }
    NavHost(navController = nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                onRoleplay = { nav.navigate(Routes.ROLEPLAY) }, onQa = { nav.navigate(Routes.QA) }, onChat = { nav.navigate(Routes.CHAT) },
                onQuick = { nav.navigate(Routes.QUICK) },
                onStats = { nav.navigate(Routes.STATS) }, onSettings = { nav.navigate(Routes.SETTINGS) }
            )
        }
        composable(Routes.ROLEPLAY) {
            RoleplaySetupScreen(viewModel { RoleplaySetupViewModel(container) }, back) { nav.navigate(Routes.ROLEPLAY_PRACTICE) }
        }
        composable(Routes.ROLEPLAY_PRACTICE) {
            RoleplayPracticeScreen(viewModel { RoleplayViewModel(container) }, viewModel { DrillViewModel(container) }, back)
        }
        composable(Routes.QA) {
            QaSetupScreen(viewModel { QaSetupViewModel(container) }, back) { nav.navigate(Routes.QA_PRACTICE) }
        }
        composable(Routes.QA_PRACTICE) {
            QaPracticeScreen(viewModel { QaViewModel(container) }, viewModel { DrillViewModel(container) }, back)
        }
        composable(Routes.CHAT) {
            ChatSetupScreen(viewModel { ChatSetupViewModel(container) }, back) { id -> nav.navigate("chat/$id") }
        }
        composable(Routes.CHAT_ROOM, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
            ChatScreen(viewModel { ChatViewModel(container, entry.arguments!!.getLong("id")) }, back)
        }
        composable(Routes.QUICK) {
            QuickSetupScreen(viewModel { QuickSetupViewModel(container) }, back) { nav.navigate(Routes.QUICK_PRACTICE) }
        }
        composable(Routes.QUICK_PRACTICE) {
            QuickPracticeScreen(viewModel { QuickViewModel(container) }, viewModel { DrillViewModel(container) }, back)
        }
        composable(Routes.STATS) { StatsScreen(viewModel { StatsViewModel(container) }, viewModel { DrillViewModel(container) }, back) }
        composable(Routes.SETTINGS) { SettingsScreen(viewModel { SettingsViewModel(container) }, back) }
    }
}
