package com.storyanalyser.domain

/**
 * Content patches (`incest_patch.rpy(c)`, `*_patch.rpy`, "restoration" patches) flip a flag such as
 * `game.is_special` or `persistent.incest`, and the scripts branch on it to swap "landlady" for
 * "mom", "Mistress!" for "Mom!" and so on. Reading both branches mixes the two versions, so the
 * analysers follow only the branch that matches the patch state.
 *
 * [tokens] are flag names (last identifier segment, without `is_`/`has_`); [on] is the patch state.
 */
data class PatchFlags(val tokens: Set<String>, val on: Boolean) {

    /** True/false when [condition] is decided by the patch flags alone, null otherwise. */
    fun eval(condition: String): Boolean? {
        val c = condition.trim().removeSurrounding("(", ")").trim()
        if (c.isEmpty() || c == "else") return null
        val disjuncts = splitTop(c, " or ")
        if (disjuncts.size > 1) {
            val vs = disjuncts.map { evalAnd(it) }
            return when { vs.any { it == true } -> true; vs.all { it == false } -> false; else -> null }
        }
        return evalAnd(c)
    }

    private fun evalAnd(c: String): Boolean? {
        val parts = splitTop(c, " and ")
        val vs = parts.map { term(it.trim()) }
        return when { vs.any { it == false } -> false; vs.all { it == true } -> true; else -> null }
    }

    /** `not (x)`, `(a or b)`, or a plain atom. */
    private fun term(t: String): Boolean? {
        if (t.startsWith("not ") && t.substring(4).trim().let { it.startsWith("(") && it.endsWith(")") }) return eval(t.substring(4).trim().removeSurrounding("(", ")"))?.not()
        if (t.startsWith("(") && t.endsWith(")")) return eval(t.removeSurrounding("(", ")"))
        return atom(t)
    }

    private fun atom(a: String): Boolean? {
        val m = ATOM.matchEntire(a) ?: return null
        var negate = m.groupValues[1].isNotBlank()
        val ident = m.groupValues[2]
        val cmp = m.groupValues[3].trim()
        when {
            cmp.isEmpty() -> Unit
            Regex("""(==|is)\s*True""").matches(cmp) -> Unit
            Regex("""(==|is)\s*False|!=\s*True|is\s+not\s+True""").matches(cmp) -> negate = !negate
            else -> return null
        }
        if (!isFlag(ident)) return null
        return on != negate
    }

    fun isFlag(ident: String): Boolean {
        val t = normalize(ident)
        return t in tokens || "incest" in t
    }

    /**
     * Index of the branch that runs for an `if`/`elif`/`else` chain ([conditions], `"else"` for the
     * else branch), `conditions.size` when none runs, or null when the patch does not decide it.
     */
    fun pick(conditions: List<String>): Int? {
        var decidedAny = false
        for ((i, c) in conditions.withIndex()) {
            if (c == "else") return if (decidedAny) i else null
            when (eval(c)) {
                true -> return i
                false -> decidedAny = true
                null -> return null
            }
        }
        return if (decidedAny) conditions.size else null
    }

    fun encode(): String = (if (on) "on:" else "off:") + tokens.sorted().joinToString(",")

    companion object {
        private val ATOM = Regex("""(not\s+)?([A-Za-z_][\w.]*)(?:\(\s*\))?\s*((?:==|!=|is\s+not|is)\s*(?:True|False))?""")

        /** Flag names commonly used by content patches. */
        val COMMON = setOf(
            "special", "incest", "incest_patch", "incestpatch", "patch", "patched", "patch_installed", "patch_enabled",
            "patch_active", "patch_on", "uncensored", "uncensor", "restored", "restoration", "family_mode",
            "real_relations", "real_relationship", "real_relationships", "relationship_patch", "true_relations",
        )

        private val PATCH_FILE = Regex("""(?i)(incest|patch|uncensor|restor)""")

        fun normalize(ident: String): String =
            ident.substringAfterLast('.').lowercase().removePrefix("is_").removePrefix("has_").removePrefix("use_")

        /** A script whose file name marks it as a content patch (`incest_patch.rpyc`, `patch.rpy`...). */
        fun isPatchFile(path: String): Boolean {
            val file = path.substringAfterLast('/')
            val ext = file.substringAfterLast('.', "").lowercase()
            return ext in setOf("rpy", "rpyc", "rpym", "rpymc") && PATCH_FILE.containsMatchIn(file.substringBeforeLast('.'))
        }

        /** Flags a patch script switches on: `x = True`, `persistent.x = True`, `set_x(True)`. */
        fun tokensFromCode(sources: List<String>): Set<String> {
            val out = HashSet<String>()
            for (s in sources) {
                Regex("""([A-Za-z_][\w.]*)\s*=\s*True\b""").findAll(s).forEach { out += normalize(it.groupValues[1]) }
                Regex("""([A-Za-z_]\w*)\(\s*True\s*\)""").findAll(s).forEach {
                    out += normalize(it.groupValues[1].removePrefix("set_").removePrefix("enable_").removePrefix("activate_").removePrefix("toggle_"))
                }
            }
            return out.filter { it.length >= 3 }.toSet()
        }

        fun decode(s: String?): PatchFlags? {
            if (s.isNullOrBlank()) return null
            val on = s.startsWith("on:")
            return PatchFlags(s.substringAfter(':').split(',').filter { it.isNotBlank() }.toSet() + COMMON, on)
        }

        private fun splitTop(s: String, sep: String): List<String> {
            val out = ArrayList<String>()
            var depth = 0; var start = 0; var i = 0
            while (i < s.length) {
                when (s[i]) { '(', '[' -> depth++; ')', ']' -> depth-- }
                if (depth == 0 && s.startsWith(sep, i)) { out += s.substring(start, i); i += sep.length; start = i; continue }
                i++
            }
            out += s.substring(start)
            return out
        }
    }
}

/**
 * Follows `if` chains in a flat timeline (IF row, BRANCH rows with end seqs) and says which rows a
 * reader with the given patch state would skip. Rows must be fed in seq order.
 */
class PatchBranchFilter(private val flags: PatchFlags?) {
    private class If(val end: Long, val conds: MutableList<String> = ArrayList(), var decided: Int? = null)
    private val ifs = ArrayList<If>()
    private var skipUntil = -1L
    var patchConditions = 0
        private set

    /** Returns true when the row at [seq] is inside a branch the patch state rules out. */
    fun skip(seq: Long, kind: TimelineKind, text: String, endSeq: Long?): Boolean {
        if (seq < skipUntil) return true
        while (ifs.isNotEmpty() && seq >= ifs.last().end) ifs.removeAt(ifs.lastIndex)
        if (flags == null) return false
        when (kind) {
            TimelineKind.IF -> if (endSeq != null) ifs += If(endSeq)
            TimelineKind.BRANCH -> {
                val top = ifs.lastOrNull() ?: return false
                val idx = top.conds.size
                top.conds += text
                if (idx == 0 && flags.eval(text) != null) patchConditions++
                // decide lazily: a branch runs only if the chain is decided and this is its pick
                val wanted = top.decided ?: decideSoFar(top)
                if (wanted != null && wanted != idx && endSeq != null) { skipUntil = endSeq; return true }
            }
            else -> Unit
        }
        return false
    }

    /** With only the conditions seen so far: the earliest branch that certainly runs, if any. */
    private fun decideSoFar(i: If): Int? {
        for ((k, c) in i.conds.withIndex()) {
            if (c == "else") { i.decided = k; return k }
            when (flags!!.eval(c)) {
                true -> { i.decided = k; return k }
                false -> continue
                null -> return null
            }
        }
        // every condition so far is false: the current branch is skipped, a later one may run
        return -1
    }
}
