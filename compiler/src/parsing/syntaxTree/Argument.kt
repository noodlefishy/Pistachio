package io.cuttlefish.parsing.syntaxTree

import io.cuttlefish.parsing.ExprNode

sealed class Argument
data class ImmArg(val value: Short) : Argument()
data class SymArg(val name: String, val line: Int, val col: Int) : Argument()
data class ConstArg(val name: String, val line: Int, val col: Int) : Argument()
data class ExprArg(val expr: ExprNode, val raw: String, val line: Int, val col: Int) : Argument()