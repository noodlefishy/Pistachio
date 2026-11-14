package io.cuttlefish.parsing.macros

import io.cuttlefish.*
import io.cuttlefish.parsing.syntaxTree.*

class MacroSubi(
    val rA: RegisterType, val rB: RegisterType, val imm: Argument, line: Int, col: Int
) : Statement(line, col) {
    override val size = 1
    override fun generate(context: ParserContext, address: Short): List<Instruction> {
        val value = resolveConstant(imm, context)
        return listOf(Instruction.Addi(rA, rB, (-value).toShort()))
    }
}