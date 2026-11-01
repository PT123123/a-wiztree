package com.mediaguardian.core.storage.delete

import android.net.Uri
import androidx.activity.result.IntentSenderRequest

/** Which system dialog the user is about to see; it decides what the recorded rows become. */
enum class ConfirmationKind { TRASH, RESTORE, PERMANENT_DELETE }

/**
 * One dialog the system owns, plus the recycle-bin rows it decides. Nothing is actually trashed,
 * restored or deleted until the user answers it.
 */
data class PendingConfirmation(
    val request: IntentSenderRequest,
    val rowIds: List<Long>,
    val kind: ConfirmationKind,
)

/**
 * MediaStore will only take a limited set of URIs per dialog, so a large selection has to be split
 * across several. Both the explorer's delete and the recycle bin's restore/purge need that, and
 * both need to roll back the rows behind dialogs the user never saw.
 */
class ConfirmationQueue(private val factory: TrashIntentFactory) {

    private val queued = ArrayDeque<PendingConfirmation>()

    /**
     * Records the dialogs for [uris], whose rows are given in the same order by [rowIds], and returns
     * the first one to launch. Null means the platform has no trash here and nothing was queued.
     */
    fun schedule(uris: List<String>, rowIds: List<Long>, kind: ConfirmationKind): PendingConfirmation? {
        if (uris.isEmpty() || rowIds.isEmpty()) return null
        val confirmations = when (kind) {
            ConfirmationKind.TRASH -> factory.trashConfirmations(uris.toUris())
            ConfirmationKind.RESTORE -> factory.restoreConfirmations(uris.toUris())
            ConfirmationKind.PERMANENT_DELETE -> factory.permanentDeleteConfirmations(uris.toUris())
        }
        if (confirmations.isEmpty()) return null

        val rowOf = uris.zip(rowIds).toMap()
        confirmations.mapTo(queued) { confirmation ->
            PendingConfirmation(
                request = IntentSenderRequest.Builder(confirmation.sender).build(),
                rowIds = confirmation.uris.mapNotNull { uri -> rowOf[uri.toString()] },
                kind = kind,
            )
        }
        return queued.removeFirstOrNull()
    }

    fun next(): PendingConfirmation? = queued.removeFirstOrNull()

    /** Drops the dialogs the user will not be shown and returns their rows for rollback. */
    fun abandonQueue(): List<Long> {
        val rows = queued.flatMap { it.rowIds }
        queued.clear()
        return rows
    }

    private fun List<String>.toUris(): List<Uri> = map { Uri.parse(it) }
}
