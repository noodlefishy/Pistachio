package io.cuttlefish.parsing.syntaxTree

import io.cuttlefish.*
import io.cuttlefish.linking.*
import io.cuttlefish.parsing.*

abstract class Statement(val line: Int, val col: Int) {

	var scope = ""
	var hasLabelOnLine = false
	abstract val size: Int
	abstract fun generate(context: ParserContext, address: Short): List<Instruction>

	protected fun resolveScopedName(name: String): String {
		return if (name.startsWith(".")) scope + name else name
	}

	protected fun resolveConstant(arg: Argument, context: ParserContext): Short {
		return when (arg) {
			is ImmArg -> arg.value
			is ConstArg -> context.constants[arg.name] ?: MagicValues.entries.find {
				it.name.equals(
					arg.name,
					ignoreCase = true
				)
			}?.value ?: throw CompilationException("???", SourceLine(line, "???"), "Unknown constant '$${arg.name}'")

			is ExprArg -> {
				when (val res = ExpressionEvaluator.evaluate(arg.expr, context.constants)) {
					is ExprResult.Constant -> res.value
					is ExprResult.Relocatable -> throw CompilationException(
						"???",
						SourceLine(line, "???"),
						"Expected constant value, got relocatable symbol '${res.symbolName}'"
					)
				}
			}

			is SymArg -> throw CompilationException(
				"???", SourceLine(line, "???"), "Expected constant value, got symbol '${arg.name}'"
			)
		}
	}

	protected fun resolve(arg: Argument, context: ParserContext, address: Short, type: RelocationType): Short {
		return when (arg) {
			is ImmArg -> arg.value
			is ConstArg -> resolveConstant(arg, context)
			is ExprArg -> {
				when (val res = ExpressionEvaluator.evaluate(arg.expr, context.constants)) {
					is ExprResult.Constant -> res.value
					is ExprResult.Relocatable -> resolveSymbolWithAddend(
						res.symbolName, res.addend, context, address, type
					)
				}
			}

			is SymArg -> resolveSymbolWithAddend(arg.name, 0, context, address, type)
		}
	}

	private fun resolveSymbolWithAddend(
		rawName: String, addend: Short, context: ParserContext, address: Short, type: RelocationType
	): Short {
		val scopedName = resolveScopedName(rawName)

		if (type == RelocationType.REL_7 && context.symbolTable.containsKey(scopedName)) {
			val target = context.symbolTable[scopedName]!! + addend
			val offset = (target - (address + 1)).toShort()
			if (offset !in -64..63) {
				throw CompilationException(
					"???",
					SourceLine(line, "???"),
					"Branch target '$scopedName' at line $line is out of 7-bit range ($offset instructions). Use a JALR jump for long loops!"
				)
			}
			return offset
		}

		if (!context.symbolTable.containsKey(scopedName)) {
			if (scopedName !in context.imports) context.imports.add(scopedName)
		}

		context.relocations.add(RelocationTable(address.toUShort(), scopedName, type, addend))
		return 0
	}

	fun tryEvalImm(arg: Argument, context: ParserContext): Short? {
		return when (arg) {
			is ImmArg -> arg.value
			is ConstArg -> context.constants[arg.name] ?: MagicValues.entries.find {
				it.name.equals(
					arg.name,
					ignoreCase = true
				)
			}?.value

			is ExprArg -> ExpressionEvaluator.tryEvalConstant(arg.expr, context.constants)
			is SymArg -> null
		}
	}
}

class RRRStatement(
	val op: String, val r1: RegisterType, val r2: RegisterType, val r3: RegisterType, line: Int, col: Int
) : Statement(line, col) {
	override val size = 1
	override fun generate(context: ParserContext, address: Short) = listOf(
		when (op) {
			"add" -> Instruction.Add(r1, r2, r3)
			"nand" -> Instruction.Nand(r1, r2, r3)
			else -> throw Exception("Unknown RRR opcode: $op")
		}
	)
}

class RRIStatement(
	val op: String, val r1: RegisterType, val r2: RegisterType, val arg: Argument, line: Int, col: Int
) : Statement(line, col) {
	override val size = 1
	override fun generate(context: ParserContext, address: Short): List<Instruction> {
		val relType = if (op == "beq") RelocationType.REL_7 else RelocationType.ABS_LLI
		val value = resolve(arg, context, address, relType)

		return listOf(
			when (op) {
				"addi" -> Instruction.Addi(r1, r2, value)
				"lw" -> Instruction.Lw(r1, r2, value)
				"sw" -> Instruction.Sw(r1, r2, value)
				"beq" -> Instruction.Beq(r1, r2, value)
				"jalr" -> Instruction.Jalr(r1, r2, value)
				else -> throw Exception("Unknown RRI opcode: $op")
			}
		)
	}
}

class RIStatement(
	val op: String, val r1: RegisterType, val arg: Argument, line: Int, col: Int
) : Statement(line, col) {
	override val size = 1
	override fun generate(context: ParserContext, address: Short): List<Instruction> {
		val value = resolve(arg, context, address, RelocationType.ABS_LUI)

		return listOf(
			when (op) {
				"lui" -> Instruction.Lui(r1, value)
				else -> throw Exception("Unknown RI opcode: $op")
			}
		)
	}
}

class DirectiveFillString(val text: String, line: Int, col: Int) : Statement(line, col) {
	override val size = text.length + 1
	override fun generate(context: ParserContext, address: Short): List<Instruction> {
		val instructions = text.map { Instruction.DataWord(it.code.toShort()) }.toMutableList()
		instructions.add(Instruction.DataWord(0))
		return instructions
	}
}

class DirectiveFillImmediate(val valueArg: Argument, line: Int, col: Int) : Statement(line, col) {
	override val size = 1

	override fun generate(context: ParserContext, address: Short): List<Instruction> {
		val value = resolve(valueArg, context, address, RelocationType.ABS_16)
		return listOf(Instruction.DataWord(value))
	}
}

class DirectiveSpace(val countArg: Argument, line: Int, col: Int) : Statement(line, col) {
	private var resolvedSize: Int = if (countArg is ImmArg) countArg.value.toInt() else 0

	override val size: Int get() = resolvedSize

	fun evaluateSize(context: ParserContext) {
		resolvedSize = resolveConstant(countArg, context).toInt() and 0xFFFF
	}

	override fun generate(context: ParserContext, address: Short): List<Instruction> {
		return List(size) { Instruction.DataWord(0) }
	}
}

class DirectiveFillArray(
	val elements: List<Argument>, line: Int, col: Int
) : Statement(line, col) {
	override val size = elements.size

	override fun generate(context: ParserContext, address: Short): List<Instruction> {
		val instructions = mutableListOf<Instruction>()
		var currentAddr = address

		for (element in elements) {
			val value = resolve(element, context, currentAddr, RelocationType.ABS_16)
			instructions.add(Instruction.DataWord(value))
			currentAddr++
		}

		return instructions
	}
}