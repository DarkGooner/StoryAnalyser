package com.storyanalyser.parser.rpgmaker

import com.storyanalyser.core.model.AssetRef
import com.storyanalyser.core.model.FileFingerprint
import com.storyanalyser.core.model.ParsedScript
import com.storyanalyser.parser.api.ParseContext
import com.storyanalyser.parser.api.ParseLogger
import com.storyanalyser.parser.api.ParseProgress
import com.storyanalyser.parser.api.StorySink
import java.io.File
import java.util.Collections

object Fixtures {
    fun bytes(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/rpgmaker/$name")) { "missing fixture $name" }.use { it.readBytes() }

    fun text(name: String): String = String(bytes(name), Charsets.UTF_8)

    fun tempDir(): File = kotlin.io.path.createTempDirectory("rpgm-test").toFile()
}

class CollectingSink : StorySink {
    val scripts: MutableList<ParsedScript> = Collections.synchronizedList(ArrayList())
    val fingerprints: MutableList<FileFingerprint> = Collections.synchronizedList(ArrayList())
    val unchanged: MutableList<FileFingerprint> = Collections.synchronizedList(ArrayList())
    val assets: MutableList<AssetRef> = Collections.synchronizedList(ArrayList())
    val failed: MutableList<String> = Collections.synchronizedList(ArrayList())

    override suspend fun onScript(script: ParsedScript, fingerprint: FileFingerprint) {
        scripts += script; fingerprints += fingerprint
    }
    override suspend fun onUnchanged(fingerprint: FileFingerprint) { unchanged += fingerprint }
    override suspend fun onAsset(asset: AssetRef) { assets += asset }
    override suspend fun onFailed(path: String, error: Throwable) { failed += path }

    fun script(suffix: String) = scripts.single { it.path.endsWith(suffix) }
}

class TestContext(
    override val tempDir: File = Fixtures.tempDir(),
    private val upToDate: (FileFingerprint) -> Boolean = { false },
) : ParseContext {
    override val parallelism: Int = 4
    val progress: MutableList<ParseProgress> = Collections.synchronizedList(ArrayList())
    val warnings: MutableList<String> = Collections.synchronizedList(ArrayList())
    override val logger = object : ParseLogger {
        override fun info(message: String) = Unit
        override fun warn(path: String, message: String, error: Throwable?) { warnings += "$path: $message" }
    }
    override fun reportProgress(progress: ParseProgress) { this.progress += progress }
    override fun isUpToDate(fingerprint: FileFingerprint) = upToDate(fingerprint)
}
