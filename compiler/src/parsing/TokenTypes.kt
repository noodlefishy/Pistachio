package io.cuttlefish.parsing

import io.cuttlefish.*
import io.cuttlefish.parsing.syntaxTree.Argument

data class MnemonicToken(
    override val lexeme: String, override val line: Int, override val column: Int
) : Token

data class RegisterToken(
    val registerName: RegisterType, override val lexeme: String, override val line: Int, override val column: Int
) : Token

data class ImmediateToken(
    val value: Short,
    override val lexeme: String,
    override val line: Int,
    override val column: Int,
    val intValue: Int = value.toInt()
) : Token

data class ConstantRefToken(
    val constName: String, override val lexeme: String, override val line: Int, override val column: Int
) : Token

data class ExpressionToken(
    val rawExpression: String, override val lexeme: String, override val line: Int, override val column: Int
) : Token

data class BraceToken(
    val isOpen: Boolean, override val lexeme: String, override val line: Int, override val column: Int
) : Token

data class LabelDefToken(
    val labelName: String, override val lexeme: String, override val line: Int, override val column: Int,
) : Token

data class SymbolReferenceToken(
    val symbolName: String, override val lexeme: String, override val line: Int, override val column: Int
) : Token

data class StringLiteralToken(
    val text: String, override val lexeme: String, override val line: Int, override val column: Int
) : Token

data class ArrayLiteralToken(
    val elements: List<Argument>, override val lexeme: String, override val line: Int, override val column: Int
) : Token

// Special token to indicate comments or whitespace to be skipped
object SkipToken : Token {
    override val lexeme: String = ""
    override val line: Int = 0
    override val column: Int = 0
}

object EndOfLineToken : Token {
    override val lexeme: String = "\\n"
    override val line: Int = 0
    override val column: Int = 0
}

data class PairRegisterToken(
    val lo: RegisterType,
    val hi: RegisterType,
    override val lexeme: String,
    override val line: Int,
    override val column: Int
) : Token