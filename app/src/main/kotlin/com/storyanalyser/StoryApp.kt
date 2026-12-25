package com.storyanalyser

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.crossfade
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.data.AssetOpener
import com.storyanalyser.data.GameRepository
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.saf.SafFileSystems
import com.storyanalyser.data.saf.SafTreeFileSystem
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.image.GameImageFetcher
import com.storyanalyser.image.GameImageKeyer
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.renpy.RenPyParser
import com.storyanalyser.parser.rpgmaker.RpgMakerParser
import com.storyanalyser.scan.ScanManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** Manual dependency graph; small enough that a DI framework would add more than it saves. */
class StoryApp : Application(), SingletonImageLoader.Factory, androidx.work.Configuration.Provider {
    /** WorkManager is initialised on first use (not at app start). */
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().setMinimumLoggingLevel(android.util.Log.INFO).build()

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db: StoryDatabase by lazy { StoryDatabase.create(this) }
    val irStore: IrStore by lazy { IrStore(File(filesDir, "ir")) }
    /** What couldn't be read, parsed or shown: a game's log lies with its data and goes with it. */
    val problems: com.storyanalyser.data.ProblemLog by lazy {
        com.storyanalyser.data.ProblemLog { g -> if (g == com.storyanalyser.data.ProblemLog.APP) File(filesDir, "problems.json") else File(irStore.dir(g), "problems.json") }
    }
    val watch by lazy { Watch(this) }
    /** Started once, with the first screen. */
    val watchFreezes by lazy { watch.freezes() }
    val pictureCheck: com.storyanalyser.ai.PictureCheck by lazy { com.storyanalyser.ai.PictureCheck(this) }
    val repository: GameRepository by lazy { GameRepository(db, irStore) }
    val registry = ParserRegistry(listOf(
        RenPyParser(RenPyParser.Options(language = { prefs.renpyLanguage.value })), RpgMakerParser(),
        com.storyanalyser.parser.book.BookParser(
            enabled = { prefs.books.value },
            openPdf = { entry, _ -> com.storyanalyser.book.AndroidPdf(this, bookFile(entry)) },
        ),
    ))
    private val pdfPages by lazy { com.storyanalyser.book.PdfPages() }

    /** A local copy of a book's PDF (PdfBox and Android's renderer read files). */
    fun bookFile(entry: com.storyanalyser.core.io.VirtualEntry): File {
        val key = Integer.toHexString((entry.path + "|" + entry.size + "|" + entry.lastModified).hashCode())
        return com.storyanalyser.book.AndroidPdf.localCopy(entry, File(filesDir, "books"), "$key.pdf")
    }
    val scanner: GameScanner by lazy {
        GameScanner(db, registry, irStore, File(cacheDir, "spool")) { src -> openSource(this, src) }.also { it.problems = problems }
    }
    val assets: AssetOpener by lazy {
        AssetOpener(db, File(cacheDir, "spool"), pdfPage = { entry, page -> pdfPages.render(bookFile(entry), page) }) { g -> openSource(this, GameSource(g.sourceUri, g.sourceKind, g.displayName)) }
    }
    /** The game's own screens, drawn by the app where the player chooses names and relationships. */
    val gameScreens: com.storyanalyser.data.reading.GameScreens by lazy {
        com.storyanalyser.data.reading.GameScreens(db, irStore, assets, repository, File(cacheDir, "spool")) { g -> openSource(this, GameSource(g.sourceUri, g.sourceKind, g.displayName)) }
    }
    val scans: ScanManager by lazy { ScanManager(this) }
    val faces: com.storyanalyser.face.FaceFinder by lazy { com.storyanalyser.face.FaceFinder(this) }
    val videos: com.storyanalyser.image.VideoFiles by lazy { com.storyanalyser.image.VideoFiles(this) }
    val videoFrames: com.storyanalyser.image.VideoFrames by lazy { com.storyanalyser.image.VideoFrames(this) }
    val prefs: Prefs by lazy { Prefs(this) }
    val reading: com.storyanalyser.ai.StoryReading by lazy { com.storyanalyser.ai.StoryReading(this) }
    val adultReading: com.storyanalyser.ai.AdultReading by lazy { com.storyanalyser.ai.AdultReading(this) }
    val ai: com.storyanalyser.ai.AiHub by lazy { com.storyanalyser.ai.AiHub(this) }

    /** A screen of the app is visible (otherwise finished AI replies are announced by notification). */
    @Volatile var inForeground = false
        private set
    private var started = 0
    /** A notification asked to open the AI chat of this game. */
    val openAiChat = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)

    override fun onCreate() {
        super.onCreate()
        watch.start()
        com.storyanalyser.core.io.Spooler.pointsDir = File(filesDir, "points")
        val now = System.currentTimeMillis()
        appScope.launch(Dispatchers.IO) { runCatching { watch.lastExits() }; runCatching { tidyCache(now) } }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) { started++; inForeground = true }
            override fun onActivityStopped(a: android.app.Activity) { started = maxOf(0, started - 1); inForeground = started > 0 }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
    }

    /** Clears what earlier runs left in the cache: copies of archives, cut-off downloads of videos, old exports and stills. */
    private fun tidyCache(started: Long) {
        com.storyanalyser.core.io.Spooler.cleanUp(File(cacheDir, "spool"), started)
        File(cacheDir, "spool/points").deleteRecursively() // they are kept outside the cache now
        com.storyanalyser.core.io.InflateSource.forgetUnused(File(filesDir, "points"), days = 45)
        val day = 24L * 3600 * 1000
        File(cacheDir, "videos").listFiles()?.forEach { if (it.name.endsWith(".part") && it.lastModified() < started) it.delete() }
        File(cacheDir, "exports").listFiles()?.forEach { if (it.lastModified() < started - day) it.delete() }
        var kept = 0L
        File(cacheDir, "video-frames").listFiles()?.sortedByDescending { it.lastModified() }?.forEach { kept += it.length(); if (kept > 100L * 1024 * 1024) it.delete() }
    }

    /** Android asks for memory back while the app is out of sight: caches in memory are dropped. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) { repository.trim(); gameScreens.trim() }
    }

    /** Size of temporary files; Android's "Clear cache" removes the same. */
    fun tempBytes(): Long = cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Deletes temporary files. Open archives are closed first, so that their space is given back. */
    fun clearTemp() { assets.trim(); cacheDir.listFiles()?.forEach { it.deleteRecursively() } }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(com.storyanalyser.image.VideoFrames.KeyerImpl())
                add(com.storyanalyser.image.VideoFrames.Factory { videoFrames })
                add(coil3.svg.SvgDecoder.Factory())
                add(GameImageKeyer())
                add(GameImageFetcher.Factory(assets))
                // animated GIF / WebP: platform decoder on Android 9+, GIF decoder before that
                if (android.os.Build.VERSION.SDK_INT >= 28) add(coil3.gif.AnimatedImageDecoder.Factory()) else add(coil3.gif.GifDecoder.Factory())
            }
            .crossfade(true)
            .eventListener(watch.pictures)
            .build()

    /** Size of cached analysis data (story IR files + database). */
    fun cacheBytes(): Long {
        val ir = File(filesDir, "ir").walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val dbFiles = listOf("story.db", "story.db-wal", "story.db-shm").sumOf { getDatabasePath(it).length() }
        return ir + dbFiles
    }

    companion object {
        fun openSource(context: Context, src: GameSource) = when (src.kind) {
            "tree" -> SafTreeFileSystem(context, Uri.parse(src.uri))
            "document" -> SafFileSystems.openDocument(context, Uri.parse(src.uri))
            else -> DirectoryFileSystem(File(src.uri))
        }

        fun sourceOf(g: GameEntity) = GameSource(g.sourceUri, g.sourceKind, g.displayName)

        fun sourceForTree(context: Context, uri: Uri): GameSource {
            val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: uri.toString()
            val name = docId.substringAfterLast('/').substringAfter(':').ifBlank { "Game folder" }
            return GameSource(uri.toString(), "tree", name)
        }

        fun sourceForDocument(context: Context, uri: Uri): GameSource {
            var name = uri.lastPathSegment ?: "Game"
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { name = it }
            }
            return GameSource(uri.toString(), "document", name.substringBeforeLast('.'))
        }

        /** Human-readable location of a source for the home header. */
        fun displayPath(g: GameEntity): String {
            if (g.sourceKind != "tree" && g.sourceKind != "document") return g.sourceUri
            val id = runCatching {
                val u = Uri.parse(g.sourceUri)
                if (g.sourceKind == "tree") DocumentsContract.getTreeDocumentId(u) else DocumentsContract.getDocumentId(u)
            }.getOrNull() ?: return g.displayName
            return "/" + id.substringAfter(':').ifEmpty { g.displayName }
        }
    }
}
