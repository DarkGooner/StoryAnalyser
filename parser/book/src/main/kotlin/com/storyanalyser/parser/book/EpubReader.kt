package com.storyanalyser.parser.book

import com.storyanalyser.core.io.VirtualFileSystem

/**
 * Reads an EPUB (2 or 3) that is open as a zip file system: follows the spine (reading order),
 * names chapters from the table of contents, keeps pictures where they appear and uses the
 * book's printed page numbers when it has page-break markers.
 */
class EpubReader(private val fs: VirtualFileSystem) {

    private data class Item(val id: String, val path: String, val type: String, val props: String)

    fun read(): BookDoc {
        val opfPath = Regex("""full-path\s*=\s*["']([^"']+)["']""").find(text("META-INF/container.xml") ?: "")?.groupValues?.get(1)
            ?: fs.entries().firstOrNull { it.path.endsWith(".opf", true) }?.path
            ?: error("Not an EPUB: no package file")
        val opf = text(opfPath) ?: error("Missing $opfPath")
        val items = LinkedHashMap<String, Item>()
        var spineToc: String? = null
        val spine = ArrayList<String>()
        var title = ""
        var inTitle = false
        for (t in Markup.tokens(opf)) when (t) {
            is Markup.Start -> when (t.name) {
                "item" -> {
                    val id = t.attrs["id"] ?: continue
                    val href = t.attrs["href"] ?: continue
                    items[id] = Item(id, Markup.resolve(opfPath, href), t.attrs["media-type"] ?: "", t.attrs["properties"] ?: "")
                }
                "spine" -> spineToc = t.attrs["toc"]
                "itemref" -> if (t.attrs["linear"] != "no") t.attrs["idref"]?.let(spine::add)
                "title" -> if (title.isEmpty()) inTitle = true
            }
            is Markup.Text -> if (inTitle) title += t.text
            is Markup.End -> if (t.name == "title") inTitle = false
        }
        // table of contents: file -> [(fragment, title)] in reading order
        val toc = LinkedHashMap<String, MutableList<Pair<String?, String>>>()
        val nav = items.values.firstOrNull { "nav" in it.props.split(' ') }
        if (nav != null) readNav(nav.path, toc)
        if (toc.isEmpty()) (spineToc?.let(items::get) ?: items.values.firstOrNull { it.type == "application/x-dtbncx+xml" })?.let { readNcx(it.path, toc) }

        val pictures = LinkedHashMap<String, BookPicture>()
        val chapters = ArrayList<Chapter>()
        val pager = Pager()
        var printed = false
        var page = 1
        var curTitle: String? = null
        var headings = 0 // headings seen in the current chapter
        var blocks = ArrayList<Block>()
        val front = ArrayList<Block>()
        fun close() {
            val t = curTitle
            if (t == null) { front += blocks; blocks = ArrayList(); return }
            if (blocks.none { it is Block.Para }) {
                // a title with nothing under it (a part page): keep its pictures for the next chapter
                front += blocks.filterIsInstance<Block.Picture>()
            } else chapters += Chapter(t, blocks)
            blocks = ArrayList()
            curTitle = null
        }
        fun open(t: String) {
            close()
            curTitle = t
            headings = 0
            if (front.isNotEmpty()) {
                // pictures and untitled text before the first chapter go into it (cover, epigraph)
                if (chapters.isEmpty() && front.any { it is Block.Para }) chapters += Chapter("Front matter", ArrayList(front))
                else blocks.addAll(front.filterIsInstance<Block.Picture>())
                front.clear()
            }
        }

        for (id in spine) {
            val item = items[id] ?: continue
            if (!item.type.contains("html") && !item.path.endsWith("html", true) && !item.path.endsWith(".htm", true)) continue
            val src = text(item.path) ?: run { com.storyanalyser.core.io.Problems.report("Book", item.path, com.storyanalyser.core.io.Problems.Kind.PARTLY, "This chapter file is listed in the book but isn't in it"); null } ?: continue
            val anchors = toc[item.path].orEmpty()
            val startTitle = anchors.firstOrNull { it.first == null }?.second
            val byId = anchors.filter { it.first != null }.associate { it.first!! to it.second }
            if (startTitle != null) open(startTitle)
            var sawFirstHeading = false
            walk(item.path, src,
                onId = { anchorId -> byId[anchorId]?.let { t -> if (t != curTitle || blocks.isNotEmpty()) open(t) } },
                onPage = { p -> printed = true; page = p },
                onHeading = { h0 ->
                    val h = if (h0.length > 2 && h0.none { it.isLowerCase() }) h0.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } else h0
                    // no table of contents entry for this file: its first heading names the chapter
                    if (startTitle == null && byId.isEmpty() && !sawFirstHeading && toc.isEmpty()) open(h)
                    sawFirstHeading = true
                    val t = curTitle
                    val first = headings++ == 0 && blocks.none { it is Block.Para }
                    when {
                        t != null && h.equals(t, ignoreCase = true) -> false // repeats the title
                        // "Chapter 1" in the contents, "BRAN" on the page: "Chapter 1 · Bran"
                        t != null && first && generic.matches(t) && h.length <= 40 -> { curTitle = "$t · $h"; false }
                        else -> true
                    }
                },
                onPara = { p ->
                    pager.add(p)
                    blocks += Block.Para(p, if (printed) page else pager.page)
                },
                onImage = { path ->
                    val e = fs.find(path)
                    // the same picture twice in a row (one copy per reading system) is shown once
                    if (e != null && (blocks.lastOrNull() as? Block.Picture)?.asset != path) {
                        pictures.getOrPut(path) { BookPicture(path, path, e.size) }
                        blocks += Block.Picture(path, if (printed) page else pager.page)
                    }
                },
            )
            // files that are not in the table of contents continue the chapter before them
        }
        close()
        if (front.isNotEmpty()) {
            if (front.any { it is Block.Para }) chapters += Chapter(if (chapters.isEmpty()) title.ifBlank { "Book" } else "Back matter", ArrayList(front))
            else if (chapters.isNotEmpty()) chapters[chapters.size - 1] = chapters.last().let { it.copy(blocks = it.blocks + front) }
        }
        return BookDoc(Texts.clean(title).ifBlank { fs.name.substringBeforeLast('.') }, chapters, printed, pictures.values.toList())
    }

    private val generic = Regex("""^(?:chapter|part|book|section)\s+[\w.]+$""", RegexOption.IGNORE_CASE)

    private val blockTags = setOf("p", "div", "li", "blockquote", "section", "article", "aside", "tr", "dd", "dt", "pre", "figure", "figcaption", "table", "ul", "ol", "body", "header", "footer", "main", "hr", "center")
    private val headTags = setOf("h1", "h2", "h3", "h4", "h5", "h6")

    private fun walk(
        path: String,
        src: String,
        onId: (String) -> Unit,
        onPage: (Int) -> Unit,
        onHeading: (String) -> Boolean,
        onPara: (String) -> Unit,
        onImage: (String) -> Unit,
    ) {
        val buf = StringBuilder()
        var heading = false
        var inBody = !src.contains("<body", ignoreCase = true)
        var skip = 0 // inside <head>, <title>, page-break text
        fun flush() {
            val t = Texts.clean(buf.toString())
            buf.setLength(0)
            if (t.isEmpty() || t.all { !it.isLetterOrDigit() }) return
            if (heading) { if (onHeading(t)) onPara(t) } else onPara(t)
        }
        for (tok in Markup.tokens(src)) when (tok) {
            is Markup.Start -> {
                val n = tok.name
                if (n == "body") inBody = true
                if (!inBody) continue
                tok.attrs["id"]?.let { flush(); onId(it) }
                val type = (tok.attrs["type"] ?: "") + " " + (tok.attrs["role"] ?: "")
                if ("pagebreak" in type) {
                    val label = tok.attrs["title"] ?: tok.attrs["aria-label"] ?: tok.attrs["id"]?.filter { it.isDigit() }
                    label?.trim()?.toIntOrNull()?.let { flush(); onPage(it) }
                    if (!tok.selfClosing && n == "span") skip++
                    continue
                }
                when {
                    n in headTags -> { flush(); heading = true }
                    n == "img" || n == "image" -> {
                        val href = tok.attrs["src"] ?: tok.attrs["href"]
                        if (href != null && !href.startsWith("data:")) { flush(); onImage(Markup.resolve(path, href)) }
                    }
                    n == "br" -> buf.append(' ')
                    n in blockTags -> flush()
                }
            }
            is Markup.End -> {
                val n = tok.name
                if (!inBody) continue
                if (n == "span" && skip > 0) { skip--; continue }
                when {
                    n in headTags -> { flush(); heading = false }
                    n in blockTags -> flush()
                }
            }
            is Markup.Text -> if (inBody && skip == 0) buf.append(tok.text)
        }
        flush()
    }

    private fun readNav(navPath: String, out: MutableMap<String, MutableList<Pair<String?, String>>>) {
        val src = text(navPath) ?: return
        var inToc = false
        var depth = 0
        var href: String? = null
        val label = StringBuilder()
        for (t in Markup.tokens(src)) when (t) {
            is Markup.Start -> {
                if (t.name == "nav") {
                    if (inToc) depth++ else if ((t.attrs["type"] ?: "").contains("toc")) { inToc = true; depth = 0 }
                }
                if (inToc && t.name == "a") { href = t.attrs["href"]; label.setLength(0) }
            }
            is Markup.Text -> if (href != null) label.append(t.text)
            is Markup.End -> {
                if (inToc && t.name == "a" && href != null) { add(out, navPath, href!!, label.toString()); href = null }
                if (t.name == "nav" && inToc) { if (depth == 0) inToc = false else depth-- }
            }
        }
    }

    private fun readNcx(ncxPath: String, out: MutableMap<String, MutableList<Pair<String?, String>>>) {
        val src = text(ncxPath) ?: return
        val pending = ArrayList<String>()
        var inLabel = false
        var inPageList = false
        val label = StringBuilder()
        for (t in Markup.tokens(src)) when (t) {
            is Markup.Start -> when (t.name) {
                "pagelist" -> inPageList = true
                "navlabel" -> if (!inPageList) { inLabel = true; label.setLength(0) }
                "content" -> if (!inPageList) t.attrs["src"]?.let { s -> add(out, ncxPath, s, pending.removeLastOrNull() ?: "") }
            }
            is Markup.Text -> if (inLabel) label.append(t.text)
            is Markup.End -> when (t.name) {
                "navlabel" -> if (inLabel) { inLabel = false; pending += label.toString() }
                "pagelist" -> inPageList = false
            }
        }
    }

    private fun add(out: MutableMap<String, MutableList<Pair<String?, String>>>, base: String, href: String, title: String) {
        val t = Texts.clean(title)
        if (t.isEmpty()) return
        val file = Markup.resolve(base, href)
        val frag = href.substringAfter('#', "").ifEmpty { null }
        val list = out.getOrPut(file) { ArrayList() }
        if (list.none { it.first == frag }) list += frag to t
    }

    private fun text(path: String): String? {
        val e = fs.find(path) ?: fs.entries().firstOrNull { it.path.equals(path, ignoreCase = true) } ?: return null
        val bytes = e.openStream().use { it.readBytes() }
        val head = String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1)
        val enc = Regex("""encoding\s*=\s*["']([\w-]+)["']""").find(head)?.groupValues?.get(1)
        val cs = enc?.let { runCatching { charset(it) }.getOrNull() } ?: Charsets.UTF_8
        return String(bytes, cs).removePrefix("﻿")
    }
}
