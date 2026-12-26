package com.bleural.croissant.ui.beam

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.bleural.croissant.Core
import com.bleural.croissant.ask.Providers
import com.bleural.croissant.audio.Cues
import com.bleural.croissant.audio.Sound
import com.bleural.croissant.net.ModelSlot
import com.bleural.croissant.ui.Feature
import com.bleural.croissant.ui.Glyphs
import com.bleural.croissant.ui.NavState
import com.bleural.croissant.ui.Screen
import com.bleural.croissant.ui.keepInView

/*
 * Settings > ask > profile (2026-12-26): the model profiles (ask/Profiles.kt), a model for each job
 * switched together, in the Settings hue.
 */

private val S: Ramp get() = rampOf(Feature.Settings)

/**
 * Profiles: a row each, private and gemini first, the one in use ticked, then new profile; 24
 * under, what the one in use runs, a row a job. A tap on a profile uses it from the next hold on;
 * one whose provider has no key yet opens that key's page, and is used once the key works. The
 * built-in ones' models only say what they are; on one of the user's own a tap opens the picker,
 * and 24 under are rename and delete (asked first). A model its provider no longer lists is in
 * danger, as is none on private, where the server runs none of its own for the job.
 */
@Composable
internal fun ProfilesPage(core: Core, nav: NavState) {
    val r = S
    LaunchedEffect(Unit) {
        core.refreshModels()
        core.refreshListings()
    }
    val all = core.profiles.all
    val active = core.profiles.active
    val own = !active.builtIn
    val n = all.size
    val models = n + 1
    val acts = if (own) listOf("rename", "delete") else emptyList()
    // Lazy item 0 is the 8 px over the rows, so row i is item i + 1; a group's first row starts with its gap.
    val rows = rememberRows(models + SLOTS.size + acts.size, nav::pop, itemOf = { it + 1 }, topOf = { if (it == 0) 0 else it + 1 })
    LaunchedEffect(active.name) {
        rows.focus = all.indexOfFirst { it.name == active.name }
        rows.list.keepInView(rows.focus + 1, top = rows.focus + 1)
    }
    var deleting by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        PageTop("profiles", r) {
            ShelfList(rows, r) {
                item { Spacer(Modifier.height(8.px)) }
                items(n, key = { "profile " + all[it].name }) { i ->
                    val p = all[i]
                    ShelfRow(p.name, r, focused = rows.focus == i, mark = if (p.name == active.name) Glyphs.Check else null, onClick = {
                        rows.focus = i
                        val key = core.keyNeeded(p.name)
                        when {
                            key != null -> nav.push(Screen.ProviderKey(key, profile = p.name))
                            p.name != active.name -> Cues.play(if (core.useProfile(p.name) == null) Sound.Commit else Sound.JoinFailed)
                        }
                    })
                }
                item(key = "new") {
                    ShelfRow("new profile", r, focused = rows.focus == n, glyph = Glyphs.Plus, onClick = { rows.focus = n; nav.push(Screen.ProfileAdd) })
                }
                items(SLOTS.size, key = { SLOTS[it].slot }) { i ->
                    val (slot, word, glyph) = SLOTS[i]
                    val at = models + i
                    val on = own && (slot == ModelSlot.Chat || core.modelList(slot).entries.isNotEmpty())
                    val none = core.modelPicks[slot] == null && active.isPrivate && core.models != null
                    Column {
                        if (i == 0) Spacer(Modifier.height(SETTINGS_GAP))
                        ShelfRow(
                            word, r, focused = rows.focus == at, glyph = glyph, chevron = on,
                            value = if (none) "none" else modelName(core, slot),
                            valueColour = if (none || core.modelGone(slot)) r.danger else null,
                            onClick = { rows.focus = at; if (on) nav.push(Screen.ModelPick(slot)) },
                        )
                    }
                }
                items(acts.size, key = { acts[it] }) { i ->
                    val at = models + SLOTS.size + i
                    val act = acts[i]
                    Column {
                        if (i == 0) Spacer(Modifier.height(SETTINGS_GAP))
                        ShelfRow(act, r, focused = rows.focus == at, chevron = act == "rename", danger = act == "delete", onClick = {
                            rows.focus = at
                            if (act == "rename") nav.push(Screen.ProfileRename(active.name)) else { deleting = true; Cues.play(Sound.SheetIn) }
                        })
                    }
                }
                item { Spacer(Modifier.height(24.px)) }
            }
        }
        if (deleting) Sheet(
            r, listOf(SheetBand("delete", DANGER) {
                deleting = false
                Cues.play(if (core.deleteProfile(active.name) == null) Sound.Destroy else Sound.JoinFailed)
            }),
            onCancel = { deleting = false; Cues.play(Sound.SheetDismiss) },
            question = active.name,
        )
    }
}

/** What [slot] runs as its row says it: the lists' name for it, else its id's, for one not listed now; null with none. */
private fun modelName(core: Core, slot: ModelSlot): String? =
    core.modelFor(slot)?.label ?: core.modelPicks[slot]?.let { Providers.short(it.substringAfter(':')) }

/** New profile: its name, add on the keys; it starts as a copy of the one in use and is used from then on. */
@Composable
internal fun ProfileAddPage(core: Core, nav: NavState) {
    val from = remember { core.profiles.active.name }
    var name by remember { mutableStateOf("") }
    var why by remember { mutableStateOf<String?>(null) }
    fun add() {
        if (name.isBlank()) return
        why = core.addProfile(name)
        if (why == null) nav.pop(Sound.Commit)
    }
    NamePage("new profile", name, { name = it; why = null }, "add", why ?: "starts as a copy of $from", why != null, nav::pop, ::add)
}

/** Rename one of the user's own: done keeps it and steps back to the profiles. */
@Composable
internal fun ProfileRenamePage(name: String, core: Core, nav: NavState) {
    var typed by remember { mutableStateOf(name) }
    var why by remember { mutableStateOf<String?>(null) }
    fun done() {
        why = core.renameProfile(name, typed)
        if (why == null) nav.pop(Sound.Commit)
    }
    NamePage("rename", typed, { typed = it; why = null }, null, why, true, nav::pop, ::done)
}
