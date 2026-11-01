package com.mediaguardian.feature.filemanager.live

import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.model.ScanPhase
import com.mediaguardian.core.common.model.ScanProgress
import com.mediaguardian.core.data.repository.LiveTreeSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The blank-treemap guard on the live page: a folder the walk has not reached yet must never be
 * reported as "empty", because that is indistinguishable from a real zero-byte directory to the
 * user. Only a finished scan may claim a layer truly has no bytes.
 */
class LiveScanEmptyMessageTest {

    private fun dir(path: String, bytes: Long): FileEntry = FileEntry(
        id = path.hashCode().toLong(),
        parentId = null,
        name = path.substringAfterLast('/'),
        path = path,
        sizeBytes = bytes,
        isDirectory = true,
        lastModifiedMillis = 0L,
        depth = path.count { it == '/' },
    )

    private fun tree(
        running: Boolean = false,
        done: Boolean = false,
        mode: AccessMode = AccessMode.WHOLE_VOLUME,
    ) = LiveTreeSnapshot(
        revision = 1L,
        running = running,
        done = done,
        mode = mode,
        rootPath = "/storage/emulated/0",
    )

    @Test
    fun `a layer with visible bytes needs no message`() {
        val message = liveTreemapEmptyMessage(tree(running = true), listOf(dir("/storage/emulated/0/DCIM", 12L)))
        assertEquals("", message)
    }

    @Test
    fun `while the walk runs a blank layer reads as still-loading, never as empty`() {
        val message = liveTreemapEmptyMessage(tree(running = true), emptyList())
        assertEquals("扫描还没走到这里，正在等待字节落地", message)
    }

    @Test
    fun `zero-byte placeholders are invisible cells so the layer still reads as loading`() {
        val message = liveTreemapEmptyMessage(
            tree(running = true),
            listOf(dir("/storage/emulated/0/Android", 0L), dir("/storage/emulated/0/Tencent", 0L)),
        )
        assertEquals("扫描还没走到这里，正在等待字节落地", message)
    }

    @Test
    fun `after a whole-volume scan a blank layer is reported as walked-and-blank, pointing at the explorer`() {
        val message = liveTreemapEmptyMessage(tree(done = true), emptyList())
        assertEquals("全盘扫描走完过这里且没记录到字节；如需核对真实文件，点右上角图标进资源管理器", message)
    }

    @Test
    fun `a partial-mode scan must never claim a folder is empty`() {
        val message = liveTreemapEmptyMessage(
            tree(done = true, mode = AccessMode.MEDIA_STORE),
            emptyList(),
        )
        assertEquals(
            "本轮是部分视图，扫描不会走进每个目录，这里只是没被覆盖到；点右上角图标到资源管理器看真实内容",
            message,
        )
    }

    @Test
    fun `the open-in-explorer id prefers the just-finished run over any stored ancestor`() {
        val state = LiveUiState(
            tree = tree(),
            folderPath = "/storage/emulated/0/DCIM",
            fallbackSnapshotId = 7L,
        )
        assertEquals(7L, state.openInExplorerSnapshotId)

        val withCurrentRun = state.copy(phase = ScanPhase.Indexed(42L, ScanProgress()))
        assertEquals(42L, withCurrentRun.openInExplorerSnapshotId)
    }
}
