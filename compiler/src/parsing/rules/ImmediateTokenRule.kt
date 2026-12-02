package io.cuttlefish.parsing.rules

import io.cuttlefish.MagicValues
import io.cuttlefish.parsing.ConstantRefToken
import io.cuttlefish.parsing.ImmediateToken
import io.cuttlefish.parsing.TokenRule

class ImmediateTokenRule(
    private val constants: Map<String, Short> = emptyMap()
) : TokenRule {
    // Matches Hex (0x), Decimals (10), Negatives (-), Octals (0), and $Constants (including dots/digits)
    private val regex = Regex("""^(-?0x[0-9a-fA-F]+|-?[0-9]+|\$[A-Za-z_][A-Za-z0-9_.]*)\b""")

    override fun match(source: String, index: Int, line: Int, column: Int): TokenRule.MatchResult? {
        val match = regex.find(source.substring(index)) ?: return null
        if (match.range.first != 0) return null

        val lexeme = match.groupValues[1]

        if (lexeme.startsWith("$")) {
            val constName = lexeme.removePrefix("$")
            val resolved = constants[constName]
                ?: MagicValues.entries.find { it.name.equals(constName, ignoreCase = true) }?.value

            return if (resolved != null) {
                TokenRule.MatchResult(ImmediateToken(resolved, lexeme, line, column), match.value.length)
            } else {
                // Defer resolution to Parser Pass 0 / Pass 1 (.equ / .struct)
                TokenRule.MatchResult(ConstantRefToken(constName, lexeme, line, column), match.value.length)
            }
        }

        return try {
            // val shortValue = parseNumberToShort(lexeme)
            val intVal = parseNumberToInt(lexeme)
            TokenRule.MatchResult(ImmediateToken(intVal.toShort(), lexeme, line, column, intVal), match.value.length)  

        } catch (_: Exception) {
            throw IllegalArgumentException("Number '$lexeme' out of bounds for 16-bit at line $line, col $column")
        }
    }

    private fun parseNumberToInt(str: String): Int {
        return when {
            str.startsWith("0x", ignoreCase = true) -> str.substring(2).toUInt(16).toInt()
            str.startsWith("-0x", ignoreCase = true) -> -str.substring(3).toUInt(16).toInt()
            str.startsWith("0") && str.length > 1 -> str.toInt(8)
            str.startsWith("-0") && str.length > 2 -> -str.substring(2).toInt(8)
            else -> str.toInt(10)
        }
    }
}