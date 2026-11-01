package com.mediaguardian.feature.media.common

import com.mediaguardian.core.common.model.ClusterBasis
import com.mediaguardian.core.common.model.JunkReason

/** A progress tick that names its own stage, because a screen can run more than one kind of work. */
data class MediaProgress(
    val done: Int,
    val total: Int,
    val stage: String,
    /** How far the *current* item has got, for work where one file takes minutes (video). */
    val fraction: Float = 0f,
)

/** The reason chips are the user's only view of the detectors, so they have to say something useful. */
fun JunkReason.label(): String = when (this) {
    JunkReason.BLURRY -> "模糊"
    JunkReason.UNDER_OR_OVER_EXPOSED -> "曝光异常"
    JunkReason.LOW_RESOLUTION -> "分辨率偏低"
    JunkReason.DUPLICATE_WORST -> "重复中较差"
    JunkReason.SCREENSHOT -> "截图"
    JunkReason.TINY_FILE -> "体积过小"
}

fun ClusterBasis.label(): String = when (this) {
    ClusterBasis.NEAR_DUPLICATE -> "相似照片"
    ClusterBasis.TIME -> "连拍时间窗"
    ClusterBasis.LOCATION -> "拍摄地点"
    ClusterBasis.DEVICE_BUCKET -> "相册目录"
}
