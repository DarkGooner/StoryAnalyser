package com.storyanalyser.parser.renpy

import com.storyanalyser.parser.renpy.rpy.PyTokenizer
import com.storyanalyser.parser.renpy.rpy.RpyLexer
import com.storyanalyser.parser.renpy.rpy.TokType
import org.junit.Assert.assertEquals
import org.junit.Test

class TextAndTokenizerTest {
    @Test
    fun displayStripsTags() {
        assertEquals("Hi there", RenPyText.display("{color=#f00}Hi{/color} {w=0.5}there"))
        assertEquals("a\nb", RenPyText.display("a{p}b"))
        assertEquals("{literal} [name] [[x]", RenPyText.display("{{literal} [name] [[[x]"))
    }

    @Test
    fun literalEscapes() {
        assertEquals("a\nb \"q\" {{x", RenPyText.processLiteral("a\\nb \\\"q\\\" \\{x"))
        assertEquals("one two", RenPyText.processLiteral("one\n      two"))
        assertEquals("é", RenPyText.processLiteral("\\u00e9"))
    }

    @Test
    fun tokenizerHandlesPrefixesAndOps() {
        val t = PyTokenizer.tokenize("x += r'a\\b' if y >= 2")
        assertEquals(listOf(TokType.NAME, TokType.OP, TokType.STRING, TokType.NAME, TokType.NAME, TokType.OP, TokType.NUMBER), t.map { it.type })
        assertEquals("a\\b", t[2].value)
        assertEquals(">=", t[5].text)
    }

    @Test
    fun lexerJoinsLogicalLinesAndBuildsBlocks() {
        val src = "label a:\n    e \"x # not a comment\" # comment\n    $ f(1,\n        2)\n\nlabel b:\n    pass\n"
        val lines = RpyLexer.logicalLines(src)
        assertEquals(listOf("label a:", "e \"x # not a comment\"", "$ f(1, 2)", "label b:", "pass"), lines.map { it.text.replace(Regex(" +"), " ") })
        assertEquals(listOf(1, 2, 3, 6, 7), lines.map { it.line })
        val tree = RpyLexer.blocks(lines)
        assertEquals(2, tree.size)
        assertEquals(2, tree[0].children.size)
    }
}
