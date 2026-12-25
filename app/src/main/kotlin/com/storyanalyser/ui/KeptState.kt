package com.storyanalyser.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf

/**
 * Screen state that outlives the screen: what you were reading, where the list was scrolled, the
 * filters and searches you set. Going to another screen and back (or opening a character and
 * returning) finds everything as it was. Kept in memory for as long as the app runs.
 */
object KeptState {
    private val map = HashMap<String, MutableState<*>>()

    @Suppress("UNCHECKED_CAST")
    fun <T> get(key: String, init: () -> T): MutableState<T> = synchronized(map) { map.getOrPut(key) { mutableStateOf(init()) } as MutableState<T> }

    @Composable
    fun <T> remember(key: String, init: () -> T): MutableState<T> = androidx.compose.runtime.remember(key) { get(key, init) }

    /** Forget the state of one game (when it is removed or analysed again). */
    fun forget(prefix: String) = synchronized(map) { map.keys.removeAll { it.startsWith(prefix) } }
}
