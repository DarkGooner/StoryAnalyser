package com.storyanalyser.parser.rpgmaker

import com.storyanalyser.core.io.Spooler
import com.storyanalyser.core.io.Problems
import com.storyanalyser.core.io.RandomAccessSource
import com.storyanalyser.core.io.UnsupportedFormatException
import com.storyanalyser.core.io.VirtualEntry
import com.storyanalyser.core.io.VirtualFileSystem
import com.storyanalyser.core.model.AssetKind
import com.storyanalyser.core.model.AssetKinds
import com.storyanalyser.core.model.AssetLocation
import com.storyanalyser.core.model.AssetRef
import com.storyanalyser.core.model.CharacterDef
import com.storyanalyser.core.model.Engine
import com.storyanalyser.core.model.FileFingerprint
import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.ParsedScript
import com.storyanalyser.core.model.SceneNode
import com.storyanalyser.core.model.StoryNode
import com.storyanalyser.parser.api.Detection
import com.storyanalyser.parser.api.GameParser
import com.storyanalyser.parser.api.ParseContext
import com.storyanalyser.parser.api.ParsePhase
import com.storyanalyser.parser.api.ParseProgress
import com.storyanalyser.parser.api.ParseSummary
import com.storyanalyser.parser.api.StorySink
import com.storyanalyser.parser.api.processFilesInParallel
import com.storyanalyser.parser.rpgmaker.json.JsonReader
import com.storyanalyser.parser.rpgmaker.marshal.MarshalReader
import com.storyanalyser.parser.rpgmaker.rgss.RgssArchive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * RPG Maker engine plugin.
 *
 * * MV / MZ: `data/` JSON files (also under `www/` and in Android `assets/`). Tile data is skipped while reading.
 * * XP / VX / VX Ace: `Data/` .rxdata/.rvdata/.rvdata2 files (Ruby Marshal), loose or inside
 *   `Game.rgssad` / `Game.rgss2a` / `Game.rgss3a`.
 *
 * Phases: index names (and RGSS archive headers) → read Actors/System/MapInfos for names →
 * parse maps, common events and troops in parallel.
 */
class RpgMakerParser(private val options: Options = Options()) : GameParser {

    data class Options(
        val maxDataFileBytes: Long = 256L * 1024 * 1024,
        val maxSpoolBytes: Long = 8L * 1024 * 1024 * 1024,
        val detectionScanLimit: Int = 200_000,
        val includeTroops: Boolean = true,
    )

    override val id = "rpgmaker"
    override val displayName = "RPG Maker"

    private enum class Kind { ACTORS, SYSTEM, MAPINFOS, COMMON, TROOPS, MAP }

    private class DataFile(
        val logical: String,
        val dir: String,
        val kind: Kind,
        val mapId: Int,
        val ext: String,
        val size: Long,
        val fingerprint: FileFingerprint,
        val priority: Int,
        val open: () -> InputStream,
    )

    override fun detect(fs: VirtualFileSystem): Detection? {
        var mvData = false
        var mz = false
        for (e in fs.entries().take(options.detectionScanLimit)) {
            val p = e.path.replace('\\', '/').lowercase()
            when {
                p.endsWith(".rgssad") || p.endsWith(".rxdata") -> return Detection(Engine.RPGMAKER_XP, 0.95f, "RPG Maker XP data: ${e.path}")
                p.endsWith(".rgss2a") || p.endsWith(".rvdata") -> return Detection(Engine.RPGMAKER_VX, 0.95f, "RPG Maker VX data: ${e.path}")
                p.endsWith(".rgss3a") || p.endsWith(".rvdata2") -> return Detection(Engine.RPGMAKER_VXACE, 0.95f, "RPG Maker VX Ace data: ${e.path}")
                p.endsWith("data/system.json") -> mvData = true
                p.endsWith("js/rmmz_core.js") -> mz = true
            }
        }
        return if (mvData) Detection(Engine.RPGMAKER_MV_MZ, 0.9f, if (mz) "RPG Maker MZ data folder" else "RPG Maker MV data folder") else null
    }

    override suspend fun parse(fs: VirtualFileSystem, ctx: ParseContext, sink: StorySink): ParseSummary {
        val dataFiles = HashMap<String, DataFile>()
        val imageAssets = ArrayList<AssetRef>()
        val openSources = ArrayList<RandomAccessSource>()
        var mvKey = ""
        var indexed = 0
        var pluginsJs: VirtualEntry? = null

        fun offer(f: DataFile) {
            val key = f.logical.lowercase().substringBeforeLast('.')
            val cur = dataFiles[key]
            if (cur == null || f.priority > cur.priority) dataFiles[key] = f
        }

        try {
            ctx.reportProgress(ParseProgress(ParsePhase.INDEXING, 0, 0, 0, 0))
            val archives = ArrayList<Pair<String, VirtualEntry>>()
            for (e in fs.entries()) {
                if (++indexed % 512 == 0) {
                    coroutineContext.ensureActive()
                    ctx.reportProgress(ParseProgress(ParsePhase.INDEXING, indexed, 0, 0, 0, e.path))
                }
                val logical = logicalPath(e.path)
                if (logical.lowercase().endsWith("js/plugins.js") && (pluginsJs == null || e.path.length < pluginsJs!!.path.length)) pluginsJs = e
                val ext = AssetKinds.extensionOf(logical)
                if (ext == "rgssad" || ext == "rgss2a" || ext == "rgss3a") { archives += logical to e; continue }
                classifyData(logical)?.let { (kind, mapId, dir) ->
                    offer(DataFile(logical, dir, kind, mapId, ext, e.size, FileFingerprint(e.path, e.size, e.lastModified), 1) { e.openStream() })
                }
                imageCategory(logical)?.let {
                    val encrypted = RpgAssetDecoders.encryptedImageExtension(logical)
                    val shown = if (encrypted) logical.substringBeforeLast('.') + ".png" else logical
                    imageAssets += AssetRef(shown, AssetKinds.classify(logical).takeIf { it == AssetKind.VIDEO } ?: AssetKind.IMAGE, AssetLocation.Loose(e.path), e.size, if (encrypted) "rpgmv:" else null)
                }
            }

            for ((logical, entry) in archives) {
                coroutineContext.ensureActive()
                val archive = try {
                    val src = runInterruptible {
                        var told = -1L
                        Spooler.randomAccess(entry, ctx.tempDir, options.maxSpoolBytes) { done, all ->
                            val pc = done * 100 / all.coerceAtLeast(1)
                            if (pc != told) { told = pc; ctx.reportProgress(ParseProgress(ParsePhase.INDEXING, 0, 0, 0, 0, "$logical · $pc% · first time only")) }
                        }
                    }
                    openSources += src
                    RgssArchive.open(src)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    coroutineContext.ensureActive() // stopped by the user, not a fault of the file
                    ctx.logger.warn(logical, "Archive skipped: ${Problems.describe(e)}\n${Problems.look(entry.size) { entry.openStream() }}", e)
                    sink.onFailed(logical, e)
                    continue
                }
                val baseDir = logical.substringBeforeLast('/', "")
                for (m in archive.entries) {
                    val ml = if (baseDir.isEmpty()) m.path else "$baseDir/${m.path}"
                    classifyData(ml)?.let { (kind, mapId, dir) ->
                        val fp = FileFingerprint("${entry.path}!/${m.path}", m.size, entry.lastModified xor entry.size)
                        offer(DataFile(ml, dir, kind, mapId, AssetKinds.extensionOf(ml), m.size, fp, 2) { archive.openStream(m) })
                    }
                    if (imageCategory(ml) != null) {
                        imageAssets += AssetRef(
                            ml, AssetKinds.classify(ml), AssetLocation.ArchiveSlice(entry.path, m.offset, m.size), m.size,
                            "rgss:%08x".format(m.key),
                        )
                    }
                }
            }

            // Several data folders (backups, www/ + root): keep the one with a System file and the most files.
            val chosenDir = dataFiles.values.groupBy { it.dir }
                .maxWithOrNull(compareBy<Map.Entry<String, List<DataFile>>> { e -> e.value.any { it.kind == Kind.SYSTEM } }.thenBy { it.value.size })
                ?.key ?: run {
                ctx.reportProgress(ParseProgress(ParsePhase.DONE, 0, 0, 1, 1))
                return ParseSummary(Engine.UNKNOWN, 0, 0, 0, 0, 0)
            }
            val files = dataFiles.values.filter { it.dir == chosenDir }
            val engine = when (files.first().ext) {
                "rxdata" -> Engine.RPGMAKER_XP
                "rvdata" -> Engine.RPGMAKER_VX
                "rvdata2" -> Engine.RPGMAKER_VXACE
                else -> Engine.RPGMAKER_MV_MZ
            }

            // ---- context tables ----------------------------------------------------------------
            fun load(kind: Kind): Any? = files.firstOrNull { it.kind == kind }?.let { f ->
                try { read(f) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    ctx.logger.warn(f.logical, "Unreadable: ${Problems.describe(e)}\n${Problems.look(f.size, f.open)}", e); null
                }
            }
            val actorsData = load(Kind.ACTORS)
            val systemData = Rm.map(load(Kind.SYSTEM))
            val mapInfos = load(Kind.MAPINFOS)
            mvKey = Rm.str(systemData?.get("encryptionKey")) ?: ""

            val screen = if (engine != Engine.RPGMAKER_MV_MZ) RmContext.defaultScreen(engine) else RmContext.screenOf(
                engine, systemData,
                pluginsJs?.let { e -> runCatching { e.openStream().use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull() },
            )
            val rmCtx = RmContext(
                engine = engine,
                actors = RmContext.actorsFrom(actorsData),
                switches = RmContext.namesFrom(systemData?.get("switches")),
                variables = RmContext.namesFrom(systemData?.get("variables")),
                mapNames = RmContext.mapNamesFrom(mapInfos),
                screenW = screen.first, screenH = screen.second,
            )
            val contextHash = files.filter { it.kind in setOf(Kind.ACTORS, Kind.SYSTEM, Kind.MAPINFOS) }
                .fold(17L) { acc, f -> acc * 31 + f.fingerprint.key.hashCode() }

            // ---- assets + characters -----------------------------------------------------------
            val assetIndex = HashMap<String, AssetRef>()
            for (a in imageAssets) {
                val withKey = if (a.decoder == "rpgmv:") a.copy(decoder = "rpgmv:$mvKey") else a
                sink.onAsset(withKey)
                imageCategory(a.logicalPath)?.let { cat ->
                    assetIndex.putIfAbsent("$cat/" + a.logicalPath.substringAfterLast('/').substringBeforeLast('.').lowercase(), withKey)
                }
            }
            val actorsFile = files.firstOrNull { it.kind == Kind.ACTORS }
            if (actorsFile != null && actorsData != null) {
                val characters = Rm.records(actorsData).mapNotNull { (id, m) ->
                    val name = Rm.str(m["name"]) ?: return@mapNotNull null
                    if (name.isBlank()) return@mapNotNull null
                    val face = Rm.str(Rm.get(m, "faceName", "face_name"))?.takeIf { it.isNotBlank() }
                    val battler = Rm.str(Rm.get(m, "battlerName", "battler_name"))?.takeIf { it.isNotBlank() }
                    val faceAsset = face?.let { assetIndex["faces/${it.lowercase()}"] }
                    val avatar = faceAsset ?: battler?.let { assetIndex["battlers/${it.lowercase()}"] }
                    CharacterDef(
                        id = "actor:$id",
                        name = name,
                        avatarAsset = avatar?.logicalPath,
                        avatarFaceIndex = if (faceAsset != null) Rm.int(Rm.get(m, "faceIndex", "face_index")) else null,
                        profile = listOfNotNull(
                            Rm.str(m["nickname"])?.takeIf { it.isNotBlank() },
                            Rm.str(Rm.get(m, "profile", "description"))?.takeIf { it.isNotBlank() },
                        ).joinToString(" — ").ifEmpty { null },
                        sourcePath = actorsFile.logical,
                    )
                }
                val startMap = Rm.int(Rm.get(systemData, "startMapId", "start_map_id"))
                val entries = if (startMap > 0) listOf("map:$startMap") else emptyList()
                val actorsFp = actorsFile.fingerprint.copy(modified = actorsFile.fingerprint.modified xor contextHash)
                if (ctx.isUpToDate(actorsFp)) {
                    sink.onUnchanged(actorsFp)
                } else {
                    sink.onScript(ParsedScript(actorsFile.logical, engine, emptyList(), characters, entryPoints = entries), actorsFp)
                }
            }

            // ---- story files -------------------------------------------------------------------
            val storyKinds = if (options.includeTroops) setOf(Kind.MAP, Kind.COMMON, Kind.TROOPS) else setOf(Kind.MAP, Kind.COMMON)
            val work = ArrayList<DataFile>()
            var unchanged = 0
            for (f in files.filter { it.kind in storyKinds }.sortedWith(compareBy({ it.kind.ordinal }, { it.mapId }))) {
                if (f.size > options.maxDataFileBytes) { ctx.logger.warn(f.logical, "Skipped: too large"); continue }
                val fp = f.fingerprint.copy(modified = f.fingerprint.modified xor contextHash)
                if (ctx.isUpToDate(fp)) { unchanged++; sink.onUnchanged(fp) } else work += f
            }

            val parsed = AtomicInteger()
            val lines = AtomicLong()
            val failed = processFilesInParallel(
                items = work, ctx = ctx, sizeOf = { it.size }, pathOf = { it.logical },
                onError = { f, t -> sink.onFailed(f.logical, t) },
                look = { Problems.look(it.size, it.open) },
            ) { f ->
                val nodes = when (f.kind) {
                    Kind.MAP -> mapNodes(f.mapId, read(f), rmCtx)
                    Kind.COMMON -> commonEventNodes(read(f), rmCtx)
                    Kind.TROOPS -> troopNodes(read(f), rmCtx)
                    else -> emptyList()
                }
                val script = ParsedScript(f.logical, engine, nodes)
                lines.addAndGet(script.sayNodes().size.toLong())
                sink.onScript(script, f.fingerprint.copy(modified = f.fingerprint.modified xor contextHash))
                parsed.incrementAndGet()
            }
            ctx.reportProgress(ParseProgress(ParsePhase.DONE, work.size, work.size, 1, 1))
            return ParseSummary(engine, parsed.get() + (if (actorsFile != null) 1 else 0), unchanged, failed, imageAssets.size, lines.get())
        } finally {
            openSources.forEach { runCatching { it.close() } }
        }
    }

    private fun read(f: DataFile): Any? = f.open().use { input ->
        val bounded = com.storyanalyser.core.io.BoundedInputStream(input, options.maxDataFileBytes)
        if (f.ext == "json") {
            JsonReader(bounded.reader(Charsets.UTF_8).buffered(64 * 1024), skipKeys = setOf("data")).read()
        } else {
            MarshalReader(bounded).read()
        }
    }

    companion object {
        private val dataRegex = Regex("""(?:^|/)(data)/([^/]+)\.(json|rxdata|rvdata|rvdata2)$""", RegexOption.IGNORE_CASE)
        private val mapRegex = Regex("""map(\d+)""", RegexOption.IGNORE_CASE)

        /** Strips Android `assets/` so APK and folder layouts look alike. */
        fun logicalPath(raw: String): String = raw.replace('\\', '/').trimStart('/').removePrefix("assets/")

        private fun classifyData(path: String): Triple<Kind, Int, String>? {
            val m = dataRegex.find(path) ?: return null
            val dir = path.substring(0, m.range.first + if (m.range.first == 0) 0 else 1) + m.groupValues[1]
            val base = m.groupValues[2].lowercase()
            val kind = when {
                base == "actors" -> Kind.ACTORS
                base == "system" -> Kind.SYSTEM
                base == "mapinfos" -> Kind.MAPINFOS
                base == "commonevents" -> Kind.COMMON
                base == "troops" -> Kind.TROOPS
                else -> mapRegex.matchEntire(base)?.let { return Triple(Kind.MAP, it.groupValues[1].toInt(), dir.lowercase()) }
                    ?: return null
            }
            return Triple(kind, 0, dir.lowercase())
        }

        /** What a picture or video is for (`faces`, `pictures`, `battlers`...; `other` for the rest, listed in the gallery); null when it is neither. */
        fun imageCategory(path: String): String? {
            val l = path.lowercase()
            val kind = AssetKinds.classify(l)
            val dir = l.substringBeforeLast('/', "")
            if (kind == AssetKind.VIDEO) return if ("movies" in dir) "movies" else "other"
            if (kind != AssetKind.IMAGE) return null
            return when {
                dir.endsWith("img/faces") || dir.endsWith("graphics/faces") -> "faces"
                // CGs: pictures (sub-folders too) and parallax backgrounds
                dir.endsWith("img/pictures") || dir.endsWith("graphics/pictures") || "img/pictures/" in "$dir/" || "graphics/pictures/" in "$dir/" -> "pictures"
                dir.endsWith("img/parallaxes") || dir.endsWith("graphics/parallaxes") || "img/parallaxes/" in "$dir/" || "graphics/parallaxes/" in "$dir/" -> "parallaxes"
                dir.endsWith("graphics/battlers") || dir.endsWith("img/sv_actors") -> "battlers"
                dir.endsWith("img/titles1") || dir.endsWith("graphics/titles") || dir.endsWith("graphics/titles1") -> "titles"
                else -> "other"
            }
        }

        fun mapNodes(mapId: Int, data: Any?, ctx: RmContext): List<StoryNode> {
            val m = Rm.map(data) ?: throw UnsupportedFormatException("Map $mapId is not an object")
            val name = ctx.mapName(mapId)
            val display = Rm.str(Rm.get(m, "displayName", "display_name"))?.takeIf { it.isNotBlank() }
            val out = ArrayList<StoryNode>()
            out += LabelNode(0, "map:$mapId", listOf(SceneNode(0, display ?: name)), title = name)
            for ((evId, ev) in Rm.records(m["events"])) {
                val evName = Rm.str(ev["name"]) ?: "EV$evId"
                Rm.list(ev["pages"]).forEachIndexed { pi, page ->
                    val list = Rm.map(page)?.get("list")
                    if (!EventInterpreter.hasContent(list)) return@forEachIndexed
                    val scope = "map:$mapId/ev:$evId/p:${pi + 1}"
                    out += LabelNode(0, scope, EventInterpreter(ctx, scope).convert(list), title = "$name › $evName (page ${pi + 1})")
                }
            }
            return out
        }

        fun commonEventNodes(data: Any?, ctx: RmContext): List<StoryNode> =
            Rm.records(data).mapNotNull { (id, ev) ->
                val list = ev["list"]
                if (!EventInterpreter.hasContent(list)) return@mapNotNull null
                val scope = "common:$id"
                LabelNode(0, scope, EventInterpreter(ctx, scope).convert(list), title = Rm.str(ev["name"])?.takeIf { it.isNotBlank() } ?: "Common event $id")
            }

        fun troopNodes(data: Any?, ctx: RmContext): List<StoryNode> =
            Rm.records(data).flatMap { (id, troop) ->
                Rm.list(troop["pages"]).mapIndexedNotNull { pi, page ->
                    val list = Rm.map(page)?.get("list")
                    if (!EventInterpreter.hasContent(list)) return@mapIndexedNotNull null
                    val scope = "troop:$id/p:${pi + 1}"
                    LabelNode(0, scope, EventInterpreter(ctx, scope).convert(list), title = "Battle: ${Rm.str(troop["name"]) ?: id}")
                }
            }
    }
}
