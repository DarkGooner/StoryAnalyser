package com.storyanalyser.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdultScenesTest {
    private var seq = 0L
    private fun say(who: String?, text: String, label: String = "day1") =
        SceneRow(++seq, if (who == null) TimelineKind.NARRATION else TimelineKind.SAY, text, who, label)
    private fun scene(img: String) = SceneRow(++seq, TimelineKind.SCENE, img, image = img)
    private fun label(name: String) = SceneRow(++seq, TimelineKind.LABEL, name, label = name)

    @Test fun wordsAndNames() {
        assertTrue(Lewd.isExplicit("Your cock feels so good inside me!"))
        assertFalse(Lewd.isExplicit("Dick, can you pass the salt?")) // a name, not a word
        assertTrue(Lewd.lineWeight("Ahh~ Mmmh!") > 0f)
        assertTrue(Lewd.isSound("*Slurp* *Slurp*"))
        assertFalse(Lewd.isSound("*Kiss*"))
        assertEquals(0f, Lewd.lineWeight("Fuck, I'm late for work again."), 0.2f)
        assertTrue(Lewd.nameWeight("images/ep4/lisa_bj_07.webm") >= 1f)
        assertTrue(Lewd.nameWeight("ep2_h_scene_3.png") >= 1f)
        assertEquals(0f, Lewd.nameWeight("bg_kitchen_day.png"), 0f)
        assertTrue(Lewd.minorCue.containsMatchIn("She's only 16 years old"))
        assertFalse(Lewd.minorCue.containsMatchIn("She's 21 years old"))
        assertTrue(Lewd.isExplicit("Nakadashi, all of it inside"))
        assertTrue(Lewd.nameWeight("cg/lisa_tentacle_03.png") >= 1f)
        assertTrue(Lewd.nameWeight("replay/emma_mindbreak.webm") >= 1f)
    }

    @Test fun findsTheSceneNotTheJoke() {
        val f = AdultSceneFinder()
        val rows = ArrayList<SceneRow>()
        rows += label("day1")
        rows += scene("bg_kitchen")
        rows += say("bob", "Fuck, I'm late. Did you see the game last night?")
        rows += say("mc", "Ha, what a dick move by the referee.")
        repeat(10) { rows += say("mc", "We talked about work for a while, nothing special.") }
        rows += label("lisa_sex_night")
        rows += scene("bg_bedroom")
        rows += say("lisa", "Come here. I've been waiting all day.")
        rows += say("mc", "You look amazing tonight.")
        rows += scene("lisa_sex_01")
        rows += say("lisa", "Ahh~ Your cock is so big!")
        rows += say("mc", "Your pussy is so tight...")
        rows += say("lisa", "Mmmh! Harder! Don't stop!")
        rows += say("mc", "I'm gonna cum!")
        rows += say("lisa", "Cum inside me!")
        rows += say("lisa", "*Pant* *Pant* That was amazing.")
        rows += label("day2")
        rows += scene("bg_kitchen")
        repeat(10) { rows += say("mc", "Breakfast was eggs and toast.") }
        rows.forEach(f::feed)
        val spans = f.spans()
        assertEquals(1, spans.size)
        val sp = spans.single()
        // starts at the label of the scene (with its lead-up), ends before the next day
        assertEquals(rows.first { it.text == "Come here. I've been waiting all day." }.seq, sp.start)
        assertEquals(rows.first { it.text == "*Pant* *Pant* That was amazing." }.seq, sp.end)
        assertTrue("pictures" in sp.signals && "label" in sp.signals)
        assertTrue(sp.certain)
    }

    private val cast = CastInfo(
        names = mapOf("mc" to "Mark", "lisa" to "Lisa", "anna" to "Anna", "tom" to "Tom", "sis" to "Emma"),
        gender = mapOf("mc" to -1, "lisa" to 1, "anna" to 1, "tom" to -1, "sis" to 1),
        protagonist = "mc", family = setOf(setOf("mc", "sis")), partners = setOf("lisa"),
    )

    @Test fun categories() {
        val oral = AdultClassifier.classify(listOf(
            SpanLine("lisa", "Let me suck your cock."), SpanLine("mc", "Your mouth feels amazing."),
            SpanLine("lisa", "Mmmh... *Slurp*"), SpanLine("mc", "I'm gonna cum!"), SpanLine("lisa", "Cum in my mouth!"),
        ), cast)
        assertTrue(AdultCategory.ORAL in oral.categories)
        assertTrue(AdultCategory.COUPLE in oral.categories)
        assertEquals(setOf("lisa", "mc"), oral.participants.toSet())

        val three = AdultClassifier.classify(listOf(
            SpanLine("lisa", "Your cock inside me feels so good!"), SpanLine("anna", "Lick my pussy, Lisa!"),
            SpanLine("mc", "Fuck, you two are so hot."), SpanLine("anna", "Ahh! Mmh!"), SpanLine("lisa", "Ahh~ harder!"),
        ), cast)
        assertTrue(AdultCategory.THREESOME in three.categories)

        val les = AdultClassifier.classify(listOf(
            SpanLine("lisa", "Your pussy tastes so sweet."), SpanLine("anna", "Ahh! Lick my clit!"),
            SpanLine("lisa", "Mmh *Lick*"), SpanLine("anna", "I'm cumming!"),
        ), cast)
        assertTrue(AdultCategory.LESBIAN in les.categories)

        val ntr = AdultClassifier.classify(listOf(
            SpanLine("lisa", "Tom, your cock is so much bigger than his."), SpanLine("tom", "Your pussy is so wet."),
            SpanLine("lisa", "Ahh! Fuck me harder!"), SpanLine("tom", "I'm going to cum inside you."),
        ), cast)
        assertTrue(AdultCategory.CUCKOLD in ntr.categories)
        assertFalse(AdultCategory.CHEATING in ntr.categories)
        assertTrue(AdultCategory.CREAMPIE in ntr.categories)
        assertFalse(AdultCategory.SWINGING in ntr.categories)
        assertTrue("mc" in ntr.participants) // filed under the protagonist even though he is not in the room

        val swing = AdultClassifier.classify(listOf(
            SpanLine("mc", "I want to watch. You have my blessing."),
            SpanLine("lisa", "Tom, come here."),
            SpanLine("tom", "Your wife is incredible."),
            SpanLine("lisa", "Ahh~ don't stop!"),
        ), cast)
        assertTrue(AdultCategory.SWINGING in swing.categories)
        assertFalse(AdultCategory.CHEATING in swing.categories)

        val hidden = AdultClassifier.classify(listOf(
            SpanLine("mc", "Your husband can't know about this."),
            SpanLine("anna", "Then we have to hurry."),
            SpanLine("mc", "Ahh~ harder!"),
        ), cast)
        assertTrue(AdultCategory.CHEATING in hidden.categories)
        assertFalse(AdultCategory.SWINGING in hidden.categories)

        assertEquals("cuckold", AdultCategory.fromModel("NTR")?.key)
        assertEquals("swinging", AdultCategory.fromModel("hotwife")?.key)
        assertEquals("oral", AdultCategory.fromModel("blowjob")?.key)
        assertEquals("ahegao", AdultCategory.fromModel("ahegao")?.key)
        assertEquals("deepthroat", AdultCategory.fromModel("deep throat")?.key)
        assertEquals("bondage", AdultCategory.fromModel("shibari")?.key)
        assertEquals("pegging", AdultCategory.fromModel("strap-on")?.key)
        assertEquals("breeding", AdultCategory.fromModel("breeding")?.key)
        assertEquals("pregnancy", AdultCategory.fromModel("pregnant")?.key)
        assertEquals("gangbang", AdultCategory.fromModel("gang bang")?.key)
        assertEquals("cuckquean", AdultCategory.fromModel("cuckquean")?.key)
        assertEquals("facesit", AdultCategory.fromModel("facesitting")?.key)
        assertEquals("choking", AdultCategory.fromModel("breath play")?.key)

        val fam = AdultClassifier.classify(listOf(
            SpanLine("sis", "Your cock is inside me..."), SpanLine("mc", "Your pussy is so tight, Emma."), SpanLine("sis", "Ahh~"),
        ), cast)
        assertTrue(AdultCategory.INCEST in fam.categories)

        val minor = AdultClassifier.classify(listOf(SpanLine("lisa", "I'm only 15 years old... your cock...")), cast)
        assertTrue(minor.hasMinorCue)

        val tent = AdultClassifier.classify(listOf(
            SpanLine("lisa", "The tentacles are inside me!"), SpanLine("mc", "Your pussy is so wet."), SpanLine("lisa", "Ahh~ harder!"),
        ), cast)
        assertTrue(AdultCategory.TENTACLE in tent.categories)

        val futa = AdultClassifier.classify(listOf(
            SpanLine("anna", "Suck her cock, Lisa."), SpanLine("lisa", "Mmmh, your cock is so hard."), SpanLine("anna", "Ahh~"),
        ), cast)
        assertTrue(AdultCategory.FUTA in futa.categories)

        val dom = AdultClassifier.classify(listOf(
            SpanLine("lisa", "I'm pegging you with the strap-on."), SpanLine("mc", "Ahh, harder!"), SpanLine("lisa", "Sit still."),
        ), cast)
        assertTrue(AdultCategory.FEMDOM in dom.categories)
        assertTrue(AdultCategory.PEGGING in dom.categories)

        val milk = AdultClassifier.classify(listOf(
            SpanLine("lisa", "Milk my tits while you fuck me."), SpanLine("mc", "You're lactating all over me."), SpanLine("lisa", "Ahh~ don't stop!"),
        ), cast)
        assertTrue(AdultCategory.LACTATION in milk.categories)

        val free = AdultClassifier.classify(listOf(
            SpanLine("lisa", "This house is free use. Use me whenever."), SpanLine("mc", "Your pussy feels so good."), SpanLine("lisa", "Ahh~"),
        ), cast)
        assertTrue(AdultCategory.FREEUSE in free.categories)

        val gayCast = cast.copy(gender = cast.gender + ("tom" to -1))
        val gay = AdultClassifier.classify(listOf(
            SpanLine("tom", "Your cock feels so good inside me."), SpanLine("mc", "I'm going to fuck your ass."), SpanLine("tom", "Ahh~ fuck me harder!"),
        ), gayCast)
        assertTrue(AdultCategory.GAY in gay.categories)
        assertTrue(AdultCategory.ANAL in gay.categories)

        val bred = AdultClassifier.classify(listOf(
            SpanLine("lisa", "Breed me. Knock me up."), SpanLine("mc", "Your pussy feels so good."), SpanLine("lisa", "Ahh~"),
        ), cast)
        assertTrue(AdultCategory.BREEDING in bred.categories)
        assertFalse(AdultCategory.PREGNANCY in bred.categories)

        val gang = AdultClassifier.classify(listOf(
            SpanLine("lisa", "Don't stop, this gangbang is what I wanted."), SpanLine("mc", "Your pussy is so wet."), SpanLine("tom", "Take turns."),
        ), cast)
        assertTrue(AdultCategory.GANGBANG in gang.categories)
        assertTrue(AdultCategory.GROUP in gang.categories)
    }
}
