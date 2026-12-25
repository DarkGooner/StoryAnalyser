package com.storyanalyser.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.storyanalyser.domain.RelationType

object Migrations {
    /**
     * v1 → v2: cover image, choice routes on timeline rows, relationship categories,
     * per-layout node positions. Timeline rows written by v1 have no routes, so every game is
     * flagged for a derived-data rebuild on its next scan (cheap: no files are re-parsed).
     */
    val M1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE games ADD COLUMN cover_asset TEXT")
            db.execSQL("ALTER TABLE timeline ADD COLUMN route TEXT")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_timeline_game_id_speaker_key_seq` ON `timeline` (`game_id`, `speaker_key`, `seq`)")
            db.execSQL("ALTER TABLE relationships ADD COLUMN type TEXT NOT NULL DEFAULT 'neutral'")
            db.execSQL("DROP TABLE IF EXISTS node_positions")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `node_positions` (`game_id` INTEGER NOT NULL, `layout` TEXT NOT NULL, " +
                    "`char_key` TEXT NOT NULL, `x` REAL NOT NULL, `y` REAL NOT NULL, PRIMARY KEY(`game_id`, `layout`, `char_key`), " +
                    "FOREIGN KEY(`game_id`) REFERENCES `games`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL("UPDATE games SET derived_dirty = 1")
            val updates = ArrayList<Pair<Long, String>>()
            db.query("SELECT id, label FROM relationships").use { c ->
                while (c.moveToNext()) updates += c.getLong(0) to RelationType.guess(c.getString(1)).key
            }
            for ((id, type) in updates) db.execSQL("UPDATE relationships SET type = ? WHERE id = ?", arrayOf<Any>(type, id))
        }
    }

    /**
     * v2 → v3: content-patch awareness. Relationship guessing and name resolution changed, so every
     * game re-derives on its next scan.
     */
    val M2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE games ADD COLUMN patch_flags TEXT")
            db.execSQL("ALTER TABLE games ADD COLUMN patch_override TEXT")
            db.execSQL("ALTER TABLE games ADD COLUMN patch_conditions INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE games SET derived_dirty = 1")
        }
    }

    /** v3 → v4: scripts are re-parsed once so codex / bio entries are extracted (no schema change). */
    val M3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("UPDATE script_files SET fingerprint = ''")
            db.execSQL("UPDATE games SET derived_dirty = 1")
        }
    }

    /** v4 → v5: analysis version per game (0 → re-analysed on next open). */
    val M4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE games ADD COLUMN analysis_version INTEGER NOT NULL DEFAULT 0")
        }
    }
}
