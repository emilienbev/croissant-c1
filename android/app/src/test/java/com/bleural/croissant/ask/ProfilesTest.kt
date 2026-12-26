package com.bleural.croissant.ask

import com.bleural.croissant.net.ModelEntry
import com.bleural.croissant.net.ModelList
import com.bleural.croissant.net.ModelSlot
import com.bleural.croissant.net.ServerModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The model profiles (ask/Profiles.kt): the built-in two, the user's own, and what private may run. */
class ProfilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val said = mutableListOf<String>()
    private fun file() = File(tmp.root, "profiles.json")
    private fun store(carried: Map<ModelSlot, String> = emptyMap()) = ProfilesStore(file(), carried) { said += it }

    private val qwen = "ollama:qwen3.5:9b-mlx"
    private val whisper = "local:mlx-large-v3-turbo"
    private val picks = mapOf(ModelSlot.Chat to qwen, ModelSlot.Stt to whisper)

    @Test fun aNewC1IsOnPrivateBesideGemini() {
        val p = store().profiles
        assertEquals(listOf("private", "gemini"), p.all.map { it.name })
        assertTrue(p.active.isPrivate)
        assertTrue(p.active.picks.isEmpty())
        assertEquals(ModelSlot.entries.toSet(), p["gemini"]!!.picks.keys)
        assertTrue(p["gemini"]!!.picks.values.all { it.startsWith("gemini:") })
        assertFalse(file().exists())
    }

    @Test fun modelsPickedBeforeProfilesBecomeMineInUseOnce() {
        val s = store(picks)
        assertEquals(Profile("mine", picks), s.profiles.active)
        assertTrue(s.stored)
        s.use("private")
        // Carried once: what the file says from then on wins.
        assertTrue(store(picks).profiles.active.isPrivate)
        assertEquals(picks, store(picks).profiles["mine"]?.picks)
    }

    @Test fun oneAddedIsInUseAndEverythingIsKept() {
        val s = store()
        assertNull(s.add(" work ", picks))
        assertEquals("work", s.profiles.activeName)
        assertNull(s.pick(ModelSlot.Chat, "groq:llama"))
        assertNull(s.pick(ModelSlot.TextToImage, "openai:gpt-image-1"))
        assertEquals(s.profiles, store().profiles)
        assertEquals(mapOf(ModelSlot.Chat to "groq:llama", ModelSlot.Stt to whisper, ModelSlot.TextToImage to "openai:gpt-image-1"),
            store().profiles.active.picks)
        assertFalse(File(tmp.root, "profiles.json.tmp").exists())
    }

    @Test fun theBuiltInOnesNeverChange() {
        val s = store()
        for (name in listOf("private", "gemini")) {
            s.use(name)
            assertEquals("$name is built in", s.pick(ModelSlot.Chat, qwen))
            assertEquals("$name is built in", s.rename(name, "other"))
            assertEquals("$name is built in", s.delete(name))
        }
        assertEquals(Profiles.BUILT_IN, s.profiles.all)
    }

    @Test fun aNameIsRefusedEmptyLongOrTakenInAnyCase() {
        val s = store()
        s.add("work", picks)
        for (bad in listOf("", "  ", "x".repeat(25), "a\nb", "Private", "GEMINI", "WORK")) assertNotNull("'$bad'", s.add(bad, picks))
        assertNotNull(s.rename("work", "Gemini"))
        assertEquals(1, s.profiles.own.size)
        // Its own name in another case is no clash.
        assertNull(s.rename("work", "Work"))
        assertEquals("Work", s.profiles.activeName)
    }

    @Test fun deletingTheOneInUseGoesToPrivateAnotherLeavesIt() {
        val s = store()
        s.add("a", picks)
        s.add("b", picks)
        assertNull(s.delete("a"))
        assertEquals("b", s.profiles.activeName)
        assertNull(s.delete("b"))
        assertTrue(s.profiles.active.isPrivate)
        assertEquals("there is no b", s.use("b"))
    }

    @Test fun aFileThatCannotBeReadLeavesPrivateAndSaysSo() {
        file().writeText("{not json")
        assertTrue(store(picks).profiles.active.isPrivate)
        file().writeText("""{"active": "gone", "own": [{"name": "Gemini", "models": {}}, {"name": "ok", "models": {"chat": "$qwen"}}]}""")
        val p = store().profiles
        assertTrue(p.active.isPrivate)
        assertEquals(listOf("ok"), p.own.map { it.name })
        assertEquals(3, said.size)
    }

    @Test fun aChangeThatCannotBeWrittenIsNotMade() {
        val s = store()
        File(tmp.root, "profiles.json.tmp").mkdirs()
        assertEquals("it could not be saved", s.use("gemini"))
        assertTrue(s.profiles.active.isPrivate)
        // The picks from before still serve, and are carried again at the next start.
        val c = store(picks)
        assertEquals(picks, c.profiles.active.picks)
        assertFalse(c.stored)
    }

    @Test fun mergedTheGivenOnesWinAndTheOthersStay() {
        val s = store()
        s.add("Work", picks)
        s.add("home", picks)
        val theirs = mapOf(ModelSlot.Chat to "groq:llama")
        assertNull(s.merge(listOf(Profile("work", theirs)), "gemini"))
        assertEquals(setOf("home", "work"), s.profiles.own.map { it.name }.toSet())
        assertEquals(theirs, s.profiles["work"]?.picks)
        assertEquals("gemini", s.profiles.activeName)
        val before = s.profiles
        assertNotNull(s.merge(emptyList(), "nobody"))
        assertNotNull(s.merge(listOf(Profile("private", theirs)), "private"))
        assertEquals(before, s.profiles)
    }

    @Test fun aProfileSaysWhichKeyItIsMissing() {
        val none = { _: String -> false }
        assertNull(Profiles().active.keyNeeded(none))
        assertNull(Profile("own", picks + (ModelSlot.TextToImage to "mybox:flux")).keyNeeded(none))
        assertEquals("gemini", Profiles()["gemini"]!!.keyNeeded(none))
        assertNull(Profiles()["gemini"]!!.keyNeeded { it == "gemini" })
        val two = Profile("two", mapOf(ModelSlot.Chat to "groq:llama", ModelSlot.Stt to "gemini:x"))
        assertEquals("gemini", two.keyNeeded { it == "groq" })
    }

    @Test fun privateTakesOnlyWhatTheServersMachineRuns() {
        fun e(id: String, local: Boolean) = ModelEntry(id, id, "", local)
        val all = ServerModels(mapOf(
            ModelSlot.Chat to ModelList(qwen, listOf(e(qwen, true))),
            ModelSlot.Stt to ModelList("gemini:gemini-3.5-flash-lite", listOf(e(whisper, true), e("gemini:gemini-3.5-flash-lite", false))),
            ModelSlot.TextToImage to ModelList("local:z-image", listOf(e("local:z-image", true))),
            ModelSlot.ImageToImage to ModelList(null, emptyList()),
        ))
        assertEquals(mapOf(ModelSlot.TextToImage to "local:z-image"), Profiles.onServer(all))
    }

    @Test fun aChatModelIsOnesOwnUnlessHostedOrInOllamasCloud() {
        fun hosted(id: String, model: String) = Profiles.selfHosted(Providers.entry(Providers.resolve(id, ProviderSpec(), "100.100.100.7"), model))
        assertTrue(hosted("ollama", "qwen3.5:9b-mlx"))
        assertTrue(hosted("lmstudio", "qwen"))
        assertFalse(hosted("ollama", "gpt-oss:120b-cloud"))
        assertFalse(hosted("ollama", "kimi-k3:cloud"))
        assertFalse(hosted("gemini", "gemini-3.5-flash-lite"))
    }
}
