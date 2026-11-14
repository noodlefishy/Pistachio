package io.cuttlefish.parsing.macros

import io.cuttlefish.Instruction
import io.cuttlefish.RegisterType
import io.cuttlefish.linking.RelocationType
import io.cuttlefish.parsing.ExprResult
import io.cuttlefish.parsing.ExpressionEvaluator
import io.cuttlefish.parsing.syntaxTree.*

class MacroMovi(val r1: RegisterType, val arg: Argument, line: Int, col: Int) : Statement(line, col) {
	override val size = 2

	override fun generate(context: ParserContext, address: Short): List<Instruction> {
		val pureConst = tryEvalImm(arg, context)
		if (pureConst != null) {
			val luiPart = (pureConst.toInt() shr 6).toShort()
			val lliPart = (pureConst.toInt() and 0x3F).toShort()
			return listOf(Instruction.Lui(r1, luiPart), Instruction.Addi(r1, r1, lliPart))
		}

		if (arg is ConstArg) {
			val v = resolveConstant(arg, context)
			return listOf(
				Instruction.Lui(r1, (v.toInt() shr 6).toShort()),
				Instruction.Addi(r1, r1, (v.toInt() and 0x3F).toShort())
			)
		}

		// Symbolic / relocatable address
		resolve(arg, context, address, RelocationType.ABS_LUI)
		resolve(arg, context, (address + 1).toShort(), RelocationType.ABS_LLI)
		return listOf(Instruction.Lui(r1, 0), Instruction.Addi(r1, r1, 0))
	}
}