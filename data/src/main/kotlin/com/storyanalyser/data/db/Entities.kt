package com.storyanalyser.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "games", indices = [Index(value = ["source_uri"], unique = true)])
data class GameEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "source_uri") val sourceUri: String,
    /** "tree" (SAF folder), "document" (single file / zip / apk) or "path" (tests). */
    @ColumnInfo(name = "source_kind") val sourceKind: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    val engine: String = "UNKNOWN",
    @ColumnInfo(name = "protagonist_key") val protagonistKey: String? = null,
    @ColumnInfo(name = "protagonist_user_set") val protagonistUserSet: Boolean = false,
    /** RUNNING, OK, PARTIAL (some files failed), INCOMPLETE (cancelled), FAILED. */
    @ColumnInfo(name = "scan_status") val scanStatus: String = "RUNNING",
    @ColumnInfo(name = "last_scan_at") val lastScanAt: Long = 0,
    @ColumnInfo(name = "file_count") val fileCount: Int = 0,
    @ColumnInfo(name = "failed_count") val failedCount: Int = 0,
    @ColumnInfo(name = "line_count") val lineCount: Long = 0,
    @ColumnInfo(name = "character_count") val characterCount: Int = 0,
    /** Timeline/FTS/relationships must be rebuilt (a previous scan was interrupted). */
    @ColumnInfo(name = "derived_dirty") val derivedDirty: Boolean = true,
    @ColumnInfo(name = "reading_seq") val readingSeq: Long = 0,
    @ColumnInfo(name = "fts_mode") val ftsMode: String? = null,
    /** Logical path of an image used as the game's cover (title screen, icon...). */
    @ColumnInfo(name = "cover_asset") val coverAsset: String? = null,
    /**
     * Content patch found in the game files (`incest_patch.rpyc`...): the flag names it switches on,
     * comma-separated ("" when none could be read). Null when the game has no patch file.
     */
    @ColumnInfo(name = "patch_flags") val patchFlags: String? = null,
    /** User choice for patch-gated branches: "on", "off" or null (follow the files). */
    @ColumnInfo(name = "patch_override") val patchOverride: String? = null,
    /** How many `if` blocks in the scripts depend on the patch flags. */
    @ColumnInfo(name = "patch_conditions", defaultValue = "0") val patchConditions: Int = 0,
    /** Version of the analysis that produced the derived data; older games are re-analysed. */
    @ColumnInfo(name = "analysis_version", defaultValue = "0") val analysisVersion: Int = 0,
) {
    val patchDetected: Boolean get() = patchFlags != null
    val patchOn: Boolean get() = when (patchOverride) { "on" -> true; "off" -> false; else -> patchDetected }

    /** Flags to follow when reading branches; always set, so unpatched games take the plain branch. */
    fun patch(): com.storyanalyser.domain.PatchFlags = com.storyanalyser.domain.PatchFlags(
        (patchFlags ?: "").split(',').filter { it.isNotBlank() }.toSet() + com.storyanalyser.domain.PatchFlags.COMMON, patchOn,
    )
}

@Entity(
    tableName = "script_files",
    indices = [Index(value = ["game_id", "path"], unique = true)],
    foreignKeys = [ForeignKey(entity = GameEntity::class, parentColumns = ["id"], childColumns = ["game_id"], onDelete = ForeignKey.CASCADE)],
)
data class ScriptFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "game_id") val gameId: Long,
    val path: String,
    /** [com.storyanalyser.core.model.FileFingerprint.key] of the parsed source. */
    val fingerprint: String,
    /** File holding the encoded story IR (see IrStore). */
    @ColumnInfo(name = "ir_file") val irFile: String,
    @ColumnInfo(name = "line_count") val lineCount: Int,
    @ColumnInfo(name = "label_count") val labelCount: Int,
    /** Newline-separated entry labels declared by this file. */
    @ColumnInfo(name = "entry_points") val entryPoints: String = "",
)

@Entity(
    tableName = "characters",
    primaryKeys = ["game_id", "char_key"],
    foreignKeys = [ForeignKey(entity = GameEntity::class, parentColumns = ["id"], childColumns = ["game_id"], onDelete = ForeignKey.CASCADE)],
)
data class CharacterEntity(
    @ColumnInfo(name = "game_id") val gameId: Long,
    /** Engine id (`e`, `actor:3`), literal speaker (`name:Guard`) or `user:<uuid>` for user-added characters. */
    @ColumnInfo(name = "char_key") val charKey: String,
    val name: String,
    @ColumnInfo(name = "custom_name") val customName: String? = null,
    @ColumnInfo(name = "image_tag") val imageTag: String? = null,
    val color: String? = null,
    @ColumnInfo(name = "avatar_asset") val avatarAsset: String? = null,
    @ColumnInfo(name = "avatar_face_index") val avatarFaceIndex: Int? = null,
    @ColumnInfo(name = "custom_avatar_uri") val customAvatarUri: String? = null,
    val profile: String? = null,
    @ColumnInfo(name = "is_dynamic") val isDynamic: Boolean = false,
    @ColumnInfo(name = "line_count") val lineCount: Int = 0,
    @ColumnInfo(name = "user_created") val userCreated: Boolean = false,
    val hidden: Boolean = false,
) {
    val displayName: String get() = customName ?: name

    /** The user chose "No picture": show initials, and stop suggesting faces. */
    val noPicture: Boolean get() = customAvatarUri == NO_PICTURE
    /** Has a picture, or the user decided it should have none. */
    val pictureDecided: Boolean get() = avatarAsset != null || customAvatarUri != null

    companion object {
        const val NO_PICTURE = "none:"
    }
}

@Entity(
    tableName = "dialogue_lines",
    indices = [
        Index(value = ["game_id", "speaker_key", "id"]),
        Index(value = ["file_id", "ordinal"], unique = true),
    ],
    foreignKeys = [ForeignKey(entity = ScriptFileEntity::class, parentColumns = ["id"], childColumns = ["file_id"], onDelete = ForeignKey.CASCADE)],
)
data class DialogueLineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "game_id") val gameId: Long,
    @ColumnInfo(name = "file_id") val fileId: Long,
    /** Position among the file's lines in source order (matches TimelineEntry.ordinal). */
    val ordinal: Int,
    /** Character key; null for narration. */
    @ColumnInfo(name = "speaker_key") val speakerKey: String?,
    val text: String,
    @ColumnInfo(name = "line_no") val lineNo: Int,
    val label: String?,
)

@Entity(
    tableName = "timeline",
    primaryKeys = ["game_id", "seq"],
    indices = [
        Index(value = ["game_id", "file_id", "ordinal"]),
        Index(value = ["game_id", "kind", "seq"]),
        Index(value = ["game_id", "speaker_key", "seq"]),
    ],
    foreignKeys = [ForeignKey(entity = GameEntity::class, parentColumns = ["id"], childColumns = ["game_id"], onDelete = ForeignKey.CASCADE)],
)
data class TimelineEntity(
    @ColumnInfo(name = "game_id") val gameId: Long,
    val seq: Long,
    /** [com.storyanalyser.domain.TimelineKind] ordinal. */
    val kind: Int,
    val depth: Int,
    val text: String,
    @ColumnInfo(name = "speaker_key") val speakerKey: String?,
    @ColumnInfo(name = "file_id") val fileId: Long?,
    val ordinal: Int,
    val label: String?,
    @ColumnInfo(name = "target_seq") val targetSeq: Long?,
    @ColumnInfo(name = "end_seq") val endSeq: Long? = null,
    /** Space-separated image attributes (expression), for avatars. */
    val attrs: String? = null,
    /** Innermost choice option on the way to this entry; null on the common path. */
    val route: String? = null,
)

@Entity(
    tableName = "labels",
    primaryKeys = ["game_id", "name"],
    indices = [Index(value = ["file_id"])],
    foreignKeys = [ForeignKey(entity = ScriptFileEntity::class, parentColumns = ["id"], childColumns = ["file_id"], onDelete = ForeignKey.CASCADE)],
)
data class LabelEntity(
    @ColumnInfo(name = "game_id") val gameId: Long,
    val name: String,
    @ColumnInfo(name = "file_id") val fileId: Long,
    val path: String,
    val title: String?,
)

@Entity(
    tableName = "image_decls",
    indices = [Index(value = ["game_id"]), Index(value = ["file_id"])],
    foreignKeys = [ForeignKey(entity = ScriptFileEntity::class, parentColumns = ["id"], childColumns = ["file_id"], onDelete = ForeignKey.CASCADE)],
)
data class ImageDeclEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "game_id") val gameId: Long,
    @ColumnInfo(name = "file_id") val fileId: Long,
    val name: String,
    @ColumnInfo(name = "asset_path") val assetPath: String?,
)

@Entity(
    tableName = "assets",
    primaryKeys = ["game_id", "logical_path"],
    foreignKeys = [ForeignKey(entity = GameEntity::class, parentColumns = ["id"], childColumns = ["game_id"], onDelete = ForeignKey.CASCADE)],
)
data class AssetEntity(
    @ColumnInfo(name = "game_id") val gameId: Long,
    @ColumnInfo(name = "logical_path") val logicalPath: String,
    /** Path in the game file system (LOOSE) or of the container archive (SLICE). */
    @ColumnInfo(name = "fs_path") val fsPath: String,
    @ColumnInfo(name = "slice_offset") val sliceOffset: Long = -1,
    @ColumnInfo(name = "slice_length") val sliceLength: Long = -1,
    @ColumnInfo(name = "prefix_hex") val prefixHex: String = "",
    val decoder: String? = null,
    val size: Long,
)

@Entity(
    tableName = "relationships",
    indices = [Index(value = ["game_id"])],
    foreignKeys = [ForeignKey(entity = GameEntity::class, parentColumns = ["id"], childColumns = ["game_id"], onDelete = ForeignKey.CASCADE)],
)
data class RelationshipEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "game_id") val gameId: Long,
    /** "[from] is the [label] of [to]". */
    @ColumnInfo(name = "from_key") val fromKey: String,
    @ColumnInfo(name = "to_key") val toKey: String,
    val label: String,
    /** [com.storyanalyser.domain.RelationType] key: family, romance, friend, rival, neutral. */
    @ColumnInfo(defaultValue = "neutral") val type: String = "neutral",
    /** True for guesses; user-created or edited rows are false and survive re-scans. */
    @ColumnInfo(name = "is_auto") val isAuto: Boolean,
    val confidence: Float = 1f,
    val evidence: String? = null,
)

@Entity(
    tableName = "node_positions",
    primaryKeys = ["game_id", "layout", "char_key"],
    foreignKeys = [ForeignKey(entity = GameEntity::class, parentColumns = ["id"], childColumns = ["game_id"], onDelete = ForeignKey.CASCADE)],
)
data class NodePositionEntity(
    @ColumnInfo(name = "game_id") val gameId: Long,
    /** "radial" or "tree": each layout keeps its own hand-placed positions. */
    val layout: String,
    @ColumnInfo(name = "char_key") val charKey: String,
    val x: Float,
    val y: Float,
)
