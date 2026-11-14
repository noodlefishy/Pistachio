package io.cuttlefish.parsing.rules

import io.cuttlefish.parsing.BraceToken
import io.cuttlefish.parsing.TokenRule

class BraceTokenRule : TokenRule {
	override fun match(source: String, index: Int, line: Int, column: Int): TokenRule.MatchResult? {
		return when (source[index]) {
			'{' -> TokenRule.MatchResult(BraceToken(true, "{", line, column), 1)
			'}' -> TokenRule.MatchResult(BraceToken(false, "}", line, column), 1)
			else -> null
		}
	}
}