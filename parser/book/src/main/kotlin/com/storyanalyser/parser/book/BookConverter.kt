package com.storyanalyser.parser.book

import com.storyanalyser.core.model.CharacterDef
import com.storyanalyser.core.model.Engine
import com.storyanalyser.core.model.ImageDecl
import com.storyanalyser.core.model.JumpNode
import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.ParsedScript
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.SceneNode
import com.storyanalyser.core.model.StoryNode

/**
 * Book -> story IR. Each chapter becomes a label (scene) whose lines are narration and attributed
 * quotes; chapters run into each other with jumps. A node's [StoryNode.line] is its page, so any
 * line in the app can be traced back to a page of the book.
 */
object BookConverter {
    /** Chapters longer than this many words are split into parts, so scenes stay readable. */
    const val MAX_CHAPTER_WORDS = 9000

    const val GUESS = "guess"

    fun label(i: Int) = "ch_%04d".format(i + 1)
    fun path(i: Int) = "book/%04d.chapter".format(i + 1)

    data class Converted(val scripts: List<ParsedScript>, val cast: Cast, val dialogue: Dialogue, val lines: Long)

    fun convert(doc: BookDoc): Converted {
        val chapters = splitLong(doc.chapters)
        val dialogue = Dialogue.of(chapters.flatMap { c -> c.blocks.filterIsInstance<Block.Para>().map { it.text } })
        val picNames = HashMap<String, String>()
        val images = ArrayList<ImageDecl>()
        fun picName(asset: String) = picNames.getOrPut(asset) { "pic ${picNames.size + 1}".also { images += ImageDecl(it, asset) } }

        val bodies = chapters.mapIndexed { i, ch ->
            val paras = ch.blocks.filterIsInstance<Block.Para>()
            val read = dialogue.chapter(paras.map { it.text to it.page })
            var pi = 0
            val nodes = ArrayList<StoryNode>()
            for (b in ch.blocks) when (b) {
                is Block.Picture -> nodes += SceneNode(b.page, picName(b.asset))
                is Block.Para -> for (l in read[pi++]) {
                    val s = l.speaker
                    nodes += SayNode(
                        line = l.page,
                        speakerId = s?.id,
                        speakerName = null,
                        text = l.text,
                        attributes = if (s != null && !l.sure) listOf(GUESS) else emptyList(),
                    )
                }
            }
            if (i + 1 < chapters.size) nodes += JumpNode(ch.blocks.lastOrNull()?.page ?: 0, label(i + 1))
            nodes
        }
        val cast = dialogue.cast
        val chars = cast.all.filter { it.speeches > 0 || it.mentions >= 25 }.map { CharacterDef(it.id, it.name) }
        var lines = 0L
        val scripts = chapters.mapIndexed { i, ch ->
            lines += bodies[i].count { it is SayNode }
            ParsedScript(
                path = path(i),
                engine = Engine.BOOK,
                nodes = listOf(LabelNode(ch.blocks.firstOrNull()?.page ?: 0, label(i), bodies[i], title = ch.title)),
                characters = if (i == 0) chars else emptyList(),
                images = if (i == 0) images else emptyList(),
                entryPoints = if (i == 0) listOf(label(0)) else emptyList(),
            )
        }
        return Converted(scripts, cast, dialogue, lines)
    }

    private fun words(s: String): Int {
        var n = 0; var w = false
        for (c in s) if (c.isWhitespace()) w = false else if (!w) { w = true; n++ }
        return n
    }

    fun splitLong(chapters: List<Chapter>): List<Chapter> = chapters.flatMap { ch ->
        val total = ch.blocks.sumOf { if (it is Block.Para) words(it.text) else 0 }
        if (total <= MAX_CHAPTER_WORDS) return@flatMap listOf(ch)
        val parts = (total + MAX_CHAPTER_WORDS - 1) / MAX_CHAPTER_WORDS
        val target = total / parts
        val out = ArrayList<Chapter>()
        var cur = ArrayList<Block>()
        var n = 0
        for (b in ch.blocks) {
            cur += b
            if (b is Block.Para) n += words(b.text)
            // end a part at a paragraph that ends a sentence and is not inside a conversation
            if (n >= target && out.size < parts - 1 && b is Block.Para && !b.text.trimStart().startsWith('“') && !b.text.trimStart().startsWith('"')) {
                out += Chapter("${ch.title} (${out.size + 1})", cur); cur = ArrayList(); n = 0
            }
        }
        if (cur.isNotEmpty()) out += Chapter(if (out.isEmpty()) ch.title else "${ch.title} (${out.size + 1})", cur)
        out
    }
}
