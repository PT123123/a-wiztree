package com.mediaguardian.core.data.repository

import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The in-memory roll-up tree behind the live treemap. Directory identity here is the path, so these
 * cases focus on what the UI cannot recover on its own: whether a folder is reachable from the walk
 * root, and whether drilling by path finds the right children.
 */
class LiveTreeRepositoryTest {

    private val root = "/storage/emulated/0"

    private fun dir(path: String, bytes: Long, engineId: Long = path.hashCode().toLong()): FileEntry = FileEntry(
        id = engineId,
        parentId = null,
        name = path.substringAfterLast('/'),
        path = path,
        sizeBytes = bytes,
        isDirectory = true,
        lastModifiedMillis = 0L,
        depth = path.count { it == '/' },
    )

    private fun started(mode: AccessMode = AccessMode.WHOLE_VOLUME): LiveTreeRepository {
        val repo = LiveTreeRepository()
        repo.begin(root, mode)
        return repo
    }

    @Test
    fun `a walk with no ticks still exposes the root so the page has somewhere to start`() {
        val repo = started()
        val snapshot = repo.snapshot.value

        assertTrue("begin() must mark the run as running", snapshot.running)
        assertEquals(root, snapshot.rootPath)
        assertNotNull(repo.nodeAt(root))
        assertEquals(emptyList<FileEntry>(), repo.childrenOf(root))
    }

    @Test
    fun `children are reachable from the root and ordered by bytes`() {
        val repo = started()
        repo.merge(listOf(dir("$root/DCIM", 100), dir("$root/Download", 900), dir("$root/Music", 400)))

        assertEquals(listOf("Download", "Music", "DCIM"), repo.childrenOf(root).map { it.name })
        assertEquals(1_400L, repo.childrenOf(root).sumOf { it.sizeBytes })
    }

    @Test
    fun `a re-reported roll-up updates the size in place instead of duplicating the folder`() {
        val repo = started()
        repo.merge(listOf(dir("$root/DCIM", 100)))
        repo.merge(listOf(dir("$root/DCIM", 250)))

        val children = repo.childrenOf(root)
        assertEquals("folder reported twice", 1, children.size)
        assertEquals(250L, children.single().sizeBytes)
    }

    @Test
    fun `an unreported ancestor is materialised so the deep folder stays reachable`() {
        val repo = started()
        repo.merge(listOf(dir("$root/Android/media/app/cache", 77)))

        val android = repo.nodeAt("$root/Android")
        assertNotNull("placeholder for an ancestor the tick never carried", android)
        assertTrue("placeholder must still be a folder", android!!.isDirectory)
        assertEquals(listOf("media"), repo.childrenOf("$root/Android").map { it.name })
        val cache = repo.childrenOf("$root/Android/media/app").single()
        assertEquals("cache", cache.name)
        assertEquals(77L, cache.sizeBytes)
    }

    @Test
    fun `breadcrumb walks from the root down and never leaves the scanned volume`() {
        val repo = started()
        repo.merge(listOf(dir("$root/DCIM/Camera", 42)))

        val chain = repo.breadcrumbOf("$root/DCIM/Camera")
        assertEquals(listOf(root, "$root/DCIM", "$root/DCIM/Camera"), chain.map { it.path })
        assertEquals("Camera", chain.last().name)
        assertNull(repo.nodeAt("$root/DCIM/Panorama"))
    }

    @Test
    fun `nodes above the walk root are ignored rather than becoming a second top level`() {
        val repo = started()
        repo.merge(listOf(dir("/storage/emulated", 5_000), dir("$root/DCIM", 10)))

        val top = repo.childrenOf(root)
        assertEquals(listOf("DCIM"), top.map { it.name })
        assertEquals(10L, top.single().sizeBytes)
    }

    @Test
    fun `each tick bumps the revision so the treemap knows to repaint`() {
        val repo = started()
        val before = repo.snapshot.value.revision
        repo.merge(listOf(dir("$root/DCIM", 100)))
        val afterFirst = repo.snapshot.value.revision
        repo.merge(listOf(dir("$root/Download", 200)))

        assertTrue("revision did not advance: $before -> $afterFirst", afterFirst > before)
        assertTrue(repo.snapshot.value.revision > afterFirst)
        // root + DCIM + Download: the root is always there, each reported folder adds one.
        assertEquals(3, repo.snapshot.value.dirCount)
    }

    @Test
    fun `ticks before begin are dropped because there is no root to attach them to`() {
        val repo = LiveTreeRepository()
        repo.merge(listOf(dir("$root/DCIM", 100)))

        assertEquals(0, repo.snapshot.value.dirCount)
        assertEquals(emptyList<FileEntry>(), repo.childrenOf(root))
    }

    @Test
    fun `finish flips the run state and keeps the tree for the page to browse`() {
        val repo = started()
        repo.merge(listOf(dir("$root/DCIM", 100)))
        repo.finish()

        val snapshot = repo.snapshot.value
        assertFalse(snapshot.running)
        assertTrue(snapshot.done)
        assertEquals(100L, repo.childrenOf(root).single().sizeBytes)
    }

    @Test
    fun `a new run replaces the previous tree instead of merging into it`() {
        val repo = started()
        repo.merge(listOf(dir("$root/DCIM", 100)))
        repo.finish()

        repo.begin("/sdcard2", AccessMode.WHOLE_VOLUME)
        repo.merge(listOf(dir("/sdcard2/Download", 5)))

        assertNull(repo.nodeAt("$root/DCIM"))
        assertEquals(listOf("Download"), repo.childrenOf("/sdcard2").map { it.name })
        assertEquals(AccessMode.WHOLE_VOLUME, repo.snapshot.value.mode)
    }

    @Test
    fun `ids stay unique per path so a treemap cell cannot be aliased`() {
        val repo = started()
        repo.merge(listOf(dir("$root/a", 1), dir("$root/b", 2), dir("$root/a", 3)))
        repo.merge(listOf(dir("$root/a/c", 4)))

        val ids = repo.run {
            listOf(nodeAt("$root/a")!!.id, nodeAt("$root/b")!!.id, nodeAt("$root/a/c")!!.id, nodeAt(root)!!.id)
        }
        assertEquals("duplicate ids: $ids", ids.size, ids.toSet().size)
    }
}
