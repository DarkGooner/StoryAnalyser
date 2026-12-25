package com.storyanalyser.data.ai

import org.json.JSONArray
import org.json.JSONObject

/** Services that speak the OpenAI chat-completions API, with their usual addresses. */
enum class AiProvider(val label: String, val defaultUrl: String, val needsKey: Boolean, val hint: String) {
    LM_STUDIO("LM Studio", "http://192.168.1.10:1234/v1", false,
        "On your computer: LM Studio › Developer › start the server and turn on \"Serve on Local Network\". Use the computer's Wi-Fi address (shown there), port 1234."),
    OLLAMA("Ollama", "http://192.168.1.10:11434/v1", false,
        "Start Ollama with OLLAMA_HOST=0.0.0.0 so the phone can reach it, then use the computer's Wi-Fi address, port 11434."),
    GROQ("Groq", "https://api.groq.com/openai/v1", true, "Create a key at console.groq.com › API Keys."),
    OPENAI("OpenAI", "https://api.openai.com/v1", true, "Create a key at platform.openai.com › API keys."),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", true, "Create a key at openrouter.ai › Keys. Model names look like vendor/model."),
    NVIDIA_NIM("NVIDIA NIM", "https://integrate.api.nvidia.com/v1", true, "Free: sign in at build.nvidia.com, verify your phone, then API Keys › Generate (starts with nvapi-). About 40 requests a minute. Use \"Fastest first\" to find quick models."),
    FREEPI("Freepi", "https://inference.freepi.ai/v1", true, "Free and quick: create an API key at freepi.ai (sign in with GitHub). What you send is stored, used for training and may be sold, so nothing private."),
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", true, "Create a key at aistudio.google.com › Get API key."),
    DEEPSEEK_WEB("DeepSeek Web", DeepSeek.PC, false, "Connect the desktop browser bridge. Selected story text goes to DeepSeek. Each request opens a new chat."),
    CUSTOM("Other (OpenAI-compatible)", "http://", false, "Any server with /v1/chat/completions: vLLM, llama.cpp server, KoboldCpp, Jan, LocalAI, Together, Mistral, DeepSeek…");

    /** What several keys of this service are good for. */
    val keysHint: String get() = when (this) {
        OPENROUTER -> "OpenRouter counts all keys and accounts together: more keys don't add requests, they only step in when one stops working."
        GROQ, OPENAI -> "$label counts per organisation: keys of the same one share its limit."
        GEMINI -> "Google counts per project: keys of the same project share its limit."
        else -> "Keys of one account usually share its limit."
    }
}

data class AiEndpoint(
    val id: String,
    val provider: AiProvider,
    val name: String,
    val baseUrl: String,
    val apiKey: String = "",
    val model: String = "",
    /** "auto" (retry without long reasoning if it runs out of room), "off", "low" or "full". */
    val reasoning: String = "auto",
    /** Measured time to a short answer per model, in ms (-1: unavailable). */
    val speeds: Map<String, Long> = emptyMap(),
    /** Further keys of the same service; requests are spread over all of them ([KeyRing]). */
    val moreKeys: List<String> = emptyList(),
) {
    val deepSeekWeb get() = provider == AiProvider.DEEPSEEK_WEB
    val configured get() = baseUrl.isNotBlank() && model.isNotBlank() && (!deepSeekWeb ||
        (model == DeepSeek.MODEL && baseUrl == DeepSeek.PC && moreKeys.isEmpty() && DeepSeek.keyPattern.matches(apiKey)))
    val keys: List<String> get() = (listOf(apiKey) + moreKeys).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    fun withKeys(k: List<String>) = copy(apiKey = k.firstOrNull().orEmpty(), moreKeys = k.drop(1))
    /** This connection once for each key, or as it is without any. */
    fun perKey(): List<AiEndpoint> = keys.ifEmpty { listOf("") }.map { copy(apiKey = it, moreKeys = emptyList()) }

    /** A connection to a service the app knows, added by its address under "Other", is treated as that service; its address is completed. */
    fun known(): AiEndpoint {
        // An old embedded login cannot be carried over to a desktop bridge.
        if (deepSeekWeb) return copy(baseUrl = DeepSeek.PC, model = DeepSeek.MODEL, moreKeys = emptyList(),
            name = if (name == "DeepSeek on phone") "DeepSeek Web" else name,
            apiKey = if (baseUrl == DeepSeek.PC) apiKey else "")
        val host = runCatching { java.net.URI(baseUrl.trim()).host }.getOrNull().orEmpty().lowercase()
        if (host != "freepi.ai" && !host.endsWith(".freepi.ai")) return this
        return copy(provider = AiProvider.FREEPI, baseUrl = AiProvider.FREEPI.defaultUrl)
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("provider", provider.name).put("name", name).put("url", baseUrl).put("key", apiKey).put("model", model)
        .put("reasoning", reasoning).put("speeds", JSONObject().apply { speeds.forEach { (k, v) -> put(k, v) } }).put("moreKeys", JSONArray(moreKeys))

    companion object {
        fun fromJson(o: JSONObject) = read(o).known()

        private fun read(o: JSONObject) = AiEndpoint(
            o.getString("id"), runCatching { AiProvider.valueOf(o.getString("provider")) }.getOrDefault(AiProvider.CUSTOM),
            o.optString("name"), o.optString("url"), o.optString("key"), o.optString("model"),
            o.optString("reasoning", "auto").ifEmpty { "auto" },
            o.optJSONObject("speeds")?.let { sp -> sp.keys().asSequence().associateWith { sp.optLong(it, -1) } }.orEmpty(),
            o.optJSONArray("moreKeys")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
        )
    }
}

/**
 * AI settings. [enabled] off hides every AI feature in the app; nothing is sent anywhere unless it
 * is on and an endpoint is chosen.
 */
data class AiConfig(
    val enabled: Boolean = false,
    val endpoints: List<AiEndpoint> = emptyList(),
    val activeId: String? = null,
    val temperature: Float = 0.6f,
    /** Rough size of the game context sent with a question, in characters (≈ 4 per token). */
    val contextChars: Int = 24_000,
    /** Longest answer the model may write, in tokens (thinking models spend part of it thinking). */
    val maxTokens: Int = DEFAULT_MAX_TOKENS,
    /** The user's own system prompt ({game}, {engine} filled in); null = the built-in one. */
    val systemPrompt: String? = null,
) {
    val active: AiEndpoint? get() = endpoints.firstOrNull { it.id == activeId } ?: endpoints.firstOrNull()
    val ready: Boolean get() = enabled && active?.configured == true

    fun toJson(): String = JSONObject()
        .put("enabled", enabled).put("active", activeId).put("temperature", temperature.toDouble()).put("context", contextChars).put("maxTokens", maxTokens).put("systemPrompt", systemPrompt ?: JSONObject.NULL)
        .put("endpoints", JSONArray().apply { endpoints.forEach { put(it.toJson()) } }).toString()

    companion object {
        const val DEFAULT_MAX_TOKENS = 8192
        const val MIN_TOKENS = 256
        const val MAX_TOKENS = 131_072

        fun fromJson(s: String?): AiConfig = runCatching {
            val o = JSONObject(s!!)
            val eps = o.optJSONArray("endpoints")?.let { a -> (0 until a.length()).map { AiEndpoint.fromJson(a.getJSONObject(it)) } }.orEmpty()
            AiConfig(
                o.optBoolean("enabled"), eps, o.optString("active").ifEmpty { null }, o.optDouble("temperature", 0.6).toFloat(), o.optInt("context", 24_000),
                o.optInt("maxTokens", DEFAULT_MAX_TOKENS).coerceIn(MIN_TOKENS, MAX_TOKENS),
                if (o.isNull("systemPrompt")) null else o.optString("systemPrompt").ifBlank { null },
            )
        }.getOrDefault(AiConfig())
    }
}
