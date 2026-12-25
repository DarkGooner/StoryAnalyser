package com.storyanalyser.parser.renpy

import com.storyanalyser.parser.renpy.screen.*
import org.junit.Assert.*
import org.junit.Test

class ScreenStageTest {
    private val src = """
        init python:
            gui.init(1000, 500)
            def boom():
                pass
        define gui.text_size = 20
        define gui.text_color = "#fff"
        default titles = ["Hello", "People"]
        default people = [
            {"title": "Mia", "fields": [("I'm ", "mia_name"), ("Tom is my ", "mia_tom")]},
            {"title": "Tom", "fields": [("I'm ", "tom_name"), ("Mia is my ", "tom_mia")]},
        ]
        default mia_name = "Mia"
        default mia_tom = "Tenant"
        default tom_name = "Tom"
        default tom_mia = "Landlady"
        style big is default:
            size 40
        style side_text is big:
            color "#f00"
        transform right_in(x=1):
            alpha 0.0 xoffset 80
            on show:
                linear 0.3 alpha 1.0 xoffset 0
        screen setup():
            default page = 1
            default who = 1
            default active = None
            add Solid("#102030")
            add "bg/room.png" at right_in
            vbox:
                xpos 100 ypos 50
                spacing 10
                text "[titles[page - 1]]" style "side_text"
                if page == 2:
                    hbox:
                        spacing 5
                        for i, p in enumerate(people, start=1):
                            textbutton "[p['title']!u]" action SetScreenVariable("who", i)
                    for i, p in enumerate(people, start=1):
                        showif who == i:
                            vbox:
                                for label, var in p["fields"]:
                                    hbox:
                                        text "[label]"
                                        if active == var:
                                            input value VariableInputValue(var) length 20
                                        else:
                                            textbutton ("{i}%s{/i}" % getattr(store, var)) action SetScreenVariable("active", var)
            textbutton _("Next") action [SetScreenVariable("page", min(len(titles), page + 1)), Function(boom)] align (1.0, 1.0)
            text boom() + "x"
        screen ask():
            default typed = ""
            frame:
                align (0.5, 0.5)
                padding (10, 20)
                has vbox
                text "Name?"
                input value ScreenVariableInputValue("typed")
                textbutton "OK" action [SetVariable("persistent.mc_name", typed), Return()]
            textbutton "Aunt" action SetVariable("tom_mia", "Aunt")
    """.trimIndent()
    private val book = ScreenBook.Builder().apply { source(src) }.build { null }
    private val sizer = TextSizer { t, p, _ -> t.replace(Regex("\\{[^}]*\\}"), "").length * 10.0 to ((p["size"] as? Number)?.toDouble() ?: 22.0) }
    private fun stage(words: Map<String, String> = emptyMap()) = ScreenStage(book, words) { n -> if (n == "bg/room.png") StagePicture("game/bg/room.png", 1000, 500) else null }

    @Test fun findsTheFieldsBehindContinueAndTabs() {
        val p = stage().pages("setup")
        assertEquals(listOf(listOf("I'm " to "mia_name", "Tom is my " to "mia_tom"), listOf("I'm " to "tom_name", "Mia is my " to "tom_mia")), p.map { x -> x.fields.map { it.label to it.name } })
        assertEquals(2L, p[0].state.screen["page"])
    }

    @Test fun placesThingsLikeTheGame() {
        val s = stage(mapOf("mia_tom" to "Uncle")); val p = s.pages("setup")[0]
        val at = s.place(s.show("setup", p.state)!!.first, sizer)
        assertEquals(1000 to 500, book.width to book.height)
        assertEquals(0xFF102030, at[0].solid); assertEquals("game/bg/room.png", at[1].picture!!.path)
        assertEquals(1.0, at[1].alpha, 0.0); assertEquals(0.0, at[1].x, 0.0) // where the transition ends
        val title = at.first { it.text == "People" }
        assertEquals(listOf(100.0, 50.0, 40.0, "#f00"), listOf(title.x, title.y, title.h, title.el.p["color"])) // the style and its parent
        assertEquals(100.0, at.first { it.text == "MIA" }.x, 0.0); assertEquals(135.0, at.first { it.text == "TOM" }.x, 0.0)
        assertTrue(at.any { it.text == "{i}Uncle{/i}" }) // the player's own word
        val next = at.last { it.text == "Next" }; assertEquals(960.0 to 480.0, next.x to next.y)
        assertTrue(at.none { it.text?.endsWith("x") == true }) // what only the game can work out is left out
        assertNotNull(at.first { it.field?.name == "mia_tom" })
    }

    @Test fun buttonsAndOtherWaysToAsk() {
        val s = stage(); val (el, st) = s.show("ask")!!
        fun all(e: El): List<El> = listOf(e) + e.kids.flatMap(::all)
        assertEquals(listOf("mc_name"), all(el).mapNotNull { it.field?.name }) // what is typed goes into it on OK
        val aunt = all(el).first { b -> b.kids.any { it.text == "Aunt" } }
        assertEquals("Aunt", s.press(aunt.acts, st)!!.store["tom_mia"])
        assertNull(s.press(listOf(Act("Return", emptyList())), st))
        assertTrue(s.pages("ask")[0].fields.any { it.name == "tom_mia" })
    }

    /** The words are only shown, and "Edit" opens another screen to type them on. */
    @Test fun anOverviewWithEditButtons() {
        val b = ScreenBook.Builder().apply { source("""
            default emma = "Emma"
            default emma_rel = "Landlady"
            default edit = 0
            default money = 5
            screen overview:
                add "dim.png"
                hbox:
                    vbox:
                        text "I call her {color=f0f}[emma]{/color}"
                        text "She is [emma]'s and my {color=f0f}[emma_rel]{/color}, [money]"
                    vbox:
                        xpos 100
                        textbutton "Edit":
                            keysym('K_RETURN', 'K_KP_ENTER')
                            action Hide ("overview"), SetVariable ("edit", 1), Show ("typing")
                        textbutton "Edit" action Hide ("overview"), SetVariable ("edit", 2), Show ("typing")
                textbutton "Confirm" action Hide ("overview")
            screen typing():
                if edit == 1:
                    input value VariableInputValue("emma")
                if edit == 2:
                    input value VariableInputValue("emma_rel")
                textbutton "Accept" action Hide("typing"), SetVariable("edit", 0), Show("overview")
            label start:
                scene door open with dissolve
                "Hello."
                show screen overview
                pause
        """.trimIndent()) }.build { null }
        val s = ScreenStage(b, mapOf("emma" to "Em")) { null }
        val p = s.pages("overview").single()
        assertEquals(listOf("I call her {color=f0f}" to "emma", "She is Em's and my {color=f0f}" to "emma_rel"), p.fields.map { it.label to it.name })
        val (el, st) = s.show("overview")!!
        val at = s.place(el, sizer); val edits = at.filter { it.text == null && it.acts.isNotEmpty() }
        assertEquals(listOf(listOf("emma"), listOf("emma_rel"), emptyList()), edits.map { s.opens("overview", it.acts, st) })
        val left = at.filter { it.text?.startsWith("I call") == true || it.text?.startsWith("She is") == true }.maxOf { it.x + it.w }
        assertEquals(left + 100, edits[0].x, 0.0) // `xpos` moves a column inside its row
        assertEquals("typing", s.next("overview", edits[1].acts, st)!!.first)
        assertEquals("door open", b.uses["overview"]!!.image)
        assertEquals("Landlady", s.text("emma_rel"))
    }

    @Test fun expressions() {
        val sc = Scope { n -> mapOf("a" to 3L, "l" to listOf(1L, 2L, 3L), "t" to "Mia").getOrElse(n) { throw Unknown(n) } }
        fun e(x: String) = PyEval.eval(x, sc)
        assertEquals(7L, e("1 + 2 * a")); assertEquals(true, e("0 < a <= 3 and not a == 2")); assertEquals("x" , e("'x' if 2 in l else 'y'"))
        assertEquals("Mia is 03", e("'%s is %02d' % (t, a)")); assertEquals("MIA!", e("t.upper() + '!'")); assertEquals(listOf(2L, 6L), e("[x * 2 for x in l if x != 2]"))
        assertEquals("Mia 3", e("f'{t} {a}'")); assertEquals(3L, e("l[-1]")); assertEquals(1.5, e("a / 2")); assertEquals("#fff", e("{'c': '#fff'}['c']"))
        for (bad in listOf("nope", "__import__('os')", "a.b", "open('x')", "l[9]", "(", "a +", "1 // 0", "lambda: 1", "'a' * a * 'b'", "t.format_map(a)")) assertThrows(bad, Unknown::class.java) { e(bad) }
    }
}
