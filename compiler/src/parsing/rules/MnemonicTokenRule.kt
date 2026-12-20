package io.cuttlefish.parsing.rules

import io.cuttlefish.*
import io.cuttlefish.parsing.*

class MnemonicTokenRule : TokenRule {
    private val validOpcodes = Mnemonics.entries.map { it.name.lowercase() } +
            listOf(".fill", ".space", ".equ", ".struct")

    private val regex = Regex("""^(?i)(\.?[a-z_][a-z0-9_]*)\b""") // i hate you

    override fun match(source: String, index: Int, line: Int, column: Int): TokenRule.MatchResult? {
        val match = regex.find(source.substring(index)) ?: return null
        if (match.range.first != 0) return null

        val lexeme = match.groupValues[1].lowercase()
        if (lexeme !in validOpcodes) return null

        return TokenRule.MatchResult(MnemonicToken(lexeme, line, column), match.value.length)
    }
}