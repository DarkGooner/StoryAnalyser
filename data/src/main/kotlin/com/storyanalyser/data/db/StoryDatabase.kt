package com.storyanalyser.data.db

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        GameEntity::class, ScriptFileEntity::class, CharacterEntity::class, DialogueLineEntity::class,
        TimelineEntity::class, LabelEntity::class, ImageDeclEntity::class, AssetEntity::class,
        RelationshipEntity::class, NodePositionEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
abstract class StoryDatabase : RoomDatabase() {
    abstract fun scanDao(): ScanDao
    abstract fun readDao(): ReadDao
    abstract fun storyDao(): StoryDao

    companion object {
        fun create(context: Context, name: String? = "story.db"): StoryDatabase {
            val builder = if (name == null) {
                // In-memory databases are only used by tests, which query from the test thread.
                Room.inMemoryDatabaseBuilder(context, StoryDatabase::class.java).allowMainThreadQueries()
            } else {
                Room.databaseBuilder(context, StoryDatabase::class.java, name)
            }
            return builder
                .addCallback(FtsCallback)
                .addMigrations(Migrations.M1_2, Migrations.M2_3, Migrations.M3_4, Migrations.M4_5)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .build()
        }
    }
}

/**
 * Full-text index over dialogue_lines.text, kept outside Room's schema (Room only generates FTS3/4).
 * FTS5 is used when the device's SQLite has it, otherwise FTS4; both are external-content tables
 * rebuilt in one statement after a scan.
 */
object FtsCallback : RoomDatabase.Callback() {
    const val TABLE = "dialogue_fts"

    override fun onOpen(db: SupportSQLiteDatabase) {
        ensure(db)
    }

    fun ensure(db: SupportSQLiteDatabase): String {
        db.query("SELECT sql FROM sqlite_master WHERE name = '$TABLE'").use { c ->
            if (c.moveToFirst()) return if (c.getString(0).contains("fts5", ignoreCase = true)) "fts5" else "fts4"
        }
        return try {
            db.execSQL(
                "CREATE VIRTUAL TABLE $TABLE USING fts5(text, content='dialogue_lines', content_rowid='id', " +
                    "tokenize='unicode61 remove_diacritics 1')",
            )
            "fts5"
        } catch (e: Exception) {
            Log.i("StoryDatabase", "FTS5 unavailable (${e.message}); using FTS4")
            db.execSQL("CREATE VIRTUAL TABLE $TABLE USING fts4(content='dialogue_lines', text, tokenize=unicode61)")
            "fts4"
        }
    }

    fun rebuild(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT INTO $TABLE($TABLE) VALUES('rebuild')")
    }

    /**
     * Turns user input into a safe MATCH expression: every word is quoted (so FTS operators in the
     * input are literal) and the last word becomes a prefix query.
     */
    fun matchExpression(input: String): String? {
        val words = input.split(Regex("\\s+")).map { it.replace("\"", "") }.filter { it.isNotBlank() }
        if (words.isEmpty()) return null
        return words.mapIndexed { i, w -> if (i == words.lastIndex) "\"$w\"*" else "\"$w\"" }.joinToString(" ")
    }
}
