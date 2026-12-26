package com.bleural.croissant.ask

import com.bleural.croissant.net.ModelSlot
import com.bleural.croissant.net.ServerModels
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * A model for each job under one name, switched together: [picks] the model of each slot, by its
 * `provider:model` id. A slot missing takes the server's default, but on private ([isPrivate]),
 * which has no picks of its own and runs only what the server's machine runs.
 */
data class Profile(val name: String, val picks: Map<ModelSlot, String> = emptyMap()) {
    val isPrivate: Boolean get() = name == Profiles.PRIVATE
    val builtIn: Boolean get() = Profiles.BUILT_IN.any { it.name == name }

    /** The first of its providers that is nothing without a key and has none by [hasKey]; null when it can run. */
    fun keyNeeded(hasKey: (String) -> Boolean): String? = ModelSlot.entries.mapNotNull { picks[it]?.substringBefore(':') }
        .firstOrNull { Providers.PRESETS[it]?.needsKey == true && !hasKey(it) }
}

/** The user's [own] profiles beside the built-in ones, and the name of the one in use. */
data class Profiles(val own: List<Profile> = emptyList(), val activeName: String = PRIVATE) {
    val all: List<Profile> get() = BUILT_IN + own
    val active: Profile get() = get(activeName) ?: BUILT_IN.first()

    /** Names are told apart whatever their case. */
    operator fun get(name: String): Profile? = all.firstOrNull { it.name.equals(name, ignoreCase = true) }

    companion object {
        const val PRIVATE = "private"
        const val GEMINI = "gemini"
        const val NAME_MAX = 24

        // Google's cheapest current models that do each job (models.dev, 2026-12-23).
        private const val GEMINI_WORDS = "gemini:gemini-3.5-flash-lite"
        private const val GEMINI_PICTURES = "gemini:gemini-3.1-flash-lite-image"

        /** The profiles every C1 has, never changed or deleted; private first, what a new C1 runs. */
        val BUILT_IN: List<Profile> = listOf(
            Profile(PRIVATE),
            Profile(GEMINI, mapOf(
                ModelSlot.Chat to GEMINI_WORDS,
                ModelSlot.Stt to GEMINI_WORDS,
                ModelSlot.TextToImage to GEMINI_PICTURES,
                ModelSlot.ImageToImage to GEMINI_PICTURES,
            )),
        )

        /** Why [name] (trimmed) cannot name a profile, whatever the others are called; null when it can. */
        fun badName(name: String): String? = when {
            name.isEmpty() -> "a profile needs a name"
            name.length > NAME_MAX -> "a name is up to $NAME_MAX characters"
            '\n' in name || '\r' in name -> "a name is one line"
            else -> null
        }

        /**
         * What private runs besides chat: the server's default for each slot while that is a model
         * on its own machine. Asked for by its id, it stays there whatever the server's default becomes.
         */
        fun onServer(models: ServerModels): Map<ModelSlot, String> = models.slots.filterKeys { it != ModelSlot.Chat }
            .mapNotNull { (slot, l) -> l.entries.firstOrNull { it.id == l.default && it.local }?.let { slot to it.id } }.toMap()

        /** Whether [e], a chat model, runs on a machine of one's own: not a hosted provider, nor Ollama's own cloud (`...-cloud`). */
        fun selfHosted(e: Entry): Boolean =
            (e.provider.kind == Kind.Ollama || e.provider.mac) && !e.model.endsWith("-cloud") && !e.model.endsWith(":cloud")
    }
}

/**
 * The profiles on this device: profiles.json in the device-protected files, so a hold before the
 * first unlock has them, rewritten whole on every change. With no file yet, [carried] (the models
 * picked before there were profiles) becomes one of the user's own, [CARRIED], in use. A file that
 * cannot be read, or that names a profile in use it does not have, leaves the C1 on private, the
 * one that sends nothing out, and [log] says why. A change that cannot be written is not made (the
 * reason comes back).
 */
class ProfilesStore(private val file: File, carried: Map<ModelSlot, String>, private val log: (String) -> Unit) {

    var profiles: Profiles = Profiles()
        private set

    /** Whether they are on disk: what [carried] came from can go. */
    val stored: Boolean get() = file.exists()

    init {
        if (file.exists()) load()
        else if (carried.isNotEmpty()) {
            val p = Profiles(listOf(Profile(CARRIED, carried)), CARRIED)
            commit(p)?.let { log("the models picked before profiles: $it"); profiles = p }
        }
    }

    /** Use [name] from the next hold on: null when done, else why not. */
    @Synchronized
    fun use(name: String): String? {
        val p = profiles[name] ?: return "there is no $name"
        return if (p.name == profiles.activeName) null else commit(profiles.copy(activeName = p.name))
    }

    /** A new profile with [picks], in use from now: null when made, else why not. */
    @Synchronized
    fun add(name: String, picks: Map<ModelSlot, String>): String? {
        val n = name.trim()
        refused(n)?.let { return it }
        return commit(Profiles(profiles.own + Profile(n, picks), n))
    }

    @Synchronized
    fun rename(name: String, to: String): String? {
        val p = own(name) ?: return fixed(name)
        val n = to.trim()
        if (n == p.name) return null
        refused(n, except = p.name)?.let { return it }
        return commit(Profiles(profiles.own.map { if (it.name == p.name) it.copy(name = n) else it },
            if (profiles.activeName == p.name) n else profiles.activeName))
    }

    /** [name] gone; private takes over when it was the one in use. */
    @Synchronized
    fun delete(name: String): String? {
        val p = own(name) ?: return fixed(name)
        return commit(Profiles(profiles.own - p, if (profiles.activeName == p.name) Profiles.PRIVATE else profiles.activeName))
    }

    /** [id] for [slot] in the profile in use, one of the user's own: null when kept, else why not. */
    @Synchronized
    fun pick(slot: ModelSlot, id: String): String? {
        val p = own(profiles.activeName) ?: return fixed(profiles.activeName)
        return commit(profiles.copy(own = profiles.own.map { if (it.name == p.name) it.copy(picks = it.picks + (slot to id)) else it }))
    }

    /** [own] put beside what is here, each by its name and winning, and [active] in use: null when kept, else why not. */
    @Synchronized
    fun merge(own: List<Profile>, active: String): String? {
        own.firstNotNullOfOrNull { Profiles.badName(it.name) ?: fixed(it.name).takeIf { _ -> it.builtIn } }?.let { return it }
        val kept = profiles.own.filter { here -> own.none { it.name.equals(here.name, ignoreCase = true) } }
        val merged = Profiles(kept + own)
        return commit(merged.copy(activeName = (merged[active] ?: return "there is no $active").name))
    }

    private fun own(name: String): Profile? = profiles.own.firstOrNull { it.name == name }

    private fun fixed(name: String): String = if (profiles[name]?.builtIn == true) "$name is built in" else "there is no $name"

    private fun refused(name: String, except: String? = null): String? = Profiles.badName(name)
        ?: "there is a $name already".takeIf { profiles[name]?.let { it.name != except } == true }

    private fun load() {
        val o = try {
            JSONObject(file.readText())
        } catch (e: IOException) {
            return log("${file.name} could not be read, on private: ${e.message}")
        } catch (e: JSONException) {
            return log("${file.name} is not JSON, on private: ${e.message}")
        }
        val own = o.optJSONArray("own")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::decode) } }.orEmpty()
            .distinctBy { it.name.lowercase() }
        val read = Profiles(own)
        val active = o.optString("active")
        val p = read[active]
        if (p == null) log("${file.name} uses '$active', a profile it does not have, on private")
        profiles = read.copy(activeName = p?.name ?: Profiles.PRIVATE)
    }

    private fun decode(o: JSONObject): Profile? {
        val name = o.optString("name").trim()
        val bad = Profiles.badName(name) ?: "$name is built in".takeIf { Profile(name.lowercase()).builtIn }
        if (bad != null) { log("${file.name}: a profile left out: $bad"); return null }
        return Profile(name, o.optJSONObject("models")?.let(::picks).orEmpty())
    }

    private fun picks(o: JSONObject): Map<ModelSlot, String> =
        ModelSlot.entries.mapNotNull { s -> o.optString(s.key).takeIf { it.isNotEmpty() }?.let { s to it } }.toMap()

    /** The file first, then the state, so the two never part: null when written, else why not. */
    private fun commit(p: Profiles): String? = try {
        writeAtomically(file, JSONObject().put("active", p.activeName).put("own", encode(p.own)).toString(2))
        profiles = p
        null
    } catch (e: IOException) {
        log("${file.name} could not be saved: ${e.message}")
        "it could not be saved"
    }

    companion object {
        /** What the models picked before there were profiles are called. */
        const val CARRIED = "mine"

        /** [own] as the file and the settings file hold them. */
        fun encode(own: List<Profile>): JSONArray = JSONArray(own.map { p ->
            JSONObject().put("name", p.name).put("models", JSONObject().apply { for ((slot, id) in p.picks) put(slot.key, id) })
        })
    }
}
