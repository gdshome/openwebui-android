package com.example.openwebuichat.ui

/**
 * Rewrites the maths notations models use into the one the LaTeX renderer understands:
 * `$$…$$` (inline, or on lines of their own for a display block).
 *
 *  - `\[ … \]` and `$$ … $$` spanning lines → display block
 *  - `\( … \)` and `$ … $` → inline
 *
 * Like the web UI, `$…$` only counts as maths when there's no space just inside the dollar
 * signs and the closing one isn't followed by a digit, so "costs $5 and $10" stays text.
 * Inline code (`…`) is left alone; fenced code blocks are split off before this runs.
 */
object MathText {
    private val displayBrackets = Regex("""\\\[([\s\S]+?)\\\]""")
    private val displayDollars = Regex("""\$\$([\s\S]+?)\$\$""")
    private val inlineParens = Regex("""\\\((.+?)\\\)""")
    private val inlineDollar = Regex("""(?<![\\$\w])\$(?![\s$])([^$\n]+?)(?<![\s\\])\$(?![$\d])""")

    fun prepare(markdown: String): String {
        if ('$' !in markdown && "\\(" !in markdown && "\\[" !in markdown) return markdown
        // Leave inline code spans untouched: odd-numbered pieces are inside backticks.
        val pieces = markdown.split('`')
        return pieces.mapIndexed { i, piece -> if (i % 2 == 1) piece else convert(piece) }.joinToString("`")
    }

    private fun convert(text: String): String {
        var out = displayBrackets.replace(text) { block(it.groupValues[1]) }
        out = displayDollars.replace(out) { m ->
            val inner = m.groupValues[1]
            if ('\n' in inner.trim() || isOwnLine(out, m.range)) block(inner) else inline(inner)
        }
        out = inlineParens.replace(out) { inline(it.groupValues[1]) }
        // Single-dollar maths, skipping what is already converted ($$…$$).
        out = out.split("$$").mapIndexed { i, part ->
            if (i % 2 == 1) part else inlineDollar.replace(part) { inline(it.groupValues[1]) }
        }.joinToString("$$")
        return out
    }

    private fun isOwnLine(text: String, range: IntRange): Boolean {
        val before = text.substring(0, range.first).substringAfterLast('\n')
        val after = text.substring(range.last + 1).substringBefore('\n')
        return before.isBlank() && after.isBlank()
    }

    private fun block(latex: String) = "\n$$\n" + latex.trim() + "\n$$\n"
    private fun inline(latex: String) = "$$" + latex.trim() + "$$"
}
