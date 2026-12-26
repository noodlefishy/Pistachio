package io.cuttlefish.parsing

import io.cuttlefish.RegisterType
import io.cuttlefish.parsing.syntaxTree.*

class TokenReader(val tokens: List<Token>, var index: Int = 0) {

    fun hasNext(): Boolean = index < tokens.size

    fun peek(): Token? = tokens.getOrNull(index)

    fun nextReg(): RegisterType {
        val t = tokens.getOrNull(index++)
        if (t is RegisterToken) return t.registerName
        throw SyntaxException("Expected Register (e.g., r1-r7)")
    }
    
    fun nextInt32(): Int {
        val t = tokens.getOrNull(index++)
        if (t is ImmediateToken) return t.intValue
        throw SyntaxException("Expected 32-bit immediate number")
}

    fun nextPairReg(): PairRegisterToken {
        val t = tokens.getOrNull(index++)
        if (t is PairRegisterToken) return t
        throw SyntaxException("Expected 32-bit Register Pair (r12, r23, r34, r45)")
    }

    fun nextArg(): Argument {
        return when (val t = tokens.getOrNull(index++)) {
            is ImmediateToken -> ImmArg(t.value)
            is ConstantRefToken -> ConstArg(t.constName, t.line, t.column)
            is ExpressionToken -> ExprArg(
                ExpressionEvaluator.parse(t.rawExpression, t.line, t.column),
                t.rawExpression,
                t.line,
                t.column
            )
            is SymbolReferenceToken -> SymArg(t.symbolName, t.line, t.column)
            else -> throw SyntaxException("Expected Number, Constant, Expression, or Label")
        }
    }

    fun nextCallTarget(): Argument {
        val next = peek()
        if (next is MnemonicToken) {
            index++
            return SymArg(next.lexeme, next.line, next.column)
        }
        return nextArg()
    }

    fun nextString(): String {
        val t = tokens.getOrNull(index++)
        if (t is StringLiteralToken) return t.text
        throw SyntaxException("Expected String Literal")
    }

    fun nextBraceArgs(): List<Argument> {
        val open = tokens.getOrNull(index++)
        if (open !is BraceToken || !open.isOpen) throw SyntaxException("Expected '{'")

        val items = mutableListOf<Argument>()
        while (hasNext()) {
            val next = peek()
            if (next is BraceToken && !next.isOpen) {
                index++
                return items
            }
            items.add(nextArg())
        }
        throw SyntaxException("Unclosed '{' in array literal")
    }

    fun nextRegisterList(): List<RegisterType> {
        val open = tokens.getOrNull(index++)
        if (open !is BraceToken || !open.isOpen) throw SyntaxException("Expected '{' before register list")

        val regs = mutableListOf<RegisterType>()
        while (hasNext()) {
            val next = peek()
            if (next is BraceToken && !next.isOpen) {
                index++
                if (regs.isEmpty()) throw SyntaxException("Register list '{ }' cannot be empty")
                return regs
            }
            regs.add(nextReg())
        }
        throw SyntaxException("Unclosed '{' in register list")
    }
}