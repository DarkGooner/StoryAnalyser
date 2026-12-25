package com.storyanalyser

import android.content.Context
import com.storyanalyser.data.Selections
import com.storyanalyser.ui.theme.ThemeChoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** Small settings store; values the UI observes are exposed as StateFlows. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("story_prefs", Context.MODE_PRIVATE)

    private val _theme = MutableStateFlow(runCatching { ThemeChoice.valueOf(sp.getString("theme", null)!!) }.getOrDefault(ThemeChoice.NOCTURNE))
    val theme: StateFlow<ThemeChoice> = _theme.asStateFlow()
    fun setTheme(t: ThemeChoice) { sp.edit().putString("theme", t.name).apply(); _theme.value = t }

    private val _narration = MutableStateFlow(sp.getBoolean("narration", true))
    val narration: StateFlow<Boolean> = _narration.asStateFlow()
    fun setNarration(v: Boolean) { sp.edit().putBoolean("narration", v).apply(); _narration.value = v }

    private val _pictures = MutableStateFlow(sp.getBoolean("pictures", true))
    val pictures: kotlinx.coroutines.flow.StateFlow<Boolean> = _pictures
    fun setPictures(v: Boolean) { sp.edit().putBoolean("pictures", v).apply(); _pictures.value = v }

    private val _allBranches = MutableStateFlow(sp.getBoolean("all_branches", false))
    val allBranchesDefault: StateFlow<Boolean> = _allBranches.asStateFlow()
    fun setAllBranchesDefault(v: Boolean) { sp.edit().putBoolean("all_branches", v).apply(); _allBranches.value = v }

    private val _ai = MutableStateFlow(com.storyanalyser.data.ai.AiConfig.fromJson(sp.getString("ai", null)))
    /** AI connections and the master switch for every AI feature. */
    val ai: StateFlow<com.storyanalyser.data.ai.AiConfig> = _ai.asStateFlow()
    private var onAi: (com.storyanalyser.data.ai.AiConfig) -> Unit = {}
    fun setAi(given: com.storyanalyser.data.ai.AiConfig) {
        val c = given.copy(endpoints = given.endpoints.map { it.known() })
        sp.edit().putString("ai", c.toJson()).apply(); _ai.value = c; onAi(c)
    }

    /** The adult-scenes section (off until the user turns it on and confirms they are 18+). */
    private val _adult = MutableStateFlow(sp.getBoolean("adult_scenes", false))
    val adult: StateFlow<Boolean> = _adult.asStateFlow()
    fun setAdult(v: Boolean) { sp.edit().putBoolean("adult_scenes", v).apply(); _adult.value = v }

    /** Read each story with the AI model as soon as it is analysed. */
    private val _aiReadAuto = MutableStateFlow(sp.getBoolean("ai_read_auto", false))
    val aiReadAuto: StateFlow<Boolean> = _aiReadAuto.asStateFlow()
    fun setAiReadAuto(v: Boolean) { sp.edit().putBoolean("ai_read_auto", v).apply(); _aiReadAuto.value = v }

    /** Read stories one part after another, each with the notes of all before it, instead of many parts at once. */
    private val _readOneByOne = MutableStateFlow(sp.getBoolean("read_one_by_one", false))
    val readOneByOne: StateFlow<Boolean> = _readOneByOne.asStateFlow()
    fun setReadOneByOne(v: Boolean) { sp.edit().putBoolean("read_one_by_one", v).apply(); _readOneByOne.value = v }

    /** The models that read stories, best first ("OPENROUTER vendor/model" per line); "" = the built-in free ones. */
    private val _readerModels = MutableStateFlow(sp.getString("reader_models", "") ?: "")
    val readerModels: StateFlow<String> = _readerModels.asStateFlow()
    fun setReaderModels(v: String) { sp.edit().putString("reader_models", v).apply(); _readerModels.value = v }

    init {
        // a quick service connected while an own list of reading models is in use joins that list once, on top
        val fp = com.storyanalyser.data.ai.AiProvider.FREEPI
        fun join(c: com.storyanalyser.data.ai.AiConfig) {
            val own = com.storyanalyser.data.reading.ModelPool.parse(_readerModels.value)
            if (sp.getBoolean("freepi_joined", false) || c.endpoints.none { it.provider == fp && it.keys.isNotEmpty() }) return
            sp.edit().putBoolean("freepi_joined", true).apply()
            if (own.isNotEmpty() && own.none { it.first == fp }) setReaderModels(com.storyanalyser.data.reading.ModelPool.format(com.storyanalyser.data.reading.ModelPool.DEFAULTS.filter { it.first == fp } + own))
        }
        join(_ai.value); onAi = ::join
    }

    /** How the gallery is shown: list or grid, with or without file names. */
    var galleryList: Boolean
        get() = sp.getBoolean("gallery_list", false)
        set(v) { sp.edit().putBoolean("gallery_list", v).apply() }
    var galleryNames: Boolean
        get() = sp.getBoolean("gallery_names", false)
        set(v) { sp.edit().putBoolean("gallery_names", v).apply() }

    /**
     * Ren'Py translation read from the game's tl/<language>/ folder instead of its original lines:
     * "english" (the default) takes any English translation the game ships; "" reads the original.
     */
    private val _renpyLanguage = MutableStateFlow(sp.getString("renpy_language", "english") ?: "english")
    val renpyLanguage: StateFlow<String> = _renpyLanguage.asStateFlow()
    fun setRenpyLanguage(v: String) { sp.edit().putString("renpy_language", v.trim()).apply(); _renpyLanguage.value = v.trim() }

    /** Opening books (EPUB, PDF, text) as stories. Off by default. */
    private val _books = MutableStateFlow(sp.getBoolean("book_support", false))
    val books: StateFlow<Boolean> = _books.asStateFlow()
    fun setBooks(v: Boolean) { sp.edit().putBoolean("book_support", v).apply(); _books.value = v }

    /** Let the AI re-check the speakers the book reader was unsure of. Off by default. */
    private val _bookAi = MutableStateFlow(sp.getBoolean("book_ai_speakers", false))
    val bookAi: StateFlow<Boolean> = _bookAi.asStateFlow()
    fun setBookAi(v: Boolean) { sp.edit().putBoolean("book_ai_speakers", v).apply(); _bookAi.value = v }

    private val _current = MutableStateFlow(sp.getLong("current_game", -1L).takeIf { it > 0 })
    val currentGame: StateFlow<Long?> = _current.asStateFlow()
    fun setCurrentGame(id: Long?) { sp.edit().putLong("current_game", id ?: -1L).apply(); _current.value = id }

    /** The "N without pictures · Find faces" chip was closed for this game. */
    fun facesChipDismissed(gameId: Long): Boolean = sp.getBoolean("faces_chip_$gameId", false)
    fun dismissFacesChip(gameId: Long) { sp.edit().putBoolean("faces_chip_$gameId", true).apply() }

    var treeHintShown: Boolean
        get() = sp.getBoolean("tree_hint", false)
        set(v) { sp.edit().putBoolean("tree_hint", v).apply() }

    var treeLayout: String
        get() = sp.getString("tree_layout", "radial") ?: "radial"
        set(v) { sp.edit().putString("tree_layout", v).apply() }

    /** The reader's choices for a game, so a play-through survives restarts. */
    fun selections(gameId: Long): Selections {
        val raw = sp.getString("sel_$gameId", null) ?: return Selections()
        return runCatching {
            val o = JSONObject(raw)
            fun map(k: String): Map<Long, Int> = o.optJSONObject(k)?.let { m -> m.keys().asSequence().associate { it.toLong() to m.getInt(it) } } ?: emptyMap()
            Selections(map("c"), map("t"))
        }.getOrDefault(Selections())
    }

    fun saveSelections(gameId: Long, s: Selections) {
        val o = JSONObject()
        o.put("c", JSONObject(s.choices.mapKeys { it.key.toString() }))
        o.put("t", JSONObject(s.tabs.mapKeys { it.key.toString() }))
        sp.edit().putString("sel_$gameId", o.toString()).apply()
    }

    fun forgetGame(gameId: Long) {
        sp.edit().remove("sel_$gameId").apply()
        if (_current.value == gameId) setCurrentGame(null)
    }
}
