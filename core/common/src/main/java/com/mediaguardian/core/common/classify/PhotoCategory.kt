package com.mediaguardian.core.common.classify

import com.mediaguardian.core.common.quality.ScreenshotHeuristics
import com.mediaguardian.core.common.util.PathUtils
import kotlin.math.max

/**
 * Where a picture came from, as far as cheap evidence can tell. This is deliberately a *source*
 * split rather than a content split: every rule below reads something the library already carries
 * (folder, filename, EXIF header, aspect ratio), so classifying a whole album costs no pixel decoding
 * and can run before the heavy analysis pass.
 */
enum class PhotoCategory(val label: String) {
    ANIMATED("动图"),
    LONG_SCREENSHOT("长截图"),
    SCREENSHOT("截图"),
    SOCIAL_SAVED("社交另存"),
    DOWNLOAD("下载"),
    DOCUMENT_SCAN("文档扫描"),
    EDITED("修图导出"),
    CAMERA("相机拍摄"),
    NO_SOURCE("来源不明"),
}

/** The facts one picture brings to the rule table. */
data class PhotoEvidence(
    val displayName: String = "",
    val path: String? = null,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    /** EXIF carries a make, model, exposure or focal length — i.e. something photographed it. */
    val hasCameraExif: Boolean = false,
    /** MediaStore's own `is_screenshot`, when the row came from the provider. */
    val mediaStoreScreenshot: Boolean = false,
)

/** A category plus the sentence that justifies it; the UI shows the reason, not the rule id. */
data class CategoryDecision(
    val category: PhotoCategory,
    val reason: String,
)

/**
 * First match wins, in this order: a format fact (gif), then the capture UI's own traces, then the
 * folder that delivered the file, then editing marks, and only then EXIF — because a picture saved
 * out of WeChat keeps its camera tags and the user's question is where it came from, not what
 * shot it.
 */
object PhotoCategorizer {

    /** A stitched capture is much taller than any panel, so aspect alone separates it from a screenshot. */
    const val LONG_SCREENSHOT_MIN_RATIO: Float = 2.6f

    private val ANIMATED_EXTS = setOf("gif")

    private val SOCIAL_PATH_MARKERS = listOf(
        "/weixin/", "/wechat/", "/micromsg/", "/tencent/mm/", "/qqfile_recv/", "/qqimage/",
        "/whatsapp/", "/telegram/", "/instagram/", "/snapchat/", "/xiaohongshu/", "/rednote/",
        "/douyin/", "/kuaishou/",
    )

    private val DOWNLOAD_PATH_MARKERS = listOf("/download/", "/downloads/")

    private val SCAN_MARKERS = listOf("scan", "扫描", "ocr", "docx-cut")

    private val EDIT_MARKERS = listOf(
        "_edit", "edit_", "(edit", "-edit", "edited", "enhanced", "beautify", "remaster",
        "醒图", "美图", "vsco", "snapseed", "pitu", "meitu",
    )

    fun decide(evidence: PhotoEvidence): CategoryDecision {
        val path = evidence.path.orEmpty().lowercase()
        val name = (evidence.displayName.ifBlank { path.let { if (it.isEmpty()) "" else PathUtils.name(it) } }).lowercase()

        val extension = PathUtils.extension(evidence.path ?: evidence.displayName)
        if (extension in ANIMATED_EXTS) {
            return CategoryDecision(PhotoCategory.ANIMATED, "GIF 动图：重编码只会留下首帧，不参与压缩")
        }

        val screenshot = evidence.mediaStoreScreenshot ||
            ScreenshotHeuristics.fromPath(evidence.path) ||
            ScreenshotHeuristics.fromName(evidence.displayName)
        if (screenshot) {
            val ratio = aspectRatio(evidence.widthPx, evidence.heightPx)
            return if (ratio >= LONG_SCREENSHOT_MIN_RATIO) {
                CategoryDecision(PhotoCategory.LONG_SCREENSHOT, "截图目录/命名，且长宽比 ${oneDecimal(ratio)} 远超屏幕比例 — 拼接的长截图")
            } else {
                CategoryDecision(PhotoCategory.SCREENSHOT, "命中截图目录或 AOSP 截图命名")
            }
        }

        SOCIAL_PATH_MARKERS.firstOrNull { path.contains(it) }?.let { marker ->
            return CategoryDecision(PhotoCategory.SOCIAL_SAVED, "来自 $marker 目录，是聊天或社交软件另存的")
        }
        DOWNLOAD_PATH_MARKERS.firstOrNull { path.contains(it) }?.let {
            return CategoryDecision(PhotoCategory.DOWNLOAD, "在 Download 目录，是浏览器或应用下载的")
        }
        firstMarker(name to path, SCAN_MARKERS)?.let { marker ->
            return CategoryDecision(PhotoCategory.DOCUMENT_SCAN, "名字里带「$marker」，按文档扫描处理")
        }
        firstMarker(name to path, EDIT_MARKERS)?.let { marker ->
            return CategoryDecision(PhotoCategory.EDITED, "名字里带「$marker」，是修图软件导出的")
        }

        if (evidence.hasCameraExif) {
            return CategoryDecision(PhotoCategory.CAMERA, "EXIF 有机型或曝光参数，是相机拍的")
        }
        return CategoryDecision(PhotoCategory.NO_SOURCE, "既没有 EXIF 拍摄信息，也没有可辨认的来源目录")
    }

    /** Long edge over short edge, so orientation cannot change the verdict. */
    fun aspectRatio(widthPx: Int, heightPx: Int): Float {
        if (widthPx <= 0 || heightPx <= 0) return 0f
        return max(widthPx, heightPx).toFloat() / minOf(widthPx, heightPx).toFloat()
    }

    private fun firstMarker(haystacks: Pair<String, String>, markers: List<String>): String? =
        markers.firstOrNull { marker -> haystacks.first.contains(marker) || haystacks.second.contains(marker) }

    private fun oneDecimal(value: Float): String = ((value * 10f).toInt() / 10f).toString()
}
