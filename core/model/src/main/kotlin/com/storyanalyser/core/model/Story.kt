package com.storyanalyser.core.model

/** Game engines the app knows about. */
enum class Engine(val displayName: String) {
    RENPY("Ren'Py"),
    RPGMAKER_MV_MZ("RPG Maker MV/MZ"),
    RPGMAKER_XP("RPG Maker XP"),
    RPGMAKER_VX("RPG Maker VX"),
    RPGMAKER_VXACE("RPG Maker VX Ace"),
    UNKNOWN("Unknown"),
    // appended: the IR codec stores the ordinal
    BOOK("Book"),
}

/**
 * One parsed source unit (a `.rpy`/`.rpyc` file, an RPG Maker map, ...).
 *
 * [nodes] is the top-level statement list in source order. Labels are [LabelNode]s inside it,
 * so fall-through from one label into the next is represented naturally by sequence order.
 */
data class ParsedScript(
    /** Logical path, e.g. `game/script.rpy` or `game/archive.rpa!/script.rpyc`. */
    val path: String,
    val engine: Engine,
    val nodes: List<StoryNode>,
    val characters: List<CharacterDef> = emptyList(),
    val images: List<ImageDecl> = emptyList(),
    /** Non-fatal problems found while parsing this file. */
    val warnings: List<String> = emptyList(),
    /** Labels where the game starts (e.g. RPG Maker's start map), when this file declares them. */
    val entryPoints: List<String> = emptyList(),
    /**
     * Quoted names in a file that sets up a scene replay gallery (`Replay(...)`): the labels among
     * them are the scenes the game lets you replay — in adult games, its sex scenes.
     */
    val replayRefs: List<String> = emptyList(),
) {
    /** All labels in this script, including nested ones, in source order. */
    fun labels(): List<LabelNode> {
        val out = ArrayList<LabelNode>()
        StoryNodes.walk(nodes) { if (it is LabelNode) out += it }
        return out
    }

    /** All dialogue lines in source order (not play order). */
    fun sayNodes(): List<SayNode> {
        val out = ArrayList<SayNode>()
        StoryNodes.walk(nodes) {
            when (it) {
                is SayNode -> out += it
                is MenuNode -> it.caption?.let(out::add)
                else -> Unit
            }
        }
        return out
    }
}

/** Engine-neutral story statement. [line] is the 1-based source line (0 when unknown). */
sealed interface StoryNode {
    val line: Int
}

/** A jump/call target. Ren'Py labels, RPG Maker event pages and common events. */
data class LabelNode(
    override val line: Int,
    val name: String,
    val body: List<StoryNode>,
    val parameters: String? = null,
    /** Human-readable title (RPG Maker event / common event / map name), when different from [name]. */
    val title: String? = null,
) : StoryNode

enum class SayKind { NORMAL, EXTEND }

/**
 * A dialogue line. Exactly one of [speakerId] (reference to a [CharacterDef.id]) or
 * [speakerName] (a literal display name) is set for spoken lines; both null means narration.
 */
data class SayNode(
    override val line: Int,
    val speakerId: String?,
    val speakerName: String?,
    /** Display text: markup tags removed, escapes resolved. */
    val text: String,
    /** Text as written in the script, minus string escapes (tags kept). */
    val rawText: String = text,
    /** Image attributes (`e happy "Hi"` -> ["happy"]); used for expression avatars. */
    val attributes: List<String> = emptyList(),
    val kind: SayKind = SayKind.NORMAL,
) : StoryNode {
    val isNarration: Boolean get() = speakerId == null && speakerName == null
}

data class MenuNode(
    override val line: Int,
    val name: String?,
    /** Question shown with the menu, if any. */
    val caption: SayNode?,
    val choices: List<ChoiceNode>,
) : StoryNode

data class ChoiceNode(
    override val line: Int,
    val text: String,
    /** Condition source (`if` clause), null when always available. */
    val condition: String?,
    val body: List<StoryNode>,
) : StoryNode

data class IfBranch(
    /** Condition source, null for `else`. */
    val condition: String?,
    val body: List<StoryNode>,
)

data class IfNode(override val line: Int, val branches: List<IfBranch>) : StoryNode

data class WhileNode(override val line: Int, val condition: String, val body: List<StoryNode>) : StoryNode

data class JumpNode(override val line: Int, val target: String, val isExpression: Boolean = false) : StoryNode

data class CallNode(override val line: Int, val target: String, val isExpression: Boolean = false) : StoryNode

data class ReturnNode(override val line: Int) : StoryNode

/** Scene change; used as a scene marker in the timeline. */
data class SceneNode(override val line: Int, val image: String?) : StoryNode

/** Sprite shown; used to pick expression avatars. */
data class ShowNode(override val line: Int, val image: String) : StoryNode

/** A single script statement (e.g. `$ lucy_love += 1`). Kept short. */
data class PythonNode(override val line: Int, val source: String) : StoryNode

/**
 * A screen the player navigates with buttons (free roam, phone, map, point-and-click). Only what moves
 * the story is kept: each button's destination.
 */
data class ScreenNode(override val line: Int, val name: String, val buttons: List<ScreenButton>) : StoryNode

/** [target] is a label, or `screen:<name>` for a button that opens another screen. */
data class ScreenButton(val caption: String, val target: String, val isCall: Boolean, val condition: String? = null)

/** `call screen x` / `renpy.call_screen("x")`: the story waits for the player to press a button of screen [screen]. */
data class ScreenCallNode(override val line: Int, val screen: String) : StoryNode

/**
 * A description of someone found in the game's own data — a codex / encyclopedia / journal /
 * contacts entry, a bio object, an RPG Maker actor profile. Engine-neutral: the parser fills in
 * what it could recognise and the analysers decide whether it is about a character.
 */
data class ProfileNode(
    override val line: Int,
    /** Entry title, e.g. "Calista Szuzume". Null for an update that names the entry by variable. */
    val name: String?,
    /** Section the entry is filed under ("Characters", "Ships"...), if any. */
    val category: String?,
    val texts: List<String>,
    val image: String? = null,
    /** Variable the entry was stored in (`codex_calista = add_codex_entry(...)`). */
    val assignedTo: String? = null,
    /** For updates: the variable of the entry being updated. */
    val targetVar: String? = null,
    /** Condition the entry is created under inside its code block (`if game.is_special:`), if any. */
    val guard: String? = null,
    /** Known character id when the source states it (RPG Maker actor). */
    val characterId: String? = null,
) : StoryNode

/** A character declared by the game. */
data class CharacterDef(
    /** Engine identifier, e.g. Ren'Py variable `e`, RPG Maker `actor:3`. */
    val id: String,
    /** Display name, null when unnamed (e.g. `Character(None)`). */
    val name: String?,
    /** Ren'Py image tag linked to this character (`image="eileen"`). */
    val imageTag: String? = null,
    /** `#rrggbb` text colour if declared. */
    val color: String? = null,
    /** True when the name is computed at runtime (player-chosen name, `[mc]`, DynamicCharacter). */
    val isDynamicName: Boolean = false,
    /** Asset path of a portrait / face image, when the engine declares one directly. */
    val avatarAsset: String? = null,
    /** Cell index when [avatarAsset] is an RPG Maker face set (4 x 2 grid of faces). */
    val avatarFaceIndex: Int? = null,
    /** Short description from the game (RPG Maker actor profile / nickname). */
    val profile: String? = null,
    val sourcePath: String = "",
    val line: Int = 0,
)

/** `image eileen happy = "eileen_happy.png"` and similar. */
data class ImageDecl(
    /** Space separated image name, e.g. `side eileen happy`. */
    val name: String,
    /** Referenced asset (relative to the game dir) when it could be determined statically. */
    val assetPath: String?,
    val line: Int = 0,
)

/** Helpers over node trees. */
object StoryNodes {
    /** Depth-first pre-order walk over every node, including nodes inside blocks. */
    fun walk(nodes: List<StoryNode>, visit: (StoryNode) -> Unit) {
        // Explicit stack: scripts can nest deeply and must not overflow the thread stack.
        val stack = ArrayDeque<Iterator<StoryNode>>()
        stack.addLast(nodes.iterator())
        while (stack.isNotEmpty()) {
            val it = stack.last()
            if (!it.hasNext()) {
                stack.removeLast(); continue
            }
            val node = it.next()
            visit(node)
            children(node)?.let { if (it.isNotEmpty()) stack.addLast(it.iterator()) }
        }
    }

    fun children(node: StoryNode): List<StoryNode>? = when (node) {
        is LabelNode -> node.body
        is MenuNode -> node.choices
        is ChoiceNode -> node.body
        is IfNode -> node.branches.flatMap { it.body }
        is WhileNode -> node.body
        else -> null
    }

    fun count(nodes: List<StoryNode>): Int {
        var n = 0
        walk(nodes) { n++ }
        return n
    }
}
