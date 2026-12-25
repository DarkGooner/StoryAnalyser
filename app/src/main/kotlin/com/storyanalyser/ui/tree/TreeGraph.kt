package com.storyanalyser.ui.tree

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.domain.RelationType
import com.storyanalyser.ui.GameCtx
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

const val CARD_W = 132f
const val CARD_H = 52f
private const val COL = 150f   // horizontal pitch between cards
private const val ROW = 150f   // vertical pitch between generations
private const val GRID_ROW = 74f

/** One relationship drawn between [a] (nearer the root) and [b]. The label describes [rel].fromKey. */
data class TEdge(val rel: RelationshipEntity, val a: String, val b: String, val type: RelationType, val firstLevel: Boolean) {
    /** The label reads as "[b] is the <label> of [a]" (so it can sit on [b]'s card). */
    val describesB: Boolean get() = rel.fromKey == b
    val isKnows: Boolean get() = rel.label.equals("Knows", ignoreCase = true)
}

/** A cluster of characters with the same kind of relation to the protagonist (tree layout). */
data class TGroup(val id: String, val title: String, val type: RelationType, val members: List<String>)

/** A dashed ring for a whole class of first-level relations (radial layout: acquaintances). */
data class TRing(val title: String, val rx: Float, val ry: Float, val members: Set<String>)

/** What a card says under the name, e.g. "Mother", "Daughter · Nadya". */
data class Role(val text: String, val type: RelationType?)

data class TGraph(
    val root: String,
    val nodes: List<String>,
    val edges: List<TEdge>,
    /** World coordinates (dp) of node centres, before user overrides. */
    val auto: Map<String, Offset>,
    val layout: String,
    val groups: List<TGroup> = emptyList(),
    val rings: List<TRing> = emptyList(),
    val roles: Map<String, Role> = emptyMap(),
    /** Edges represented by a group or ring instead of their own line. */
    val implicit: Set<TEdge> = emptySet(),
    /** Edges whose label is already on a card. */
    val labelOnCard: Set<TEdge> = emptySet(),
    /** Family rows (tree layout): generation of each family node relative to the root. */
    val gen: Map<String, Int> = emptyMap(),
)

data class TreeFilter(
    val types: Set<RelationType> = RelationType.entries.toSet(),
    val hideMinor: Boolean = false,
    val showKnows: Boolean = true,
    /** Only the protagonist's relations of this kind (the legend's tabs); null = everyone. */
    val category: RelationType? = null,
) {
    val active: Boolean get() = hideMinor || !showKnows || types.size < RelationType.entries.size
}

/** Every category in [r]: its type and whatever its label speaks of (a stepsister who is also a lover is both). */
fun relationCategories(r: RelationshipEntity): Set<RelationType> {
    val out = LinkedHashSet<RelationType>()
    out += RelationType.of(r.type)
    out += RelationType.guessAll(r.label)
    if (r.label.equals("Knows", true) && out.size == 1) return setOf(RelationType.NEUTRAL)
    if (out.size > 1) out -= RelationType.NEUTRAL
    return out
}

/**
 * How each character relates to [root], by category: everything said between the two counts, so a
 * character can be in several (family and love interest). "Knows" only when there's nothing stronger.
 */
fun GameCtx.categoriesAround(root: String, filter: TreeFilter): Map<String, Set<RelationType>> {
    val hidden = characters.filter { it.hidden }.map { it.charKey }.toSet()
    val minor = if (filter.hideMinor) minorKeys() else emptySet()
    val out = HashMap<String, MutableSet<RelationType>>()
    for (r in relationships) {
        val other = when (root) { r.fromKey -> r.toKey; r.toKey -> r.fromKey; else -> continue }
        if (other == root || other !in byKey || other in hidden || other in minor) continue
        if (!filter.showKnows && r.isAuto && r.label.equals("Knows", true)) continue
        out.getOrPut(other) { LinkedHashSet() } += relationCategories(r)
    }
    out.values.forEach { if (it.size > 1) it -= RelationType.NEUTRAL }
    return out
}

fun GameCtx.treeRoot(): String? = protagonist ?: characters.maxByOrNull { it.lineCount }?.charKey

/** Characters with few lines; hidden by the "minor characters" filter (never the protagonist or user-added ones). */
fun GameCtx.minorKeys(): Set<String> {
    val top = characters.maxOfOrNull { it.lineCount } ?: 0
    val cutoff = max(5, (top * 0.02).roundToInt())
    return characters.filter { !it.userCreated && it.lineCount < cutoff && it.charKey != protagonist }.map { it.charKey }.toSet()
}

/**
 * Builds the protagonist-centred graph. For each pair only the strongest relationship is drawn
 * (user-edited beats guessed).
 */
fun buildGraph(ctx: GameCtx, filter: TreeFilter, layout: String): TGraph? {
    val root = ctx.treeRoot() ?: return null
    val hidden = ctx.characters.filter { it.hidden }.map { it.charKey }.toSet()
    val minor = if (filter.hideMinor) ctx.minorKeys() else emptySet()
    val cats = ctx.categoriesAround(root, filter)
    val cat = filter.category
    // a legend tab: the protagonist and the characters in that category, and the links between them
    val known = if (cat == null) ctx.byKey.keys else cats.filterValues { cat in it }.keys + root
    val best = HashMap<Set<String>, RelationshipEntity>()
    for (r in ctx.relationships) {
        if (r.fromKey == r.toKey || r.fromKey !in known || r.toKey !in known) continue
        if (r.fromKey in hidden || r.toKey in hidden || r.fromKey in minor || r.toKey in minor) continue
        if (cat == null && RelationType.of(r.type) !in filter.types) continue
        if (!filter.showKnows && r.isAuto && r.label.equals("Knows", true)) continue
        val k = setOf(r.fromKey, r.toKey)
        val cur = best[k]
        // in a tab, the relation of that kind names the link (her "Lover" in Love interests, "Sister" in Family);
        // in the full view, kinship anchors the family tree even when romance variables have higher confidence
        fun score(x: RelationshipEntity) = (if (x.isAuto) x.confidence else 10f) +
            (if (cat != null && cat in relationCategories(x)) 100f else 0f) +
            (if (cat == null && RelationType.of(x.type) == RelationType.FAMILY) 2f else 0f)
        if (cur == null || score(r) > score(cur)) best[k] = r
    }
    // Orient every edge away from the root (BFS), so second-level relations hang off the right card.
    val adj = HashMap<String, MutableList<RelationshipEntity>>()
    best.values.forEach { r -> adj.getOrPut(r.fromKey) { ArrayList() } += r; adj.getOrPut(r.toKey) { ArrayList() } += r }
    val depth = HashMap<String, Int>().apply { put(root, 0) }
    val queue = ArrayDeque(listOf(root))
    while (queue.isNotEmpty()) {
        val n = queue.removeFirst()
        // strong ties first so a node's parent is its most meaningful link
        for (r in adj[n].orEmpty().sortedBy { if (it.label.equals("Knows", true)) 1 else 0 }) {
            val o = if (r.fromKey == n) r.toKey else r.fromKey
            if (o !in depth) { depth[o] = depth.getValue(n) + 1; queue += o }
        }
    }
    val edges = best.values.map { r ->
        val df = depth[r.fromKey] ?: Int.MAX_VALUE; val dt = depth[r.toKey] ?: Int.MAX_VALUE
        val (a, b) = if (dt <= df) r.toKey to r.fromKey else r.fromKey to r.toKey
        TEdge(r, a, b, if (cat != null && cat in relationCategories(r)) cat else RelationType.of(r.type), a == root || b == root)
    }.sortedWith(compareBy({ !it.firstLevel }, { it.type.ordinal }, { it.isKnows }, { ctx.name(it.b) }))
    val nodes = LinkedHashSet<String>().apply { add(root); edges.forEach { add(it.a); add(it.b) } }.toList()

    // Card subtitles: the relation that best describes each character from the root's side.
    val roles = HashMap<String, Role>()
    val labelOnCard = HashSet<TEdge>()
    roles[root] = Role("Protagonist", null)
    for (k in nodes) {
        if (k == root) continue
        val e = edges.firstOrNull { it.b == k && it.firstLevel && it.describesB }
            ?: edges.firstOrNull { it.b == k && it.firstLevel }
            ?: edges.firstOrNull { it.b == k && it.describesB }
            ?: edges.firstOrNull { it.b == k }
        val label = e?.let { if (it.describesB) it.rel.label else inverseLabel(it.rel.label) }?.let { l ->
            // family and love interest at once: say both on the card
            val extra = cats[k].orEmpty().filter { it == RelationType.FAMILY || it == RelationType.ROMANCE } - relationCategories(e.rel)
            if (e.firstLevel && extra.isNotEmpty()) l + " · " + extra.joinToString(" · ") { it.label.lowercase() } else l
        }
        if (e != null && label != null) {
            roles[k] = Role(if (e.a == root) label else "$label · ${shortName(ctx.name(e.a))}", e.type)
            labelOnCard += e
        } else if (edges.any { it.a == k }) {
            // a character only reached as the near end of a side relation: "Child · Erylin"
            val o = edges.first { it.a == k }
            val l2 = if (o.rel.fromKey == k) o.rel.label else inverseLabel(o.rel.label) ?: o.type.label
            roles[k] = Role("$l2 · ${shortName(ctx.name(o.b))}", o.type)
        } else {
            val any = edges.firstOrNull { it.b == k } ?: edges.firstOrNull { it.a == k }
            roles[k] = Role(any?.type?.label ?: "", any?.type)
        }
    }
    val base = TGraph(root, nodes, edges, emptyMap(), layout, roles = roles, labelOnCard = labelOnCard)
    return if (layout == "tree") treeLayout(base, ctx) else radialLayout(base, ctx)
}

private val SPOUSE_LABELS = setOf("wife", "husband", "spouse")
private fun isFamilyTreeEdge(e: TEdge): Boolean =
    e.type == RelationType.FAMILY || e.rel.label.lowercase() in SPOUSE_LABELS

/** The other side of a kinship label, gender-neutral: "Brother" of X → X is their "Sibling". */
fun inverseLabel(label: String): String? {
    val l = label.lowercase()
    return when {
        "in-law" in l && ("mother" in l || "father" in l) -> "Child-in-law"
        "in-law" in l && ("sister" in l || "brother" in l) -> "Sibling-in-law"
        "grand" in l && ("daughter" in l || "son" in l || "child" in l) -> "Grandparent"
        "grand" in l -> "Grandchild"
        "step" in l && ("mother" in l || "father" in l || "mom" in l || "dad" in l) -> "Stepchild"
        "step" in l && ("daughter" in l || "son" in l) -> "Stepparent"
        "step" in l && ("sister" in l || "brother" in l || "sibling" in l) -> "Step-sibling"
        "half" in l && ("sister" in l || "brother" in l) -> "Half-sibling"
        l.startsWith("ex-") || l.startsWith("ex ") -> "Ex"
        listOf("mother", "father", "mom", "dad", "parent").any { it in l } -> "Child"
        l == "daughter" || l == "son" || l == "child" -> "Parent"
        l == "aunt" || l == "uncle" -> "Niece / nephew"
        l == "niece" || l == "nephew" -> "Aunt / uncle"
        l == "sister" || l == "brother" || l == "sibling" -> "Sibling"
        l == "twin" || l == "twin sister" || l == "twin brother" -> "Twin"
        l == "wife" || l == "husband" || l == "spouse" -> "Spouse"
        l == "girlfriend" || l == "boyfriend" || l == "partner" -> "Partner"
        l.startsWith("fianc") -> "Fiancé(e)"
        l in setOf("cousin", "friend", "best friend", "childhood friend", "rival", "enemy", "ally",
            "roommate", "classmate", "coworker", "neighbour", "neighbor", "knows", "love interest") -> label
        l == "teacher" -> "Student"
        l == "student" -> "Teacher"
        l == "boss" -> "Employee"
        l == "employee" -> "Boss"
        else -> null
    }
}

// ---- tree: family generations on top, everyone else in labelled clusters below -------------------

/** Generation step of a kinship label: "Mother" of X is one generation above X. */
private fun genDelta(label: String): Int? {
    val l = label.lowercase()
    return when {
        "great" in l && ("daughter" in l || "son" in l || "child" in l) -> 3
        "great" in l -> -3
        "grand" in l && ("daughter" in l || "son" in l || "child" in l) -> 2
        "grand" in l && ("mother" in l || "father" in l || "ma" in l || "pa" in l || "parent" in l) -> -2
        listOf("mother", "father", "mom", "dad", "aunt", "uncle", "parent").any { it in l } -> -1
        listOf("daughter", "son", "niece", "nephew", "child").any { l == it || l.endsWith(it) || l.startsWith(it) } -> 1
        listOf("sister", "brother", "cousin", "wife", "husband", "spouse", "sibling", "twin").any { it in l } -> 0
        else -> null
    }
}

private fun treeLayout(g: TGraph, ctx: GameCtx): TGraph {
    val root = g.root
    // 1. Family block: BFS over kinship & spouse edges, assigning generations.
    // Prefer vertical (parent-child) edges over horizontal edges so tree links follow generations.
    val gen = HashMap<String, Int>().apply { put(root, 0) }
    val parent = HashMap<String, String>()
    val q = ArrayDeque(listOf(root))
    while (q.isNotEmpty()) {
        val n = q.removeFirst()
        val incident = g.edges.filter { isFamilyTreeEdge(it) && (it.a == n || it.b == n) }
            .sortedBy { if ((genDelta(it.rel.label) ?: 0) != 0) 0 else 1 }
        for (e in incident) {
            val other = if (e.a == n) e.b else e.a
            if (other in gen) continue
            val d = genDelta(e.rel.label) ?: 0
            // label describes rel.fromKey relative to rel.toKey
            gen[other] = if (other == e.rel.fromKey) gen.getValue(n) + d else gen.getValue(n) - d
            parent[other] = n
            q += other
        }
    }
    val famAdj = HashMap<String, MutableList<String>>()
    for (e in g.edges) {
        if (!isFamilyTreeEdge(e) || e.a !in gen || e.b !in gen) continue
        famAdj.getOrPut(e.a) { ArrayList() } += e.b
        famAdj.getOrPut(e.b) { ArrayList() } += e.a
    }
    val pos = HashMap<String, Offset>()
    val rows = gen.entries.groupBy({ it.value }, { it.key }).toSortedMap()
    val sortedRows = rows.keys.toList()

    fun placeRow(r: Int, targets: Map<String, Float>) {
        val members = rows.getValue(r)
        val y = r * ROW
        val wanted = members.map { it to (targets[it] ?: 0f) }
            .sortedWith(compareBy({ it.second }, { if (it.first == root) "" else ctx.name(it.first) }))
        val xs = FloatArray(wanted.size) { wanted[it].second }
        for (i in 1 until xs.size) xs[i] = max(xs[i], xs[i - 1] + COL)
        val shift = (wanted.map { it.second }.average() - xs.average()).toFloat()
        wanted.forEachIndexed { i, (m, _) -> pos[m] = Offset(xs[i] + shift, y) }
    }

    // Initial top-down placement from oldest generation to youngest.
    for (r in sortedRows) {
        val targets = rows.getValue(r).associateWith { m ->
            val placed = famAdj[m].orEmpty().mapNotNull { pos[it]?.x }
            if (placed.isNotEmpty()) placed.average().toFloat() else 0f
        }
        placeRow(r, targets)
    }

    // Multi-pass barycenter refinement (bottom-up, top-down, bottom-up) so parents centre over
    // children, cousins sit below their aunt/uncle, and crossing lines are minimised.
    if (sortedRows.size > 1) {
        val sweeps = listOf(sortedRows.reversed(), sortedRows, sortedRows.reversed())
        for (sweep in sweeps) {
            for (r in sweep) {
                val targets = rows.getValue(r).associateWith { m ->
                    val nbrs = famAdj[m].orEmpty()
                    var sum = 0f
                    var wSum = 0f
                    for (nb in nbrs) {
                        val p = pos[nb] ?: continue
                        val w = if (gen[nb] != r) 2f else 0.5f
                        sum += p.x * w
                        wSum += w
                    }
                    if (wSum > 0f) sum / wSum else (pos[m]?.x ?: 0f)
                }
                placeRow(r, targets)
            }
        }
    }

    // Anchor the protagonist at (0, 0) while preserving relative family layout.
    val rootX = pos[root]?.x ?: 0f
    if (rootX != 0f) {
        for (k in gen.keys) pos[k]?.let { pos[k] = Offset(it.x - rootX, it.y) }
    }
    pos[root] = Offset.Zero
    val familyNodes = gen.keys

    // 2. Everyone else: clusters by kind of relation, stacked under the family block.
    val buckets = linkedMapOf(
        "romance" to ("Love interests" to RelationType.ROMANCE),
        "friend" to ("Friends" to RelationType.FRIEND),
        "acquaintance" to ("Acquaintances" to RelationType.ACQUAINTANCE),
        "rival" to ("Rivals" to RelationType.RIVAL),
        "family" to ("Other family" to RelationType.FAMILY),
        "neutral" to ("Other relations" to RelationType.NEUTRAL),
        "knows" to ("Knows" to RelationType.NEUTRAL),
        "other" to ("Linked through others" to RelationType.NEUTRAL),
    )
    val members = LinkedHashMap<String, MutableList<String>>()
    val implicit = HashSet<TEdge>()
    for (k in g.nodes) {
        if (k in familyNodes) continue
        val e = g.edges.firstOrNull { it.firstLevel && (it.b == k || it.a == k) }
        val bucket = when {
            e == null -> null
            e.isKnows -> "knows"
            else -> when (e.type) {
                RelationType.ROMANCE -> "romance"; RelationType.FRIEND -> "friend"; RelationType.RIVAL -> "rival"; RelationType.ACQUAINTANCE -> "acquaintance"
                RelationType.FAMILY -> "family"; else -> "neutral"
            }
        }
        if (e != null) implicit += e
        if (bucket != null) members.getOrPut(bucket) { ArrayList() } += k
    }
    // Characters only linked through someone else get their own cluster (not their anchor's, which
    // would make Céline's mother look like a romance), ordered next to each other by anchor.
    val second = g.nodes.filter { k -> k !in familyNodes && members.values.none { k in it } }
        .sortedBy { k ->
            val link = g.edges.firstOrNull { it.b == k } ?: g.edges.firstOrNull { it.a == k }
            val anchor = link?.let { if (it.a == k) it.b else it.a }
            members.entries.indexOfFirst { anchor in it.value }.let { if (it < 0) 99 else it }
        }
    if (second.isNotEmpty()) members.getOrPut("other") { ArrayList() } += second
    // Inside the family block only the links of the family tree itself are drawn; other kinship
    // (an aunt is also the aunt of the sister...) is implied and listed on the character's sheet.
    for (e in g.edges) {
        if (!isFamilyTreeEdge(e) || e.a !in gen || e.b !in gen) continue
        val isTreeLink = parent[e.b] == e.a || parent[e.a] == e.b
        if (!isTreeLink) implicit += e
    }
    val familyBottom = (gen.values.maxOrNull() ?: 0) * ROW
    var y = max(familyBottom, 0f) + ROW + 10f
    val groups = ArrayList<TGroup>()
    for ((id, list) in members.entries.sortedBy { buckets.keys.indexOf(it.key) }) {
        if (list.isEmpty()) continue
        val (title, type) = buckets.getValue(id)
        // Related members side by side (a pair is never split over two rows).
        val inGroup = list.toSet()
        val linked = HashMap<String, MutableList<String>>()
        g.edges.filter { it.a in inGroup && it.b in inGroup }.forEach { e -> linked.getOrPut(e.a) { ArrayList() } += e.b; linked.getOrPut(e.b) { ArrayList() } += e.a }
        val ordered = ArrayList<String>()
        for (k in list) {
            if (k in ordered) continue
            ordered += k
            var cur = k
            while (true) { val nx = linked[cur]?.firstOrNull { it !in ordered } ?: break; ordered += nx; cur = nx }
        }
        val cols = min(ordered.size, ceil(sqrt(ordered.size * 1.4)).toInt().coerceIn(2, 4)).coerceAtLeast(1)
        val slots = ArrayList<String?>()
        for ((i, k) in ordered.withIndex()) {
            val next = ordered.getOrNull(i + 1)
            if (next != null && linked[k]?.contains(next) == true && slots.size % cols == cols - 1 && cols > 1) slots += null
            slots += k
        }
        val rowsN = ceil(slots.size / cols.toFloat()).toInt()
        val top = y + 30f // room for the title
        slots.forEachIndexed { i, k ->
            if (k == null) return@forEachIndexed
            val c = i % cols; val r = i / cols
            val inRow = if (r == rowsN - 1) slots.size - r * cols else cols
            val x = (c - (inRow - 1) / 2f) * COL
            pos[k] = Offset(x, top + CARD_H / 2 + r * GRID_ROW)
        }
        groups += TGroup(id, title, type, ordered)
        y = top + rowsN * GRID_ROW + 54f
    }
    val roles = HashMap(g.roles)
    val onCard = HashSet(g.labelOnCard)
    for (grp in groups) for (k in grp.members) {
        val first = g.edges.firstOrNull { it.firstLevel && (it.a == k || it.b == k) }
        if (first != null && !first.isKnows) continue
        val other = g.edges.firstOrNull { !it.firstLevel && !it.isKnows && (it.a == k || it.b == k) } ?: continue
        val otherKey = if (other.a == k) other.b else other.a
        val label = if (other.rel.fromKey == k) other.rel.label else inverseLabel(other.rel.label) ?: continue
        roles[k] = Role("$label · ${shortName(ctx.name(otherKey))}", other.type)
        onCard += other
    }
    return g.copy(auto = pos, groups = groups, implicit = implicit, gen = gen, roles = roles, labelOnCard = onCard)
}

// ---- radial: close relations on an inner ring, acquaintances on an outer one --------------------

private fun radialLayout(g: TGraph, ctx: GameCtx): TGraph {
    val root = g.root
    val firstEdges = g.edges.filter { it.firstLevel }
    val inner = firstEdges.filter { !it.isKnows }.map { if (it.a == root) it.b else it.a }.distinct()
    val knows = firstEdges.filter { it.isKnows }.map { if (it.a == root) it.b else it.a }.distinct().filter { it !in inner }
    val firstSet = (inner + knows).toSet()
    val second = g.nodes.filter { it != root && it !in firstSet }

    val pos = HashMap<String, Offset>()
    pos[root] = Offset.Zero
    fun ring(n: Int, minR: Float, pitch: Float): Pair<Float, Float> {
        // ellipse wider than tall: cards are wide; circumference ≈ n * pitch
        val r = max(minR, n * pitch / (2 * PI.toFloat() * 1.15f))
        return r * 1.3f to r
    }
    val (rx1, ry1) = ring(inner.size, 200f, 158f)
    val angle = HashMap<String, Double>()
    inner.forEachIndexed { i, k ->
        val a = -PI / 2 + i * 2 * PI / inner.size.coerceAtLeast(1)
        angle[k] = a
        pos[k] = Offset((cos(a) * rx1).toFloat(), (sin(a) * ry1).toFloat())
    }
    // second level: outside their anchor, spread along a ring large enough to avoid card overlap
    val (minR2x, minR2y) = ring(second.size, ry1 + 130f, 155f)
    val r2x = max(rx1 + 175f, minR2x); val r2y = max(ry1 + 130f, minR2y)
    val wanted = second.map { k ->
        val link = g.edges.firstOrNull { it.b == k } ?: g.edges.firstOrNull { it.a == k }
        val anchor = link?.let { if (it.a == k) it.b else it.a }
        k to (angle[anchor] ?: (PI / 2))
    }.sortedBy { it.second }
    val step = if (wanted.isEmpty()) 0.0 else min(2 * PI / wanted.size, 150.0 / ((r2x + r2y) / 2))
    val angles = DoubleArray(wanted.size) { wanted[it].second }
    for (i in 1 until angles.size) angles[i] = max(angles[i], angles[i - 1] + step)
    if (angles.isNotEmpty()) {
        // Prevent wrap-around collision between the last and first cards on ring 2.
        val span = angles.last() - angles.first()
        val maxSpan = 2 * PI - step
        if (span > maxSpan && wanted.size > 1) {
            val base = angles.first()
            for (i in angles.indices) angles[i] = base + i * maxSpan / (wanted.size - 1)
        }
        val shift = wanted.map { it.second }.average() - angles.average()
        wanted.forEachIndexed { i, (k, _) ->
            val a = angles[i] + shift
            angle[k] = a
            pos[k] = Offset((cos(a) * r2x).toFloat(), (sin(a) * r2y).toFloat())
        }
    }
    // acquaintances: one dashed ring, no individual lines
    val rings = ArrayList<TRing>()
    val implicit = HashSet<TEdge>()
    if (knows.isNotEmpty()) {
        val minR = (if (second.isEmpty()) ry1 + 150f else r2y + 140f)
        val (rx3, ry3) = ring(knows.size, minR, 150f)
        val sorted = knows.sortedBy { ctx.name(it) }
        sorted.forEachIndexed { i, k ->
            val a = -PI / 2 + (i + 0.5) * 2 * PI / sorted.size
            pos[k] = Offset((cos(a) * rx3).toFloat(), (sin(a) * ry3).toFloat())
        }
        rings += TRing("Acquaintances · ${knows.size}", rx3, ry3, knows.toSet())
        implicit += firstEdges.filter { it.isKnows }
    }
    // Links between two inner-ring characters would criss-cross the circle; their cards already say how
    // they relate to the protagonist, and the character sheet lists the rest.
    val firstRing = inner.toSet() + knows.toSet()
    implicit += g.edges.filter { !it.firstLevel && it.a in firstRing && it.b in firstRing }
    implicit += g.edges.filter { !it.firstLevel && it.rel.isAuto && it.rel.evidence?.startsWith("Inferred") == true }
    return g.copy(auto = pos, rings = rings, implicit = implicit)
}

// ---- geometry shared by the screen and the PNG export ------------------------------------------

/** A drawable connector in world coordinates. Polyline, or a quadratic curve when [curve] (3 points). */
data class EdgeShape(
    val edge: TEdge?,
    val type: RelationType,
    val points: List<Offset>,
    val curve: Boolean,
    val label: String?,
    val labelAt: Offset,
    val faint: Boolean,
    val dashed: Boolean,
)

data class FrameShape(val group: TGroup, val rect: Rect)

class TreeGeometry(val edges: List<EdgeShape>, val frames: List<FrameShape>, val rings: List<TRing>)

private fun cardBorder(c: Offset, toward: Offset): Offset {
    val d = toward - c
    val len = hypot(d.x, d.y)
    if (len < 1f) return c
    val ux = d.x / len; val uy = d.y / len
    val t = min(if (ux != 0f) (CARD_W / 2 + 2) / abs(ux) else 1e9f, if (uy != 0f) (CARD_H / 2 + 2) / abs(uy) else 1e9f)
    return c + Offset(ux * t, uy * t)
}

private fun quadPoint(p0: Offset, c: Offset, p1: Offset, t: Float): Offset {
    val u = 1 - t
    return p0 * (u * u) + c * (2 * u * t) + p1 * (t * t)
}

fun TGraph.geometry(pos: Map<String, Offset>): TreeGeometry {
    val shapes = ArrayList<EdgeShape>()
    val frames = groups.mapNotNull { grp ->
        val pts = grp.members.mapNotNull { pos[it] }
        if (pts.isEmpty()) return@mapNotNull null
        val l = pts.minOf { it.x } - CARD_W / 2 - 14; val r = pts.maxOf { it.x } + CARD_W / 2 + 14
        val t = pts.minOf { it.y } - CARD_H / 2 - 34; val b = pts.maxOf { it.y } + CARD_H / 2 + 14
        FrameShape(grp, Rect(l, t, r, b))
    }
    val rootPos = pos[root] ?: Offset.Zero

    // Tree: one light trunk down the left from the protagonist, with a short tick into each cluster.
    if (layout == "tree" && frames.isNotEmpty()) {
        val minX = min(frames.minOf { it.rect.left }, pos.values.minOf { it.x } - CARD_W / 2)
        val trunkX = minX - 26f
        val start = Offset(rootPos.x - CARD_W / 2 + 18f, rootPos.y + CARD_H / 2)
        val y0 = rootPos.y + CARD_H / 2 + 62f
        val last = frames.maxOf { it.rect.top + 17f }
        shapes += EdgeShape(null, RelationType.NEUTRAL, listOf(start, Offset(start.x, y0), Offset(trunkX, y0), Offset(trunkX, last)),
            curve = false, label = null, labelAt = Offset.Zero, faint = true, dashed = false)
        for (f in frames) {
            val yIn = f.rect.top + 17f
            shapes += EdgeShape(null, f.group.type, listOf(Offset(trunkX, yIn), Offset(f.rect.left, yIn)), curve = false, label = null,
                labelAt = Offset.Zero, faint = f.group.id == "knows", dashed = false)
        }
    }
    var bracket = 0
    val frameOf = HashMap<String, TGroup>().apply { groups.forEach { g -> g.members.forEach { put(it, g) } } }
    for (e in edges) {
        if (e in implicit) continue
        // Tree: a link between two clusters that a card already spells out ("Parent · Céline")
        // would only cut across other clusters.
        if (layout == "tree" && e in labelOnCard && frameOf[e.a] != null && frameOf[e.b] != null && frameOf[e.a] !== frameOf[e.b]) continue
        val a = pos[e.a] ?: continue; val b = pos[e.b] ?: continue
        val label = if (e in labelOnCard) null else e.rel.label
        val dashed = e.type == RelationType.NEUTRAL
        val faint = e.rel.isAuto && e.rel.confidence < 0.5f
        val famA = gen[e.a]; val famB = gen[e.b]
        if (layout == "tree" && famA != null && famB != null && isFamilyTreeEdge(e)) {
            if (abs(a.y - b.y) > 30f) {
                // family-tree elbow: down from the upper card, across, down into the lower card
                val (up, low) = if (a.y < b.y) a to b else b to a
                val midY = (up.y + low.y) / 2
                val p0 = Offset(up.x, up.y + CARD_H / 2); val p3 = Offset(low.x, low.y - CARD_H / 2)
                val lowEnd = if (low == b) p3 else p0
                shapes += EdgeShape(e, e.type, listOf(p0, Offset(up.x, midY), Offset(low.x, midY), p3), false, label,
                    Offset(if (low == b) low.x else up.x, (midY + lowEnd.y) / 2), faint, dashed)
            } else {
                // same generation: a bracket under both cards
                val d = 18f + (bracket++ % 3) * 12f
                val by = max(a.y, b.y) + CARD_H / 2 + d
                val p0 = Offset(a.x, a.y + CARD_H / 2); val p3 = Offset(b.x, b.y + CARD_H / 2)
                shapes += EdgeShape(e, e.type, listOf(p0, Offset(a.x, by), Offset(b.x, by), p3), false, label,
                    Offset((a.x + b.x) / 2, by), faint, dashed)
            }
            continue
        }
        if (layout == "tree" && abs(a.y - b.y) < 2f && abs(abs(a.x - b.x) - COL) < 2f) {
            // neighbours in a cluster: a short link between the cards
            val (l, r) = if (a.x < b.x) a to b else b to a
            val p0 = Offset(l.x + CARD_W / 2, l.y); val p1 = Offset(r.x - CARD_W / 2, r.y)
            shapes += EdgeShape(e, e.type, listOf(p0, p1), false, label, (p0 + p1) / 2f, faint, dashed)
            continue
        }
        if (e.firstLevel && layout != "tree") {
            // radial spokes from the protagonist are straight
            val p0 = cardBorder(a, b); val p1 = cardBorder(b, a)
            shapes += EdgeShape(e, e.type, listOf(p0, p1), false, label, (p0 + p1) / 2f, faint, dashed)
            continue
        }
        // Everything else bends away from the centre of the drawing so it doesn't cut through the middle.
        val mid = (a + b) / 2f
        val away = mid - rootPos
        val len = hypot(away.x, away.y)
        val d = b - a
        val dl = hypot(d.x, d.y).coerceAtLeast(1f)
        // a line between opposite sides would cross the protagonist: bulge it well clear
        val crossesCentre = len < max(CARD_W, 0.35f * dl)
        val normal = if (!crossesCentre) away / len else Offset(-d.y / dl, d.x / dl).let { n -> if (n.x < 0) -n else n }
        val ctrl = mid + normal * (if (crossesCentre) 0.75f * dl else 0.28f * dl + 30f)
        val p0 = cardBorder(a, ctrl); val p1 = cardBorder(b, ctrl)
        shapes += EdgeShape(e, e.type, listOf(p0, ctrl, p1), true, label, quadPoint(p0, ctrl, p1, 0.5f), faint, dashed)
    }
    val titles = frames.map { f -> Rect(f.rect.left, f.rect.top, f.rect.left + 14 + f.group.title.length * 7.5f + 40, f.rect.top + 28) }
    return TreeGeometry(placeLabels(shapes, pos, titles), frames, rings)
}

/** Point at fraction [t] of the shape's length. */
private fun EdgeShape.pointAt(t: Float): Offset {
    if (curve) return quadPoint(points[0], points[1], points[2], t)
    val segs = points.zipWithNext()
    val total = segs.sumOf { (p, q) -> hypot(q.x - p.x, q.y - p.y).toDouble() }.toFloat().coerceAtLeast(1f)
    var left = t * total
    for ((p, q) in segs) {
        val l = hypot(q.x - p.x, q.y - p.y)
        if (left <= l) return p + (q - p) * (left / l.coerceAtLeast(1e-3f))
        left -= l
    }
    return points.last()
}

/**
 * Moves each label along its line to the first spot where its pill covers neither a card nor
 * another label (cards are drawn over lines, so a label under a card would be hidden).
 */
private fun placeLabels(shapes: List<EdgeShape>, pos: Map<String, Offset>, extra: List<Rect> = emptyList()): List<EdgeShape> {
    val cards = pos.values.map { Rect(it.x - CARD_W / 2 - 4, it.y - CARD_H / 2 - 4, it.x + CARD_W / 2 + 4, it.y + CARD_H / 2 + 4) } + extra
    val placed = ArrayList<Rect>()
    val tries = floatArrayOf(0.5f, 0.42f, 0.58f, 0.34f, 0.66f, 0.26f, 0.74f, 0.18f, 0.82f, 0.1f, 0.9f)
    return shapes.map { sh ->
        val label = sh.label ?: return@map sh
        val w = label.length * 6.4f + 20f; val h = 20f
        fun box(c: Offset) = Rect(c.x - w / 2, c.y - h / 2, c.x + w / 2, c.y + h / 2)
        val pref = if (sh.labelAt != Offset.Zero) listOf(sh.labelAt) else emptyList()
        val spot = (pref + tries.map { sh.pointAt(it) }).firstOrNull { c -> val b = box(c); cards.none { it.overlaps(b) } && placed.none { it.overlaps(b) } }
            ?: (pref + tries.map { sh.pointAt(it) }).firstOrNull { c -> cards.none { it.overlaps(box(c)) } }
            ?: sh.labelAt
        placed += box(spot)
        sh.copy(labelAt = spot)
    }
}

/**
 * A name short enough for a card: "Lady Steel" and "Dr. Moora" stay whole (a first word alone would
 * be a title), "Agust Algerone Arlington" becomes "Agust".
 */
fun shortName(full: String): String {
    val words = full.trim().split(Regex("""\s+"""))
    if (words.size <= 1) return full.trim()
    val first = words[0].lowercase().trimEnd('.')
    if (first in TITLES) return words.take(2).joinToString(" ")
    return if (full.length <= 14) full.trim() else words[0]
}

private val TITLES = setOf("dr", "mr", "mrs", "ms", "miss", "mx", "sir", "lady", "lord", "dame", "professor", "prof", "dean", "principal",
    "captain", "capt", "commander", "general", "colonel", "major", "lieutenant", "sergeant", "officer", "agent", "detective", "doctor", "nurse",
    "father", "mother", "sister", "brother", "aunt", "uncle", "king", "queen", "prince", "princess", "duke", "duchess", "count", "countess",
    "master", "mistress", "madam", "madame", "señor", "señora", "herr", "frau", "the", "big", "little", "old", "young")
