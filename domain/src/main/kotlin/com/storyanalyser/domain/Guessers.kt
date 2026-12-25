package com.storyanalyser.domain

import com.storyanalyser.core.model.Engine

/** A character as the analysers see it. [key] is the stable id (`e`, `actor:3`, `name:Guard`). */
data class CharacterInfo(
    val key: String,
    val name: String,
    val lineCount: Int,
    val isDynamicName: Boolean = false,
)

object ProtagonistGuesser {
    private val playerIds = setOf("mc", "p", "pc", "player", "me", "y", "you", "hero", "protagonist", "m", "mc_name", "i")

    /**
     * RPG Maker: the first actor. Ren'Py: a player-named or conventionally named character
     * (`mc`, `p`, `player`...), else whoever speaks most.
     */
    fun guess(engine: Engine, characters: List<CharacterInfo>): String? {
        val speaking = characters.filter { it.lineCount > 0 }
        if (engine != Engine.RENPY) {
            characters.firstOrNull { it.key == "actor:1" }?.let { return it.key }
        }
        val conventional = speaking.filter { it.key.lowercase() in playerIds || it.isDynamicName }
        conventional.maxByOrNull { it.lineCount }?.let { return it.key }
        return speaking.filter { !it.key.startsWith("name:") }.maxByOrNull { it.lineCount }?.key
            ?: speaking.maxByOrNull { it.lineCount }?.key
    }
}
