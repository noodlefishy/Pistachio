package io.cuttlefish.parsing.macros

import io.cuttlefish.Instruction
import io.cuttlefish.RegisterType
import io.cuttlefish.linking.RelocationType
import io.cuttlefish.parsing.syntaxTree.*

class MacroLli(val r1: RegisterType, val arg: Argument, line: Int, col: Int) : Statement(line, col) {
    override val size = 1
    override fun generate(context: ParserContext, address: Short): List<Instruction> {
        val pure = tryEvalImm(arg, context)
        val value = if (pure != null) {
            (pure.toInt() and 0x3F).toShort()
        } else {
            resolve(arg, context, address, RelocationType.ABS_LLI)
        }
        return listOf(Instruction.Addi(r1, r1, value))
    }
}