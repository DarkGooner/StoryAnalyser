package com.storyanalyser.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Update
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

data class FileFingerprintRow(val id: Long, val path: String, val fingerprint: String, @androidx.room.ColumnInfo(name = "ir_file") val irFile: String)

data class LabelLocationRow(val name: String, val path: String, @androidx.room.ColumnInfo(name = "script_path") val scriptPath: String)

data class AssetRow(val path: String, val size: Long)

data class OutlineRow(val seq: Long, val kind: Int, val text: String)

data class SpeakerCountRow(@androidx.room.ColumnInfo(name = "char_key") val charKey: String, val name: String, @androidx.room.ColumnInfo(name = "line_count") val lineCount: Int, @androidx.room.ColumnInfo(name = "is_dynamic") val isDynamic: Boolean)

/** Blocking DAO used by the scanner on background threads (inside explicit transactions). */
@Dao
interface ScanDao {
    @Insert
    fun insertGame(game: GameEntity): Long

    @Update
    fun updateGame(game: GameEntity)

    @Query("SELECT * FROM games WHERE id = :id")
    fun game(id: Long): GameEntity?

    @Query("SELECT * FROM games WHERE source_uri = :uri")
    fun gameByUri(uri: String): GameEntity?

    @Query("SELECT id, path, fingerprint, ir_file FROM script_files WHERE game_id = :gameId")
    fun fingerprints(gameId: Long): List<FileFingerprintRow>

    @Query("SELECT id FROM script_files WHERE game_id = :gameId AND path = :path")
    fun fileId(gameId: Long, path: String): Long?

    @Insert
    fun insertFile(f: ScriptFileEntity): Long

    @Query(
        "UPDATE script_files SET fingerprint = :fp, ir_file = :ir, line_count = :lines, label_count = :labels, entry_points = :entries " +
            "WHERE id = :id",
    )
    fun updateFile(id: Long, fp: String, ir: String, lines: Int, labels: Int, entries: String)

    @Query("DELETE FROM dialogue_lines WHERE file_id = :fileId")
    fun deleteLinesOfFile(fileId: Long)

    @Query("DELETE FROM labels WHERE file_id = :fileId")
    fun deleteLabelsOfFile(fileId: Long)

    @Query("DELETE FROM image_decls WHERE file_id = :fileId")
    fun deleteImagesOfFile(fileId: Long)

    @Query("DELETE FROM script_files WHERE id = :fileId")
    fun deleteFile(fileId: Long)

    @Insert
    fun insertLines(lines: List<DialogueLineEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertLabels(labels: List<LabelEntity>)

    @Insert
    fun insertImages(images: List<ImageDeclEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertAssets(assets: List<AssetEntity>)

    @Query("DELETE FROM assets WHERE game_id = :gameId")
    fun deleteAssets(gameId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertCharacterIfMissing(c: CharacterEntity): Long

    /** Refreshes engine-provided fields only; user edits (custom name/avatar, hidden) are kept. */
    @Query(
        "UPDATE characters SET name = :name, image_tag = :imageTag, color = :color, " +
            "avatar_asset = COALESCE(:avatar, avatar_asset), avatar_face_index = COALESCE(:faceIndex, avatar_face_index), " +
            "profile = COALESCE(:profile, profile), is_dynamic = :dynamic WHERE game_id = :gameId AND char_key = :key",
    )
    fun refreshCharacter(
        gameId: Long, key: String, name: String, imageTag: String?, color: String?, avatar: String?,
        faceIndex: Int?, profile: String?, dynamic: Boolean,
    )

    /** Speakers that have lines but no declaration (literal names, undeclared ids). */
    @Query(
        "INSERT OR IGNORE INTO characters (game_id, char_key, name, is_dynamic, line_count, user_created, hidden) " +
            "SELECT DISTINCT game_id, speaker_key, CASE WHEN speaker_key LIKE 'name:%' THEN substr(speaker_key, 6) ELSE speaker_key END, " +
            "0, 0, 0, 0 FROM dialogue_lines WHERE game_id = :gameId AND speaker_key IS NOT NULL",
    )
    fun insertUndeclaredSpeakers(gameId: Long)

    @Query(
        "UPDATE characters SET line_count = (SELECT COUNT(*) FROM dialogue_lines d " +
            "WHERE d.game_id = characters.game_id AND d.speaker_key = characters.char_key) WHERE game_id = :gameId",
    )
    fun recountLines(gameId: Long)

    @Query("SELECT char_key, COALESCE(custom_name, name) AS name, line_count, is_dynamic FROM characters WHERE game_id = :gameId")
    fun speakerCounts(gameId: Long): List<SpeakerCountRow>

    @Query("SELECT * FROM characters WHERE game_id = :gameId")
    fun charactersOf(gameId: Long): List<CharacterEntity>

    @Query("UPDATE characters SET profile = :profile WHERE game_id = :gameId AND char_key = :key")
    fun setProfile(gameId: Long, key: String, profile: String)

    @Query("UPDATE characters SET name = :name WHERE game_id = :gameId AND char_key = :key")
    fun setCharacterName(gameId: Long, key: String, name: String)

    @Query("UPDATE characters SET avatar_asset = :asset WHERE game_id = :gameId AND char_key = :key AND avatar_asset IS NULL")
    fun setAvatarIfMissing(gameId: Long, key: String, asset: String)

    @Query("SELECT * FROM image_decls WHERE game_id = :gameId")
    fun imagesOf(gameId: Long): List<ImageDeclEntity>

    /** Files the story can name (not the copies made for other languages). */
    @Query("SELECT logical_path FROM assets WHERE game_id = :gameId AND logical_path NOT LIKE 'game/tl/%' AND logical_path NOT LIKE 'tl/%'")
    fun assetPaths(gameId: Long): List<String>

    /** Every picture and video of the game, whatever it is for. */
    @Query("SELECT logical_path AS path, size FROM assets WHERE game_id = :gameId ORDER BY logical_path COLLATE NOCASE")
    fun allAssets(gameId: Long): List<AssetRow>

    @Query("SELECT COUNT(*) FROM dialogue_lines WHERE game_id = :gameId")
    fun lineCount(gameId: Long): Long

    @Query("SELECT COUNT(*) FROM characters WHERE game_id = :gameId AND line_count > 0")
    fun speakingCharacterCount(gameId: Long): Int

    @Query("SELECT entry_points FROM script_files WHERE game_id = :gameId AND entry_points != '' ORDER BY path")
    fun entryPoints(gameId: Long): List<String>

    @Query("SELECT path FROM script_files WHERE game_id = :gameId ORDER BY path")
    fun scriptPaths(gameId: Long): List<String>

    @Query("SELECT l.name, l.path, f.path AS script_path FROM labels l JOIN script_files f ON f.id = l.file_id WHERE l.game_id = :gameId")
    fun labelLocations(gameId: Long): List<LabelLocationRow>

    @Query("DELETE FROM timeline WHERE game_id = :gameId")
    fun clearTimeline(gameId: Long)

    @Insert
    fun insertTimeline(rows: List<TimelineEntity>)

    @Query("UPDATE timeline SET end_seq = :end WHERE game_id = :gameId AND seq = :seq")
    fun setTimelineEnd(gameId: Long, seq: Long, end: Long)

    /** Books: dialogue lines whose speaker the reader guessed. */
    @Query("SELECT COUNT(*) FROM timeline WHERE game_id = :gameId AND attrs LIKE '%guess%'")
    fun guessedLines(gameId: Long): Int

    @Query("SELECT * FROM timeline WHERE game_id = :gameId AND seq >= :from AND kind IN (:kinds) ORDER BY seq LIMIT :limit")
    fun timelineChunk(gameId: Long, from: Long, kinds: List<Int>, limit: Int): List<TimelineEntity>

    @Query("SELECT * FROM timeline WHERE game_id = :gameId AND seq = :seq")
    fun timelineRow(gameId: Long, seq: Long): TimelineEntity?

    /** Choices (MENU) and scenes (LABEL), for the timeline scrollbar. */
    @Query("SELECT seq, kind, text FROM timeline WHERE game_id = :gameId AND (kind = :menu OR kind = :label) ORDER BY seq")
    fun outlineRows(gameId: Long, menu: Int, label: Int): List<OutlineRow>

    @Query("UPDATE script_files SET fingerprint = '' WHERE game_id = :gameId")
    fun resetFingerprints(gameId: Long)

    @Query("SELECT COALESCE(MAX(seq), 0) FROM timeline WHERE game_id = :gameId")
    fun maxSeq(gameId: Long): Long

    @Query("UPDATE timeline SET attrs = :attrs WHERE game_id = :gameId AND seq = :seq")
    fun setTimelineAttrs(gameId: Long, seq: Long, attrs: String?)

    @Query("DELETE FROM relationships WHERE game_id = :gameId AND is_auto = 1")
    fun clearAutoRelationships(gameId: Long)

    @Query("SELECT * FROM relationships WHERE game_id = :gameId")
    fun relationshipsOf(gameId: Long): List<RelationshipEntity>

    @Insert
    fun insertRelationships(rows: List<RelationshipEntity>)

    @RawQuery
    fun raw(query: SupportSQLiteQuery): Int

    @Query("UPDATE games SET cover_asset = :asset WHERE id = :gameId")
    fun setCover(gameId: Long, asset: String?)
}

/** Read side used by the UI (reactive / paged). */
@Dao
interface ReadDao {
    @Query("SELECT * FROM games ORDER BY last_scan_at DESC")
    fun games(): Flow<List<GameEntity>>

    @Query("SELECT * FROM games WHERE id = :id")
    fun gameFlow(id: Long): Flow<GameEntity?>

    @Query("SELECT * FROM characters WHERE game_id = :gameId AND hidden = 0 ORDER BY line_count DESC, name")
    fun characters(gameId: Long): Flow<List<CharacterEntity>>

    @Query("SELECT * FROM characters WHERE game_id = :gameId AND char_key = :key")
    suspend fun character(gameId: Long, key: String): CharacterEntity?

    @Query("SELECT * FROM dialogue_lines WHERE game_id = :gameId AND speaker_key = :key AND id > :afterId ORDER BY id LIMIT :limit")
    suspend fun linesAfter(gameId: Long, key: String, afterId: Long, limit: Int): List<DialogueLineEntity>

    @Query("SELECT * FROM dialogue_lines WHERE game_id = :gameId AND speaker_key IS NULL AND id > :afterId ORDER BY id LIMIT :limit")
    suspend fun narrationAfter(gameId: Long, afterId: Long, limit: Int): List<DialogueLineEntity>

    @Query("SELECT * FROM timeline WHERE game_id = :gameId AND seq >= :from AND kind IN (:kinds) ORDER BY seq LIMIT :limit")
    suspend fun timelineForward(gameId: Long, from: Long, kinds: List<Int>, limit: Int): List<TimelineEntity>

    @Query("SELECT * FROM timeline WHERE game_id = :gameId AND seq < :before AND kind IN (:kinds) ORDER BY seq DESC LIMIT :limit")
    suspend fun timelineBackward(gameId: Long, before: Long, kinds: List<Int>, limit: Int): List<TimelineEntity>

    @Query("SELECT seq FROM timeline WHERE game_id = :gameId AND file_id = :fileId AND ordinal = :ordinal LIMIT 1")
    suspend fun seqOfLine(gameId: Long, fileId: Long, ordinal: Int): Long?

    @Query("SELECT * FROM timeline WHERE game_id = :gameId AND kind = :labelKind AND text LIKE :filter ORDER BY seq LIMIT 2000")
    suspend fun labels(gameId: Long, labelKind: Int, filter: String): List<TimelineEntity>

    @Query("SELECT id, path FROM script_files WHERE game_id = :gameId ORDER BY path")
    suspend fun files(gameId: Long): List<FileRow>

    @Query("SELECT * FROM relationships WHERE game_id = :gameId ORDER BY confidence DESC")
    fun relationships(gameId: Long): Flow<List<RelationshipEntity>>

    @Query("UPDATE games SET reading_seq = :seq WHERE id = :gameId")
    suspend fun setReadingSeq(gameId: Long, seq: Long)

    @Query("DELETE FROM games WHERE id = :gameId")
    suspend fun deleteGame(gameId: Long)

    @RawQuery(observedEntities = [DialogueLineEntity::class])
    suspend fun search(query: SupportSQLiteQuery): List<DialogueLineEntity>
}

data class FileRow(val id: Long, val path: String)

data class LabelCount(val label: String?, val n: Int)

data class KeyCount(val k: String?, val n: Int)

/** One timeline row's label and attributes (event thumbnails). */
data class LabelAttr(val label: String?, val attrs: String?, val seq: Long)

data class GameStats(val characters: Int, val lines: Long, val choices: Int, val scenes: Int, val relationships: Int)

/** Editing, play-through and statistics queries used by the full UI. */
@Dao
interface StoryDao {
    @Query("SELECT * FROM timeline WHERE game_id = :gameId AND seq >= :from ORDER BY seq LIMIT :limit")
    suspend fun timelineFrom(gameId: Long, from: Long, limit: Int): List<TimelineEntity>

    @Query("SELECT * FROM timeline WHERE game_id = :gameId AND seq = :seq")
    suspend fun timelineAt(gameId: Long, seq: Long): TimelineEntity?

    /** Options (or conditional branches) that belong directly to the menu/if at [seq]. */
    @Query(
        "SELECT * FROM timeline WHERE game_id = :gameId AND seq > :seq AND seq < :end AND kind = :kind AND depth = :depth ORDER BY seq",
    )
    suspend fun children(gameId: Long, seq: Long, end: Long, kind: Int, depth: Int): List<TimelineEntity>

    /** Menus and conditionals that enclose [seq] (for "show in timeline"). */
    @Query("SELECT * FROM timeline WHERE game_id = :gameId AND kind IN (:kinds) AND seq < :seq AND end_seq > :seq ORDER BY seq")
    suspend fun enclosing(gameId: Long, seq: Long, kinds: List<Int>): List<TimelineEntity>

    @Query("SELECT label, COUNT(*) AS n FROM timeline WHERE game_id = :gameId AND kind IN (:kinds) GROUP BY label")
    suspend fun lineCountsByLabel(gameId: Long, kinds: List<Int>): List<LabelCount>

    @Query("SELECT * FROM timeline WHERE game_id = :gameId AND kind = :labelKind AND (text LIKE :q OR label LIKE :q) ORDER BY seq LIMIT :limit")
    suspend fun labelEntries(gameId: Long, labelKind: Int, q: String, limit: Int): List<TimelineEntity>

    @Query("SELECT * FROM timeline WHERE game_id = :gameId AND kind IN (:kinds) AND text LIKE :q ESCAPE '\\' ORDER BY seq LIMIT :limit")
    suspend fun matching(gameId: Long, kinds: List<Int>, q: String, limit: Int): List<TimelineEntity>

    @Query("SELECT COUNT(*) FROM timeline WHERE game_id = :gameId AND kind IN (:kinds) AND text LIKE :q")
    suspend fun countMatching(gameId: Long, kinds: List<Int>, q: String): Int

    @RawQuery(observedEntities = [TimelineEntity::class])
    suspend fun timelineRaw(q: SupportSQLiteQuery): List<TimelineEntity>

    @RawQuery
    suspend fun countsRaw(q: SupportSQLiteQuery): List<KeyCount>

    @RawQuery
    suspend fun labelAttrsRaw(q: SupportSQLiteQuery): List<LabelAttr>

    @Query(
        "SELECT t2.speaker_key AS k, COUNT(*) AS n FROM timeline t1 JOIN timeline t2 ON t2.game_id = t1.game_id " +
            "AND t2.seq BETWEEN t1.seq - 3 AND t1.seq + 3 WHERE t1.game_id = :gameId AND t1.speaker_key = :key " +
            "AND t2.speaker_key IS NOT NULL AND t2.speaker_key != :key GROUP BY t2.speaker_key ORDER BY n DESC LIMIT :limit",
    )
    suspend fun coSpeakers(gameId: Long, key: String, limit: Int): List<KeyCount>

    @Query(
        "SELECT (SELECT COUNT(*) FROM characters WHERE game_id = :gameId AND line_count > 0 AND hidden = 0) AS characters, " +
            "(SELECT COUNT(*) FROM dialogue_lines WHERE game_id = :gameId) AS lines, " +
            "(SELECT COUNT(*) FROM timeline WHERE game_id = :gameId AND kind = :menuKind) AS choices, " +
            "(SELECT COUNT(*) FROM timeline WHERE game_id = :gameId AND kind = :labelKind) AS scenes, " +
            "(SELECT COUNT(*) FROM relationships WHERE game_id = :gameId) AS relationships",
    )
    fun stats(gameId: Long, menuKind: Int, labelKind: Int): Flow<GameStats>

    // ---- edits --------------------------------------------------------------------------------

    @Query("UPDATE characters SET custom_name = :name WHERE game_id = :gameId AND char_key = :key")
    suspend fun rename(gameId: Long, key: String, name: String?)

    @Query("UPDATE characters SET custom_avatar_uri = :uri WHERE game_id = :gameId AND char_key = :key")
    suspend fun setCustomAvatar(gameId: Long, key: String, uri: String?)

    @Query("UPDATE characters SET avatar_asset = :asset, avatar_face_index = :face WHERE game_id = :gameId AND char_key = :key")
    suspend fun setAvatarAsset(gameId: Long, key: String, asset: String?, face: Int?)

    @Query("UPDATE characters SET hidden = :hidden WHERE game_id = :gameId AND char_key = :key")
    suspend fun setHidden(gameId: Long, key: String, hidden: Boolean)

    @Query("UPDATE characters SET profile = :profile WHERE game_id = :gameId AND char_key = :key")
    suspend fun setProfile(gameId: Long, key: String, profile: String?)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCharacter(c: CharacterEntity)

    @Query("DELETE FROM characters WHERE game_id = :gameId AND char_key = :key AND user_created = 1")
    suspend fun deleteUserCharacter(gameId: Long, key: String)

    @Query("UPDATE games SET protagonist_key = :key, protagonist_user_set = 1 WHERE id = :gameId")
    suspend fun setProtagonist(gameId: Long, key: String)

    @Insert
    suspend fun insertRelationship(r: RelationshipEntity): Long

    @Update
    suspend fun updateRelationship(r: RelationshipEntity)

    @Query("DELETE FROM relationships WHERE id = :id")
    suspend fun deleteRelationship(id: Long)

    @Query("SELECT * FROM node_positions WHERE game_id = :gameId AND layout = :layout")
    fun positions(gameId: Long, layout: String): Flow<List<NodePositionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePosition(p: NodePositionEntity)

    @Query("DELETE FROM node_positions WHERE game_id = :gameId AND layout = :layout")
    suspend fun clearPositions(gameId: Long, layout: String)

    @Query("SELECT * FROM assets WHERE game_id = :gameId AND logical_path = :path")
    suspend fun asset(gameId: Long, path: String): AssetEntity?

    @Query("SELECT * FROM assets WHERE game_id = :gameId AND logical_path LIKE :q ORDER BY logical_path LIMIT :limit")
    suspend fun findAssets(gameId: Long, q: String, limit: Int): List<AssetEntity>

    @Query("SELECT * FROM characters WHERE game_id = :gameId")
    suspend fun allCharacters(gameId: Long): List<CharacterEntity>

    @Query("SELECT * FROM relationships WHERE game_id = :gameId")
    suspend fun allRelationships(gameId: Long): List<RelationshipEntity>
}
