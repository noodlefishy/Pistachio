package io.cuttlefish.parsing.rules

import io.cuttlefish.parsing.ImmediateToken
import io.cuttlefish.parsing.LexerException
import io.cuttlefish.parsing.TokenRule

class CharLiteralTokenRule : TokenRule {
	private val regex = Regex("""^'([^'\\]|\\[nrt0\\'"])'""")

	override fun match(source: String, index: Int, line: Int, column: Int): TokenRule.MatchResult? {
		if (source[index] != '\'') return null
		val match = regex.find(source.substring(index))
			?: throw LexerException(line, column, "Malformed character literal")

		val raw = match.groupValues[1]
		val charVal: Char = when (raw) {
			"\\n" -> '\n'
			"\\r" -> '\r'
			"\\t" -> '\t'
			"\\0" -> '\u0000'
			"\\\\" -> '\\'
			"\\'" -> '\''
			"\\\"" -> '"'
			else -> raw[0]
		}

		return TokenRule.MatchResult(
			ImmediateToken(charVal.code.toShort(), match.value, line, column),
			match.value.length
		)
	}
}