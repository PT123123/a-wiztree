package com.mediaguardian.core.data.db

import com.mediaguardian.core.common.classify.PhotoCategory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * A column added to a table that already has rows needs a SQL default, and that default has to be the
 * same value the entity declares — Room diffs the live table against its exported schema on every
 * open and refuses to start when they disagree. Version 1 shipped, so this is the difference between
 * an upgrade and a crash loop on the installs already out there.
 *
 * The gate reads the schema KSP actually exported rather than a copy of it, so editing one side and
 * forgetting the other fails here instead of on a phone.
 */
class MigrationColumnDefaultsTest {

    private val alterStatements = MIGRATION_1_2_STATEMENTS.filter { it.startsWith("ALTER TABLE") }

    private val addedColumns = alterStatements.mapNotNull { statement ->
        val marker = "ADD COLUMN "
        val index = statement.indexOf(marker)
        if (index < 0) null else statement.substring(index + marker.length).split(' ').first()
    }

    @Test
    fun `every not null column added to an existing table states its default`() {
        val offenders = alterStatements
            .filter { it.contains("NOT NULL") }
            .filterNot { it.contains("DEFAULT") }

        assertTrue("columns without a default: $offenders", offenders.isEmpty())
    }

    @Test
    fun `the migration only touches columns the entity actually has`() {
        val fields = MediaInsightEntity::class.java.declaredFields.map { it.name }.toSet()

        assertEquals(5, addedColumns.size)
        assertTrue("unknown columns: ${(addedColumns - fields)}", (addedColumns - fields).isEmpty())
    }

    @Test
    fun `the entity defaults are what the sql says`() {
        assertEquals(PhotoCategory.NO_SOURCE.name, valueOf(defaultRow, "category"))
        assertEquals(0L, valueOf(defaultRow, "provenanceAtMillis"))
        assertEquals(null, valueOf(defaultRow, "categoryReason"))
        assertEquals(null, valueOf(defaultRow, "cameraMake"))
        assertEquals(null, valueOf(defaultRow, "cameraModel"))
    }

    @Test
    fun `the exported schema declares the same column definitions as the migration`() {
        val schema = File("schemas/${MediaGuardianDatabase::class.java.name}/2.json")
        assumeTrue("the schema is not exported yet; run any debug build first: $schema", schema.isFile)
        val insight = exportedTable(schema.readText(), "media_insight")

        alterStatements.forEach { statement ->
            val definition = statement.substringAfter("ADD COLUMN ")
            val column = definition.substringBefore(' ')
            // Room quotes the name in backticks in its CREATE TABLE; an ALTER statement cannot.
            val fragment = "`$column` ${definition.substringAfter(' ')}"
            assertTrue("$statement never reached the exported schema", insight.contains(fragment))
        }
    }

    @Test
    fun `both indexes the new queries filter on are created`() {
        val schema = File("schemas/${MediaGuardianDatabase::class.java.name}/2.json").readText()
        val indexes = MIGRATION_1_2_STATEMENTS.filter { it.startsWith("CREATE INDEX") }

        assertEquals(2, indexes.size)
        listOf("idx_insight_category", "idx_insight_geo").forEach { name ->
            assertTrue("$name is not created by the migration", indexes.any { it.contains(name) })
            assertTrue("$name is not on the entity", schema.contains(name))
        }
    }

    /** KSP writes the JSON with escaped quotes, and CREATE TABLE names the table `${TABLE_NAME}`. */
    private fun exportedTable(json: String, table: String): String {
        val unescaped = json.replace("\\\"", "\"")
        val start = unescaped.indexOf("\"tableName\": \"$table\"")
        assertTrue("the exported schema has no $table", start >= 0)
        return unescaped.substring(start).take(6_000)
    }

    private fun valueOf(row: MediaInsightEntity, column: String): Any? = when (column) {
        "category" -> row.category
        "categoryReason" -> row.categoryReason
        "cameraMake" -> row.cameraMake
        "cameraModel" -> row.cameraModel
        "provenanceAtMillis" -> row.provenanceAtMillis
        else -> null
    }

    private companion object {
        /** Only the tail of a row matters here, so the columns that predate version 2 get dummies. */
        val defaultRow = MediaInsightEntity(
            mediaId = 0L,
            uri = "",
            path = null,
            kind = "IMAGE",
            displayName = "",
            sizeBytes = 0L,
            widthPx = 0,
            heightPx = 0,
            durationMillis = 0L,
            bucketId = 0L,
            bucketName = "",
            takenAtMillis = 0L,
            dHash = null,
            laplacianVariance = null,
            meanLuma = null,
            highlightClipRatio = null,
            shadowClipRatio = null,
            uniqueLumaBuckets = null,
            isScreenshot = false,
            junkReasons = null,
            junkConfidence = 0f,
            latitude = null,
            longitude = null,
            analyzedAtMillis = 0L,
        )
    }
}
