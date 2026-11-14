package io.cuttlefish.parsing

import io.cuttlefish.parsing.rules.*
import java.util.*

class SyntaxRegistry(constants: Map<String, Short> = emptyMap()) {
    val rules = mutableListOf<TokenRule>()

    init {
        // DO NOT ever change this order ✨
        rules += SkipTokenRule()
        rules += EndOfLineTokenRule()
        rules += StringLiteralTokenRule()
        rules += CharLiteralTokenRule()
        rules += BraceTokenRule()
        rules += ExpressionTokenRule()
        rules += LabelTokenRule()
        rules += RegisterTokenRule()
        rules += ImmediateTokenRule(constants)
        rules += MnemonicTokenRule()
        rules += SymbolReferenceTokenRule()

        val loader = ServiceLoader.load(TokenRule::class.java)
        for (otherRule in loader) {
            rules += otherRule
        }
    }
}