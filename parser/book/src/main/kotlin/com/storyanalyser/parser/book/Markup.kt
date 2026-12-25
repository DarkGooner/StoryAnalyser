package com.storyanalyser.parser.book

/**
 * A forgiving tokenizer for XHTML/XML as found in EPUBs: tags, text and comments, with entities
 * decoded. It never throws on broken markup; anything it cannot read is passed through as text.
 */
internal object Markup {
    sealed interface Token
    data class Start(val name: String, val attrs: Map<String, String>, val selfClosing: Boolean) : Token
    data class End(val name: String) : Token
    data class Text(val text: String) : Token

    fun tokens(src: String): Sequence<Token> = sequence {
        var i = 0
        val n = src.length
        val text = StringBuilder()
        suspend fun SequenceScope<Token>.flushText() {
            if (text.isNotEmpty()) { yield(Text(decode(text.toString()))); text.setLength(0) }
        }
        while (i < n) {
            val c = src[i]
            if (c != '<') { text.append(c); i++; continue }
            when {
                src.startsWith("<!--", i) -> { val e = src.indexOf("-->", i + 4); i = if (e < 0) n else e + 3 }
                src.startsWith("<![CDATA[", i) -> {
                    val e = src.indexOf("]]>", i + 9)
                    text.append(src, i + 9, if (e < 0) n else e)
                    i = if (e < 0) n else e + 3
                }
                src.startsWith("<!", i) || src.startsWith("<?", i) -> { val e = src.indexOf('>', i); i = if (e < 0) n else e + 1 }
                i + 1 < n && src[i + 1] == '/' -> {
                    val e = src.indexOf('>', i)
                    if (e < 0) { text.append(src, i, n); i = n } else {
                        flushText()
                        yield(End(local(src.substring(i + 2, e).trim())))
                        i = e + 1
                    }
                }
                i + 1 < n && (src[i + 1].isLetter()) -> {
                    val e = tagEnd(src, i)
                    if (e < 0) { text.append(src, i, n); i = n } else {
                        flushText()
                        val body = src.substring(i + 1, e)
                        val self = body.endsWith("/")
                        val inner = if (self) body.dropLast(1) else body
                        var k = 0
                        while (k < inner.length && !inner[k].isWhitespace()) k++
                        val name = local(inner.substring(0, k))
                        val start = Start(name, attrs(inner.substring(k)), self)
                        yield(start)
                        i = e + 1
                        // raw text elements: skip their content
                        if (!self && (name == "script" || name == "style")) {
                            val close = src.indexOf("</", i).let { j -> if (j < 0) n else j }
                            i = close
                        }
                    }
                }
                else -> { text.append(c); i++ }
            }
        }
        flushText()
    }

    private fun tagEnd(s: String, from: Int): Int {
        var q = 0.toChar()
        var i = from + 1
        while (i < s.length) {
            val c = s[i]
            if (q != 0.toChar()) { if (c == q) q = 0.toChar() } else if (c == '"' || c == '\'') q = c else if (c == '>') return i
            i++
        }
        return -1
    }

    private fun local(name: String): String = name.substringAfter(':').lowercase()

    private val attr = Regex("""([^\s=/]+)\s*(?:=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?""")

    fun attrs(s: String): Map<String, String> {
        if (s.isBlank()) return emptyMap()
        val out = HashMap<String, String>()
        for (m in attr.findAll(s)) {
            val key = m.groupValues[1].lowercase()
            val v = m.groups[2]?.value ?: m.groups[3]?.value ?: m.groups[4]?.value ?: ""
            out[key] = decode(v)
            // also keep the local name of namespaced attributes (epub:type -> type, xlink:href -> href)
            if (':' in key) out.putIfAbsent(key.substringAfter(':'), out[key]!!)
        }
        return out
    }

    private val named = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "mdash" to "—", "ndash" to "–", "hellip" to "…", "lsquo" to "‘", "rsquo" to "’",
        "ldquo" to "“", "rdquo" to "”", "laquo" to "«", "raquo" to "»", "bdquo" to "„",
        "sbquo" to "‚", "shy" to "­", "copy" to "©", "reg" to "®", "trade" to "™",
        "eacute" to "é", "egrave" to "è", "ecirc" to "ê", "euml" to "ë", "aacute" to "á", "agrave" to "à",
        "acirc" to "â", "auml" to "ä", "aring" to "å", "aelig" to "æ", "ccedil" to "ç", "iacute" to "í", "igrave" to "ì",
        "icirc" to "î", "iuml" to "ï", "ntilde" to "ñ", "oacute" to "ó", "ograve" to "ò", "ocirc" to "ô", "ouml" to "ö",
        "oslash" to "ø", "uacute" to "ú", "ugrave" to "ù", "ucirc" to "û", "uuml" to "ü", "szlig" to "ß", "yacute" to "ý",
        "Eacute" to "É", "Agrave" to "À", "Ccedil" to "Ç", "Ouml" to "Ö", "Uuml" to "Ü", "Auml" to "Ä",
        "thinsp" to " ", "ensp" to " ", "emsp" to " ", "zwj" to "", "zwnj" to "", "deg" to "°",
        "middot" to "·", "bull" to "•", "dagger" to "†", "sect" to "§", "para" to "¶", "times" to "×", "pound" to "£",
        "euro" to "€", "cent" to "¢", "frac12" to "½", "frac14" to "¼", "frac34" to "¾", "prime" to "′", "Prime" to "″",
    )

    fun decode(s: String): String {
        if ('&' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '&') {
                val semi = s.indexOf(';', i)
                if (semi in (i + 2)..(i + 10)) {
                    val name = s.substring(i + 1, semi)
                    val v = when {
                        name.startsWith("#x") || name.startsWith("#X") -> name.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
                        name.startsWith("#") -> name.substring(1).toIntOrNull()?.let { runCatching { String(Character.toChars(it)) }.getOrNull() }
                        else -> named[name]
                    }
                    if (v != null) { sb.append(v); i = semi + 1; continue }
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    /** Resolves [href] against the directory of [base] (both zip paths), dropping `#fragment`. */
    fun resolve(base: String, href: String): String {
        val clean = java.net.URLDecoder.decode(href.substringBefore('#').replace("+", "%2B"), "UTF-8")
        if (clean.isEmpty()) return base
        val parts = ArrayList<String>()
        if (!clean.startsWith("/")) base.substringBeforeLast('/', "").split('/').filter { it.isNotEmpty() }.forEach(parts::add)
        for (p in clean.split('/')) when (p) {
            "", "." -> Unit
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            else -> parts += p
        }
        return parts.joinToString("/")
    }
}
