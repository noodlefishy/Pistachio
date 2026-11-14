package io.cuttlefish.parsing.macros

import io.cuttlefish.Instruction
import io.cuttlefish.RegisterType
import io.cuttlefish.parsing.syntaxTree.ParserContext
import io.cuttlefish.parsing.syntaxTree.Statement

class MacroPushm(
	val regs: List<RegisterType>,
	line: Int,
	col: Int
) : Statement(line, col) {
	override val size = regs.size * 2

	override fun generate(context: ParserContext, address: Short): List<Instruction> {
		val out = mutableListOf<Instruction>()
		for (r in regs) {
			out += Instruction.Sw(r, RegisterType.R6, 0)
			out += Instruction.Addi(RegisterType.R6, RegisterType.R6, 1)
		}
		return out
	}
}

class MacroPopm(
	val regs: List<RegisterType>,
	line: Int,
	col: Int
) : Statement(line, col) {
	override val size = regs.size * 2

	override fun generate(context: ParserContext, address: Short): List<Instruction> {
		val out = mutableListOf<Instruction>()
		// Reverse order automatically preserves LIFO stack discipline!
		for (r in regs.reversed()) {
			out += Instruction.Addi(RegisterType.R6, RegisterType.R6, -1)
			out += Instruction.Lw(r, RegisterType.R6, 0)
		}
		return out
	}
}