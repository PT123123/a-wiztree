package com.mediaguardian.core.common.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaEntriesTest {

    private fun row(
        id: Long,
        path: String?,
        sizeBytes: Long = 4_000_000L,
        width: Int = 4000,
        height: Int = 3000,
    ) = MediaRef(
        id = id,
        uri = "content://media/external/images/media/$id",
        path = path,
        displayName = "IMG_000$id.jpg",
        kind = MediaKind.IMAGE,
        sizeBytes = sizeBytes,
        width = width,
        height = height,
        durationMillis = 0L,
        dateTakenMillis = 1_700_000_000_000L,
        bucketId = 7L,
        bucketName = "Camera",
    )

    @Test
    fun `a provider row carries its MediaStore id into the bin entry`() {
        val entry = row(12L, "/storage/emulated/0/DCIM/Camera/IMG_0012.jpg").toDeletableEntry()

        assertEquals(12L, entry?.mediaStoreId)
        assertEquals(-12L, entry?.id)
        assertEquals("IMG_0012.jpg", entry?.name)
        assertEquals("/storage/emulated/0/DCIM/Camera/IMG_0012.jpg", entry?.path)
        assertEquals(4_000_000L, entry?.sizeBytes)
        assertEquals(1_700_000_000_000L, entry?.lastModifiedMillis)
        assertEquals(false, entry?.isDirectory)
        assertNull(entry?.parentId)
    }

    @Test
    fun `a row with no readable path cannot be offered to the bin`() {
        assertNull(row(13L, null).toDeletableEntry())
    }

    @Test
    fun `missing dimensions read as zero megapixels instead of dividing by zero`() {
        assertEquals(12f, row(14L, "/a/b.jpg").megapixels, 0.001f)
        assertEquals(0f, row(15L, "/a/b.jpg", width = 0, height = 0).megapixels, 0.001f)
    }
}
