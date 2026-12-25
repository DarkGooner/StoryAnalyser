package com.storyanalyser.parser.rpgmaker

import com.storyanalyser.core.model.Engine

/** Lenient accessors over the normalised JSON / Marshal value trees. */
object Rm {
    @Suppress("UNCHECKED_CAST")
    fun map(x: Any?): Map<Any?, Any?>? = x as? Map<Any?, Any?>

    fun list(x: Any?): List<Any?> = x as? List<Any?> ?: emptyList()

    fun str(x: Any?): String? = when (x) {
        null -> null
        is String -> x
        is Number, is Boolean -> x.toString()
        else -> null
    }

    fun long(x: Any?): Long? = when (x) {
        is Long -> x
        is Int -> x.toLong()
        is Double -> x.toLong()
        is java.math.BigInteger -> x.toLong()
        is Boolean -> if (x) 1 else 0
        is String -> x.trim().toLongOrNull()
        else -> null
    }

    fun int(x: Any?): Int = long(x)?.toInt() ?: 0

    /** First present key; JSON uses camelCase (`faceName`), Ruby ivars snake_case (`face_name`). */
    fun get(m: Map<Any?, Any?>?, vararg keys: String): Any? {
        if (m == null) return null
        for (k in keys) if (m.containsKey(k)) return m[k]
        return null
    }

    /**
     * Id → record for RPG Maker collections: JSON/Ruby arrays (`[null, {...}, ...]`, index = id)
     * and Ruby hashes (`{1 => RPG::Event}`).
     */
    fun records(x: Any?): List<Pair<Int, Map<Any?, Any?>>> = when (x) {
        is List<*> -> x.mapIndexedNotNull { i, v ->
            val m = map(v) ?: return@mapIndexedNotNull null
            (long(m["id"])?.toInt()?.takeIf { it > 0 } ?: i) to m
        }
        is Map<*, *> -> x.entries.mapNotNull { (k, v) ->
            val m = map(v) ?: return@mapNotNull null
            val id = long(k)?.toInt() ?: long(m["id"])?.toInt() ?: return@mapNotNull null
            id to m
        }.sortedBy { it.first }
        else -> emptyList()
    }
}

data class ActorInfo(val id: Int, val name: String, val faceName: String?, val faceIndex: Int)

/** Game-wide tables needed while interpreting events (names for switches, variables, actors, maps). */
class RmContext(
    val engine: Engine,
    val actors: Map<Int, ActorInfo> = emptyMap(),
    val switches: List<String?> = emptyList(),
    val variables: List<String?> = emptyList(),
    val mapNames: Map<Int, String> = emptyMap(),
    val commonEventNames: Map<Int, String> = emptyMap(),
    /** The game's screen size: picture positions are in these pixels. */
    val screenW: Int = defaultScreen(engine).first,
    val screenH: Int = defaultScreen(engine).second,
) {
    val isXp: Boolean get() = engine == Engine.RPGMAKER_XP

    private val actorsByName: Map<String, ActorInfo> =
        actors.values.filter { it.name.isNotBlank() }.associateBy { it.name.trim().lowercase() }

    fun actorByName(name: String): ActorInfo? = actorsByName[name.trim().lowercase()]

    fun actorByFace(face: String?, index: Int): ActorInfo? {
        if (face.isNullOrBlank()) return null
        val matches = actors.values.filter { it.faceName.equals(face, ignoreCase = true) && it.faceIndex == index }
        return matches.singleOrNull()
    }

    fun switchName(id: Int): String = switches.getOrNull(id)?.takeIf { it.isNotBlank() }?.let { "[$it]" } ?: "switch #$id"
    fun variableName(id: Int): String = variables.getOrNull(id)?.takeIf { it.isNotBlank() }?.let { "[$it]" } ?: "variable #$id"
    fun actorName(id: Int): String = actors[id]?.name?.takeIf { it.isNotBlank() } ?: "actor #$id"
    fun mapName(id: Int): String = mapNames[id] ?: "map #$id"

    companion object {
        fun defaultScreen(engine: Engine): Pair<Int, Int> = when (engine) {
            Engine.RPGMAKER_XP -> 640 to 480
            Engine.RPGMAKER_VX, Engine.RPGMAKER_VXACE -> 544 to 416
            else -> 816 to 624
        }

        /**
         * Screen size of an MV/MZ game: MZ keeps it in System (`advanced.screenWidth`), MV games
         * set it with a plugin (`"Screen Width":"1280"`, `screenWidth`...).
         */
        fun screenOf(engine: Engine, system: Map<Any?, Any?>?, pluginsJs: String?): Pair<Int, Int> {
            val adv = Rm.map(system?.get("advanced"))
            val w = Rm.long(adv?.get("screenWidth"))?.toInt(); val h = Rm.long(adv?.get("screenHeight"))?.toInt()
            if (w != null && h != null && w > 0 && h > 0) return w to h
            if (pluginsJs != null) {
                fun find(name: String): Int? = Regex("""\\?"$name\\?"\s*:\s*\\?"?(\d{3,4})""", RegexOption.IGNORE_CASE).find(pluginsJs)?.groupValues?.get(1)?.toIntOrNull()
                val pw = find("Screen ?Width") ?: find("screenWidth")
                val ph = find("Screen ?Height") ?: find("screenHeight")
                if (pw != null && ph != null) return pw to ph
            }
            return defaultScreen(engine)
        }

        fun actorsFrom(data: Any?): Map<Int, ActorInfo> = Rm.records(data).associate { (id, m) ->
            id to ActorInfo(
                id = id,
                name = Rm.str(m["name"]) ?: "",
                faceName = Rm.str(Rm.get(m, "faceName", "face_name"))?.takeIf { it.isNotBlank() },
                faceIndex = Rm.int(Rm.get(m, "faceIndex", "face_index")),
            )
        }

        fun namesFrom(list: Any?): List<String?> = Rm.list(list).map(Rm::str)

        fun mapNamesFrom(data: Any?): Map<Int, String> = Rm.records(data).associate { (id, m) -> id to (Rm.str(m["name"]) ?: "Map $id") }
    }
}
