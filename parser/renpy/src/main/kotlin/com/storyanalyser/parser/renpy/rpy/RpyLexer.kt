package com.storyanalyser.parser.renpy.rpy

/** One logical line: physical lines joined across brackets, strings and `\` continuations. */
data class LogicalLine(val indent: Int, val text: String, val line: Int)

/** A logical line plus the indented block below it. */
class Block(val line: LogicalLine, val children: MutableList<Block> = ArrayList())

/**
 * Splits `.rpy` source into logical lines and builds the indentation tree, like Ren'Py's lexer.
 * Comments are removed; string contents are preserved verbatim (including newlines).
 * Never throws on malformed input.
 */
object RpyLexer {
    fun logicalLines(text: String): List<LogicalLine> {
        val out = ArrayList<LogicalLine>()
        val n = text.length
        var i = if (text.startsWith('﻿')) 1 else 0
        var lineNo = 1
        val sb = StringBuilder()
        while (i < n) {
            val startLine = lineNo
            var indent = 0
            while (i < n && (text[i] == ' ' || text[i] == '\t')) {
                indent = if (text[i] == '\t') (indent / 8 + 1) * 8 else indent + 1
                i++
            }
            sb.setLength(0)
            var depth = 0
            while (i < n) {
                val c = text[i]
                if (c == '\n') {
                    lineNo++; i++
                    if (depth > 0) { sb.append(' '); continue } else break
                }
                if (c == '\r') { i++; continue }
                if (c == '\\' && i + 1 < n && (text[i + 1] == '\n' || text[i + 1] == '\r')) {
                    i++
                    if (text[i] == '\r') i++
                    if (i < n && text[i] == '\n') i++
                    lineNo++
                    sb.append(' ')
                    continue
                }
                if (c == '#') {
                    while (i < n && text[i] != '\n') i++
                    continue
                }
                if (c == '"' || c == '\'' || c == '`') {
                    val triple = i + 2 < n && text[i + 1] == c && text[i + 2] == c
                    val qlen = if (triple) 3 else 1
                    sb.append(text, i, i + qlen)
                    i += qlen
                    while (i < n) {
                        val d = text[i]
                        if (d == '\\' && i + 1 < n) {
                            if (text[i + 1] == '\n') lineNo++
                            sb.append(d).append(text[i + 1]); i += 2; continue
                        }
                        if (d == '\n') lineNo++
                        if (d == '\r') { i++; continue }
                        if (d == c && (!triple || (i + 2 < n && text[i + 1] == c && text[i + 2] == c))) {
                            sb.append(text, i, i + qlen); i += qlen; break
                        }
                        sb.append(d); i++
                    }
                    continue
                }
                when (c) {
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> if (depth > 0) depth--
                }
                sb.append(c)
                i++
            }
            val t = sb.toString().trim()
            if (t.isNotEmpty()) out += LogicalLine(indent, t, startLine)
        }
        return out
    }

    fun blocks(lines: List<LogicalLine>): List<Block> {
        val root = ArrayList<Block>()
        val stack = ArrayList<Block>()
        for (l in lines) {
            while (stack.isNotEmpty() && stack.last().line.indent >= l.indent) stack.removeAt(stack.size - 1)
            val b = Block(l)
            if (stack.isEmpty()) root += b else stack.last().children += b
            stack += b
        }
        return root
    }

    fun parseTree(text: String): List<Block> = blocks(logicalLines(text))
}
