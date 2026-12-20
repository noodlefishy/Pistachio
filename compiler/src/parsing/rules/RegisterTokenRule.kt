package io.cuttlefish.parsing.rules

import io.cuttlefish.RegisterType
import io.cuttlefish.parsing.PairRegisterToken
import io.cuttlefish.parsing.RegisterToken
import io.cuttlefish.parsing.TokenRule

class RegisterTokenRule : TokenRule {
    private val pairRegex = Regex("""^(?i)(r12|r23|r34|r45)\b""")
    private val singleRegex = Regex("""^(?i)(r[0-7])\b""")

    override fun match(source: String, index: Int, line: Int, column: Int): TokenRule.MatchResult? {
        val slice = source.substring(index)

        val pairMatch = pairRegex.find(slice)
        if (pairMatch != null && pairMatch.range.first == 0) {
            val lexeme = pairMatch.groupValues[1]
            val (lo, hi) = when (lexeme.lowercase()) {
                "r12" -> RegisterType.R1 to RegisterType.R2
                "r23" -> RegisterType.R2 to RegisterType.R3
                "r34" -> RegisterType.R3 to RegisterType.R4
                "r45" -> RegisterType.R4 to RegisterType.R5
                else -> error("Unreachable pair register: $lexeme")
            }
            return TokenRule.MatchResult(
                PairRegisterToken(lo, hi, lexeme, line, column),
                pairMatch.value.length
            )
        }

        val singleMatch = singleRegex.find(slice) ?: return null
        if (singleMatch.range.first != 0) return null

        val lexeme = singleMatch.groupValues[1]
        val registerType = RegisterType.valueOf(lexeme.uppercase())

        return TokenRule.MatchResult(
            RegisterToken(registerType, lexeme, line, column),
            singleMatch.value.length
        )
    }
}