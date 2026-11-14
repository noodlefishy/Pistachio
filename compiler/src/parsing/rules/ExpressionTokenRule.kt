package io.cuttlefish.parsing.rules

import io.cuttlefish.parsing.ExpressionToken
import io.cuttlefish.parsing.LexerException
import io.cuttlefish.parsing.TokenRule

class ExpressionTokenRule : TokenRule {
	override fun match(source: String, index: Int, line: Int, column: Int): TokenRule.MatchResult? {
		if (source[index] != '(') return null

		var i = index + 1
		var depth = 1
		while (i < source.length && depth > 0) {
			when (source[i]) {
				'\'' -> {
					// Skip character literals like '(' or ')' safely
					i++
					if (i < source.length && source[i] == '\\') i++
					i++
				}

				'(' -> depth++
				')' -> depth--
			}
			i++
		}

		if (depth != 0) {
			throw LexerException(line, column, "Unclosed '(' in compile-time expression")
		}

		val fullMatch = source.substring(index, i)
		val inner = source.substring(index + 1, i - 1)
		return TokenRule.MatchResult(ExpressionToken(inner, fullMatch, line, column), fullMatch.length)
	}
}