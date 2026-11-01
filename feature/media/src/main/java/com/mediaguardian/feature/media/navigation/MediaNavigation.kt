package com.mediaguardian.feature.media.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.mediaguardian.feature.media.category.CategoryScreen
import com.mediaguardian.feature.media.cluster.ClusterScreen
import com.mediaguardian.feature.media.compress.CompressScreen
import com.mediaguardian.feature.media.detect.DetectScreen
import com.mediaguardian.feature.media.hub.MediaHubScreen

/** Routes for the media half of the app; the app shell owns the NavHost and adds this graph. */
object MediaRoutes {
    const val HUB = "media"
    const val CLUSTER = "media/cluster"
    const val CATEGORY = "media/category"
    const val DETECT = "media/detect"
    const val COMPRESS = "media/compress"
}

fun NavGraphBuilder.mediaGraph(
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
) {
    composable(MediaRoutes.HUB) {
        MediaHubScreen(
            onOpenCluster = { onOpen(MediaRoutes.CLUSTER) },
            onOpenCategory = { onOpen(MediaRoutes.CATEGORY) },
            onOpenDetect = { onOpen(MediaRoutes.DETECT) },
            onOpenCompress = { onOpen(MediaRoutes.COMPRESS) },
        )
    }

    composable(MediaRoutes.CLUSTER) {
        ClusterScreen(onBack = onBack)
    }

    composable(MediaRoutes.CATEGORY) {
        CategoryScreen(onBack = onBack)
    }

    composable(MediaRoutes.DETECT) {
        DetectScreen(onBack = onBack)
    }

    composable(MediaRoutes.COMPRESS) {
        CompressScreen(onBack = onBack)
    }
}
