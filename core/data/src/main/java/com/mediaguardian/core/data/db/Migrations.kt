package com.mediaguardian.core.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Version 2 gives `media_insight` the classification columns and the two indexes the category page
 * and location clustering filter on.
 *
 * The defaults named here are the defaults on the entity, and they have to say the same thing in both
 * places: Room compares the migrated table against the generated schema and refuses to open the
 * database when a column's default disagrees, which would brick every install already on version 1.
 * [MIGRATION_1_2_STATEMENTS] is exposed so `MigrationColumnDefaultsTest` can check that against the
 * entity instead of trusting a comment.
 */
val MIGRATION_1_2_STATEMENTS: List<String> = listOf(
    "ALTER TABLE media_insight ADD COLUMN category TEXT NOT NULL DEFAULT 'NO_SOURCE'",
    "ALTER TABLE media_insight ADD COLUMN categoryReason TEXT",
    "ALTER TABLE media_insight ADD COLUMN cameraMake TEXT",
    "ALTER TABLE media_insight ADD COLUMN cameraModel TEXT",
    "ALTER TABLE media_insight ADD COLUMN provenanceAtMillis INTEGER NOT NULL DEFAULT 0",
    "CREATE INDEX IF NOT EXISTS idx_insight_category ON media_insight (kind, category)",
    "CREATE INDEX IF NOT EXISTS idx_insight_geo ON media_insight (latitude, longitude)",
)

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(database: SupportSQLiteDatabase) {
        MIGRATION_1_2_STATEMENTS.forEach(database::execSQL)
    }
}
