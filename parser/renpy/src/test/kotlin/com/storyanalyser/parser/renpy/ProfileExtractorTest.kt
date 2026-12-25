package com.storyanalyser.parser.renpy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileExtractorTest {
    @Test
    fun positionalCodexCallWithPatchGuards() {
        val src = """
if game.is_special:
    codex_agust = add_codex_entry(
        Codex,
        __("Characters"),
        __("Agust Valenmann de Lonval"),
        [
            __("Agust, wealthy CEO of the company VLCo, father to [p_name], Lilly and Eva.")
        ],
        "images/codex/Agust.webp"
    )
else:
    codex_agust = add_codex_entry(Codex, __("Characters"), __("Agust Valenmann de Lonval"), [__("Agust, wealthy CEO of the company VLCo, father to [p_name].")], "images/codex/Agust.webp")
codex_ship = add_codex_entry(Codex, __("Ships"), __("TGN Ypotryll"), [__("The battle cruiser Ypotryll belongs to one of the larger class of ships.")])
update_codex_entry(codex_agust, None, [__("Your father has been a secret member of the Council for an unknown period of time.")])
""".trimIndent()
        val e = ProfileExtractor.scan(src, 1)
        assertEquals(4, e.size)
        assertEquals("Agust Valenmann de Lonval", e[0].name)
        assertEquals("Characters", e[0].category)
        assertEquals("images/codex/Agust.webp", e[0].image)
        assertEquals("codex_agust", e[0].assignedTo)
        assertEquals("game.is_special", e[0].guard)
        assertEquals("not (game.is_special)", e[1].guard)
        assertEquals("Ships", e[2].category)
        assertNull(e[3].name)
        assertEquals("codex_agust", e[3].targetVar)
        assertTrue(e[3].texts.single().startsWith("Your father"))
    }

    @Test
    fun keywordFrameworksDictsAndBioObjects() {
        val enc = ProfileExtractor.scan("""lisa_entry = EncEntry(parent=enc, name="Lisa", subject="People", text=["Lisa lives next door and is your best friend since kindergarten."], image="images/lisa.png")""", 1)
        assertEquals("Lisa", enc.single().name); assertEquals("People", enc.single().category); assertEquals("lisa_entry", enc.single().assignedTo)
        val dict = ProfileExtractor.scan("""contacts.append({"name": "Mia", "bio": "Your older stepsister who studies law in the city."})""", 1)
        assertEquals("Mia", dict.single().name)
        val bio = ProfileExtractor.scan("""lisa_info = Bio("Lisa", "Your stepsister. She studies law and works nights.")""", 1)
        assertEquals("Lisa", bio.single().name)
        // not profiles: dialogue-ish calls, notifications, short strings only
        assertTrue(ProfileExtractor.scan("""renpy.notify(_("You have unlocked a new scene in the gallery, go look."))""", 1).isEmpty())
        assertTrue(ProfileExtractor.scan("""e = Character("Eileen", color="#c8ffc8")""", 1).isEmpty())
        assertTrue(ProfileExtractor.scan("""x = foo(1, 2) + bar("a", "b")""", 1).isEmpty())
    }
}
