package com.storyanalyser.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.storyanalyser.data.db.Migrations
import com.storyanalyser.data.db.StoryDatabase
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), StoryDatabase::class.java)

    @Test
    fun migrates1To2KeepingDataAndCategorisingRelationships() {
        helper.createDatabase("m.db", 1).use { db ->
            db.execSQL("INSERT INTO games (id, source_uri, source_kind, display_name, engine, protagonist_user_set, scan_status, last_scan_at, file_count, failed_count, line_count, character_count, derived_dirty, reading_seq) VALUES (1, 'u', 'tree', 'G', 'RENPY', 0, 'OK', 0, 1, 0, 10, 2, 0, 0)")
            db.execSQL("INSERT INTO relationships (game_id, from_key, to_key, label, is_auto, confidence) VALUES (1, 'a', 'mc', 'Sister', 1, 0.5)")
            db.execSQL("INSERT INTO relationships (game_id, from_key, to_key, label, is_auto, confidence) VALUES (1, 'l', 'mc', 'Love interest', 1, 0.5)")
        }
        helper.runMigrationsAndValidate("m.db", 2, true, Migrations.M1_2).use { db ->
            db.query("SELECT derived_dirty, cover_asset FROM games").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
            val types = ArrayList<String>()
            db.query("SELECT type FROM relationships ORDER BY id").use { c -> while (c.moveToNext()) types += c.getString(0) }
            assertEquals(listOf("family", "romance"), types)
        }
    }

    @Test
    fun migrates2To3AddingPatchColumnsAndFlaggingRebuild() {
        helper.createDatabase("m3.db", 2).use { db ->
            db.execSQL("INSERT INTO games (id, source_uri, source_kind, display_name, engine, protagonist_user_set, scan_status, last_scan_at, file_count, failed_count, line_count, character_count, derived_dirty, reading_seq) VALUES (1, 'u', 'tree', 'G', 'RENPY', 0, 'OK', 0, 1, 0, 10, 2, 0, 0)")
        }
        helper.runMigrationsAndValidate("m3.db", 3, true, Migrations.M2_3).use { db ->
            db.query("SELECT derived_dirty, patch_flags, patch_override, patch_conditions FROM games").use { c ->
                c.moveToFirst()
                assertEquals(1, c.getInt(0))
                assertEquals(true, c.isNull(1))
                assertEquals(true, c.isNull(2))
                assertEquals(0, c.getInt(3))
            }
        }
    }
}
