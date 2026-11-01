package com.mediaguardian.app.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mediaguardian.core.designsystem.theme.Palette
import com.mediaguardian.feature.filemanager.navigation.FileManagerRoutes
import com.mediaguardian.feature.filemanager.navigation.browserRoute
import com.mediaguardian.feature.filemanager.navigation.fileManagerGraph
import com.mediaguardian.feature.media.navigation.MediaRoutes
import com.mediaguardian.feature.media.navigation.mediaGraph

/**
 * The three jobs of the app, one per tab: tidy media, measure what is big, and work on the files
 * themselves. The last two share a module but not a source of truth — the analysis tab reads the saved
 * index while the file tab reads the disk as it is now (ADR-0005), which is why they are peers here
 * rather than a page and a sub-page.
 */
enum class AppTab(val label: String, val startRoute: String, val destinationPattern: String, val icon: ImageVector) {
    MEDIA("媒体管家", MediaRoutes.HUB, MediaRoutes.HUB, Icons.Filled.PhotoLibrary),
    ANALYSIS("占用分析", FileManagerRoutes.SCAN, FileManagerRoutes.SCAN, Icons.Filled.Analytics),
    FILES("文件管理", browserRoute(""), FileManagerRoutes.BROWSER_PATTERN, Icons.Filled.FolderOpen),
}

/**
 * The app shell. Both feature modules contribute a navigation graph and know nothing about each
 * other, so a feature can be dropped or reordered without touching this file's siblings.
 */
@Composable
fun MediaGuardianApp(navController: NavHostController = rememberNavController()) {
    val entry by navController.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val currentTab = AppTab.entries.firstOrNull { it.destinationPattern == route }

    Scaffold(
        containerColor = Color.Transparent,
        // A deep screen such as the treemap owns the bottom edge for its own delete bar.
        bottomBar = {
            if (currentTab != null) {
                NavigationBar(containerColor = Palette.SurfaceRaised) {
                    AppTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = tab == currentTab,
                            onClick = { navController.navigateToTab(tab) },
                            icon = { Icon(imageVector = tab.icon, contentDescription = null) },
                            label = { Text(tab.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Palette.Primary,
                                selectedTextColor = Palette.Primary,
                                indicatorColor = Palette.SurfaceSunken,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = AppTab.MEDIA.startRoute,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            mediaGraph(onOpen = { navController.navigate(it) }, onBack = { navController.popBackStack() })
            fileManagerGraph(
                onOpenExplorer = { navController.navigate(it) },
                onOpenBrowser = { navController.navigate(it) },
                onOpenLive = { navController.navigate(FileManagerRoutes.LIVE) },
                onOpenTrash = { navController.navigate(FileManagerRoutes.TRASH) },
                onBack = { navController.popBackStack() },
            )
        }
    }
}

/**
 * Switching tabs returns to that tab's root instead of stacking another copy of it. The file tab's
 * root carries an empty path, which is what opens its volume picker.
 */
private fun NavHostController.navigateToTab(tab: AppTab) {
    navigate(tab.startRoute) {
        launchSingleTop = true
        restoreState = true
        popUpTo(graph.findStartDestination().id) { saveState = true }
    }
}
