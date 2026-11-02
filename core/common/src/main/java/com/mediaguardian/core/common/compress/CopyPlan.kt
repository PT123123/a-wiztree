package com.mediaguardian.core.common.compress

/**
 * Where a re-encode writes its copy, and when it should not start at all.
 *
 * These are the rules that decide a file name and refuse a doomed run, so they live apart from the
 * MediaCodec and Bitmap code that needs a device: a copy must never overwrite an earlier copy, and
 * a run that cannot fit must say so before spending minutes on it. Images and videos share them
 * because they fail the same way — a second run lands on the same name, and a full disk kills the
 * batch halfway through.
 */
object CopyPlan {

    /** The `.mg` mark tells our copies apart from the sources in a gallery. */
    const val MARK = ".mg"

    /**
     * The name to write, avoiding any name already in use.
     *
     * A previous run may have left a copy beside the source, and overwriting it would throw away a
     * file the user may still be looking at, so the next one is numbered instead. [suffix] is the
     * copy's own extension (`.jpg`, `.png`, `.mp4`), which is not always the source's: a PNG with
     * transparency stays a PNG.
     */
    fun outputName(sourceName: String, suffix: String, isTaken: (String) -> Boolean): String {
        val base = sourceName.substringBeforeLast('.', sourceName)
        var candidate = "$base$MARK$suffix"
        var index = 2
        while (isTaken(candidate)) {
            candidate = "$base$MARK($index)$suffix"
            index++
        }
        return candidate
    }

    /**
     * Why this re-encode must not start, or null when it may.
     *
     * The copy is discarded when it turns out bigger than the source, so the source's own size is
     * the worst case the write can reach — which is exactly what the disk has to have room for.
     * An unknown free space is not a reason to refuse: some volumes answer 0 rather than fail.
     *
     * [action] names what the user is about to do ("转码", "压缩") so the sentence reads as advice
     * rather than as an error code.
     */
    fun blocker(sourceBytes: Long, usableSpaceBytes: Long, action: String): String? {
        if (usableSpaceBytes <= 0L) return null
        if (usableSpaceBytes >= sourceBytes) return null
        return "目标目录只剩 ${usableSpaceBytes / 1024 / 1024} MB 空间，装不下可能的一份副本（原片 ${sourceBytes / 1024 / 1024} MB），先清理再$action。"
    }
}
