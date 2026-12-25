package com.storyanalyser

import com.storyanalyser.ui.ai.verifyCitations
import com.storyanalyser.ui.ai.normalizeCitations
import org.junit.Assert.assertEquals
import org.junit.Test

class CitationCheckTest {
    private val lines = mapOf(
        4663L to "Evelyn: Uh, yes. Of course! Mmmm, okay, come on, [mcn], let’s go show you my office. And Melanie, I already told you it’s Miss Evelyn.",
        4829L to "Evelyn: And I am his mother! If you wanted to talk to him you shouldn’t have sent him away to live here.",
        133571L to "Evelyn: Honey, I've been around in the modeling business for twenty years.",
    )

    @Test fun keepsLinesThatSayItDropsOnesThatDont() {
        val text = "- **Mother of Fiona** [#4663]\n- She is Dick's mother [#4829][#4663].\n- Involved in the modeling business for twenty years [#133571]"
        assertEquals("- **Mother of Fiona** *(no cited line says this)*\n- She is Dick's mother [#4829].\n- Involved in the modeling business for twenty years [#133571]", verifyCitations(text, lines))
    }

    @Test fun aDumpOfLinesThatOnlyShareNamesIsDropped() {
        val more = lines + mapOf(
            1L to "Evelyn: 'Mommy'? You guys are pretty funny today, huh? Well, bye, Fiona, see you soo-",
            2L to "Fiona: Evelyn convinced me to try this color. Just for today.",
            3L to "Evelyn: Fiona! Hey! W-what is she?!",
            5L to "Fiona: Thanks, Evelyn!",
        )
        assertEquals("Evelyn is Fiona's mother. *(no cited line says this)*", verifyCitations("Evelyn is Fiona's mother. [#1], [#2], [#3], [#5]", more))
        assertEquals("Evelyn talks with Fiona [#2]", verifyCitations("Evelyn talks with Fiona [#2]", more))
    }

    @Test fun otherBracketStylesBecomeLinks() {
        assertEquals("Harry's ex-wife [#2703]. Mrs. Evelyn [#4662], [#99,#5478] (see #3)",
            normalizeCitations("Harry's ex-wife 【#2703】. Mrs. Evelyn ［#4662］, 【#99、#5478】 (see #3)"))
        assertEquals("x [#12]", normalizeCitations("x (#12)"))
    }

    @Test fun withoutLineTextEverythingStays() {
        val text = "Mother of Fiona [#4663]"
        assertEquals(text, verifyCitations(text, emptyMap()))
    }
}
