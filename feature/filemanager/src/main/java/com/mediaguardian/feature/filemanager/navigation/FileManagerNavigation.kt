package com.mediaguardian.feature.filemanager.navigation

import android.net.Uri
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.feature.filemanager.browser.FileBrowserScreen
import com.mediaguardian.feature.filemanager.explorer.ExplorerScreen
import com.mediaguardian.feature.filemanager.live.LiveScanScreen
import com.mediaguardian.feature.filemanager.scan.ScanScreen
import com.mediaguardian.feature.filemanager.trash.TrashScreen

/** Routes for the file-manager hub. The app shell owns the NavHost; it only adds this graph. */
object FileManagerRoutes {
    const val SCAN = "files/scan"
    const val EXPLORER = "files/explorer"
    const val LIVE = "files/live"
    const val BROWSER = "files/browser"
    const val TRASH = "files/trash"

    /**
     * The registered route pattern for the browser. The app shell compares the current destination
     * against *this* — not against the URI it navigated with — to decide which tab is lit.
     */
    const val BROWSER_PATTERN = "$BROWSER?${BrowserArgs.PATH}={${BrowserArgs.PATH}}"
}

/** Keys read by `ExplorerViewModel` from its SavedStateHandle; they must match [explorerRoute]. */
object ExplorerArgs {
    const val SNAPSHOT_ID = "snapshotId"
    const val PATH = "path"
    const val MODE = "mode"
    const val PARTIAL = "partial"
}

/** Keys read by `FileBrowserViewModel`; an empty path opens the volume picker. */
object BrowserArgs {
    const val PATH = "path"
}

/**
 * A directory path goes in as a query argument rather than a path segment: filesystem paths are
 * full of slashes, and navigation would read those as deeper routes.
 */
fun explorerRoute(snapshotId: Long, path: String, mode: AccessMode, partial: Boolean): String =
    "${FileManagerRoutes.EXPLORER}?" +
        "${ExplorerArgs.SNAPSHOT_ID}=$snapshotId" +
        "&${ExplorerArgs.PATH}=${Uri.encode(path)}" +
        "&${ExplorerArgs.MODE}=${mode.name}" +
        "&${ExplorerArgs.PARTIAL}=$partial"

/** Entry into the real file manager. An empty [path] opens its volume picker instead. */
fun browserRoute(path: String): String =
    "${FileManagerRoutes.BROWSER}?${BrowserArgs.PATH}=${Uri.encode(path.trimEnd('/'))}"

fun NavGraphBuilder.fileManagerGraph(
    onOpenExplorer: (String) -> Unit,
    onOpenBrowser: (String) -> Unit,
    onOpenLive: () -> Unit,
    onOpenTrash: () -> Unit,
    onBack: () -> Unit,
) {
    composable(FileManagerRoutes.SCAN) {
        ScanScreen(
            onOpenExplorer = onOpenExplorer,
            onOpenLive = onOpenLive,
            onOpenTrash = onOpenTrash,
        )
    }

    composable(FileManagerRoutes.LIVE) {
        LiveScanScreen(onBack = onBack, onOpenExplorer = onOpenExplorer, onOpenBrowser = onOpenBrowser)
    }

    composable(
        route = FileManagerRoutes.BROWSER_PATTERN,
        arguments = listOf(
            navArgument(BrowserArgs.PATH) { type = NavType.StringType; defaultValue = "" },
        ),
    ) {
        FileBrowserScreen(onBack = onBack, onOpenTrash = onOpenTrash)
    }

    composable(
        route = "${FileManagerRoutes.EXPLORER}?" +
            "${ExplorerArgs.SNAPSHOT_ID}={${ExplorerArgs.SNAPSHOT_ID}}" +
            "&${ExplorerArgs.PATH}={${ExplorerArgs.PATH}}" +
            "&${ExplorerArgs.MODE}={${ExplorerArgs.MODE}}" +
            "&${ExplorerArgs.PARTIAL}={${ExplorerArgs.PARTIAL}}",
        arguments = listOf(
            navArgument(ExplorerArgs.SNAPSHOT_ID) { type = NavType.LongType; defaultValue = 0L },
            navArgument(ExplorerArgs.PATH) { type = NavType.StringType; defaultValue = "" },
            navArgument(ExplorerArgs.MODE) { type = NavType.StringType; defaultValue = AccessMode.WHOLE_VOLUME.name },
            navArgument(ExplorerArgs.PARTIAL) { type = NavType.BoolType; defaultValue = false },
        ),
    ) {
        ExplorerScreen(onBack = onBack, onOpenBrowser = onOpenBrowser)
    }

    composable(FileManagerRoutes.TRASH) {
        TrashScreen(onBack = onBack)
    }
}
