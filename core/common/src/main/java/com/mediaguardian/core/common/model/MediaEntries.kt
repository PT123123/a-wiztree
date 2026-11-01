package com.mediaguardian.core.common.model

import com.mediaguardian.core.common.util.PathUtils

/**
 * The recycle bin works on paths, while the media library works on provider rows. This is the one
 * bridge between them, and it is deliberately nullable: a row with no readable path cannot be
 * staged, so the UI has to say so instead of pretending the delete happened.
 */
fun MediaRef.toDeletableEntry(): FileEntry? = path?.let { resolved ->
    FileEntry(
        id = -id,
        parentId = null,
        name = PathUtils.name(resolved),
        path = resolved,
        sizeBytes = sizeBytes,
        isDirectory = false,
        lastModifiedMillis = dateTakenMillis,
        depth = 1,
        mediaStoreId = id,
    )
}
