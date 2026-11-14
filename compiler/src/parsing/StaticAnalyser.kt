package io.cuttlefish.parsing

import MacroBlt
import io.cuttlefish.RegisterType
import io.cuttlefish.parsing.macros.*
import io.cuttlefish.parsing.syntaxTree.*

object StaticAnalyser {

	fun analyze(
		fileName: String,
		statements: List<Statement>,
		context: ParserContext,
		definedLabels: Set<String>
	) {
		val warnings = context.warnings
		val referencedLabels = mutableSetOf<String>()

		// 1. Per-statement safety checks
		for (i in statements.indices) {
			val stmt = statements[i]

			collectReferencedLabels(stmt, referencedLabels)
			checkZeroRegisterWrite(fileName, stmt, warnings)
			checkImmediateRanges(fileName, stmt, context, warnings)
			checkStackPointerMisuse(fileName, stmt, warnings)
			checkRedundantOps(fileName, stmt, context, warnings)
			checkBranchToData(fileName, stmt, context, warnings)
			checkUnreachableCode(fileName, stmt, statements.getOrNull(i + 1), warnings)
		}

		// 2. Unused local dot-labels
		for (label in definedLabels) {
			if (label.contains(".") && !label.startsWith(".") && label !in referencedLabels) {
				warnings += CompilerWarning(
					fileName, 0, "Unused Label",
					"Local label '$label' is defined but never referenced"
				)
			}
		}

		// 3. Subroutine-level ABI & stack balance checks (for scopes containing 'ret')
		val byScope = statements.groupBy { it.scope }
		for ((scopeName, body) in byScope) {
			if (scopeName.isBlank()) continue
			val hasRet = body.any { it is MacroRet }
			if (!hasRet) continue

			checkSubroutineAbi(fileName, scopeName, body, warnings)
		}
	}

	private fun checkZeroRegisterWrite(fileName: String, stmt: Statement, warnings: MutableList<CompilerWarning>) {
		val dest: RegisterType? = when (stmt) {
			is RRRStatement -> stmt.r1
			is RIStatement -> stmt.r1
			is RRIStatement -> when (stmt.op) {
				"addi", "lw" -> stmt.r1
				else -> null
			}
			is MacroMovi -> stmt.r1
			is MacroLli -> stmt.r1
			is MacroMov -> stmt.rA
			is MacroNot -> stmt.rA
			is MacroAnd -> stmt.rA
			is MacroOr -> stmt.rA
			is MacroSub -> stmt.rA
			is MacroSubi -> stmt.rA
			else -> null
		}

		if (dest == RegisterType.R0) {
			warnings += CompilerWarning(
				fileName, stmt.line, "Zero-Register Write",
				"Instruction writes to hardwired zero register 'r0'; result will be discarded"
			)
		}
	}

	private fun checkImmediateRanges(
		fileName: String,
		stmt: Statement,
		context: ParserContext,
		warnings: MutableList<CompilerWarning>
	) {
		when (stmt) {
			is RRIStatement -> {
				val v = stmt.tryEvalImm(stmt.arg, context)?.toInt() ?: return
				if (stmt.op != "jalr" && v !in -64..63) {
					warnings += CompilerWarning(
						fileName, stmt.line, "Immediate Truncation",
						"Immediate '$v' in '${stmt.op}' exceeds 7-bit signed range [-64..63] and will truncate"
					)
				}
			}
			is MacroSubi -> {
				val v = stmt.tryEvalImm(stmt.imm, context)?.toInt() ?: return
				if (-v !in -64..63) {
					warnings += CompilerWarning(
						fileName, stmt.line, "Immediate Truncation",
						"Immediate '$v' in 'subi' exceeds 7-bit signed range [-64..63]"
					)
				}
			}
			is RIStatement -> {
				val v = stmt.tryEvalImm(stmt.arg, context)?.toInt() ?: return
				if (v !in 0..1023) {
					warnings += CompilerWarning(
						fileName, stmt.line, "Immediate Truncation",
						"Immediate '$v' in 'lui' exceeds 10-bit unsigned range [0..1023]"
					)
				}
			}
			is MacroSyscall -> {
				val v = stmt.tryEvalImm(stmt.arg, context)?.toInt() ?: return
				if (v <= 0 || v > 63) {
					warnings += CompilerWarning(
						fileName, stmt.line, "Invalid Syscall",
						"'syscall #$v' is invalid (must be 1..63; 0 jumps to 0x0000 without trapping)"
					)
				}
			}
		}
	}

	private fun checkStackPointerMisuse(fileName: String, stmt: Statement, warnings: MutableList<CompilerWarning>) {
		if (stmt is MacroBlt && (stmt.rA == RegisterType.R6 || stmt.rB == RegisterType.R6)) {
			warnings += CompilerWarning(
				fileName, stmt.line, "Stack Compare Hazard",
				"'blt' pushes temp registers onto r6 before comparing; comparing r6 directly will read offset +2"
			)
		}
		if (stmt is MacroBgt && (stmt.rA == RegisterType.R6 || stmt.rB == RegisterType.R6)) {
			warnings += CompilerWarning(
				fileName, stmt.line, "Stack Compare Hazard",
				"'bgt' pushes temp registers onto r6 before comparing; comparing r6 directly will read offset +2"
			)
		}

		val badR6Dest = when (stmt) {
			is RRRStatement -> stmt.r1 == RegisterType.R6
			is RRIStatement -> stmt.op == "lw" && stmt.r1 == RegisterType.R6
			is MacroNot -> stmt.rA == RegisterType.R6
			is MacroAnd -> stmt.rA == RegisterType.R6
			is MacroOr -> stmt.rA == RegisterType.R6
			is MacroSub -> stmt.rA == RegisterType.R6 && !(stmt.rB == RegisterType.R6 && stmt.rC != RegisterType.R6)
			is MacroClr -> stmt.rA == RegisterType.R6
			else -> false
		}

		if (badR6Dest) {
			warnings += CompilerWarning(
				fileName, stmt.line, "Direct SP Mutation",
				"Register 'r6' (sp) modified via non-stack arithmetic; use r4/r5 instead"
			)
		}
	}

	private fun checkRedundantOps(
		fileName: String,
		stmt: Statement,
		context: ParserContext,
		warnings: MutableList<CompilerWarning>
	) {
		when (stmt) {
			is MacroMov if stmt.rA == stmt.rB -> {
				warnings += CompilerWarning(
					fileName, stmt.line, "Redundant Instruction",
					"'mov ${stmt.rA} ${stmt.rB}' has no effect"
				)
			}
			is RRIStatement if stmt.op == "addi" && stmt.r1 == stmt.r2 -> {
				val imm = stmt.tryEvalImm(stmt.arg, context)?.toInt()
				if (imm == 0) {
					warnings += CompilerWarning(
						fileName, stmt.line, "Redundant Instruction",
						"'addi ${stmt.r1} ${stmt.r2} #0' has no effect"
					)
				}
			}
			is MacroSubi if stmt.rA == stmt.rB -> {
				val imm = stmt.tryEvalImm(stmt.imm, context)?.toInt()
				if (imm == 0) {
					warnings += CompilerWarning(
						fileName, stmt.line, "Redundant Instruction",
						"'subi ${stmt.rA} ${stmt.rB} #0' has no effect"
					)
				}
			}
		}
	}

	private fun checkBranchToData(
		fileName: String,
		stmt: Statement,
		context: ParserContext,
		warnings: MutableList<CompilerWarning>
	) {
		val targetArg: Argument? = when (stmt) {
			is SmartBranchStatement -> stmt.target
			is MacroBlt -> stmt.target
			is MacroBgt -> stmt.target
			is MacroCall -> stmt.arg
			else -> null
		}
		if (targetArg is SymArg) {
			val scoped = if (targetArg.name.startsWith(".")) stmt.scope + targetArg.name else targetArg.name
			if (scoped in context.dataLabels) {
				warnings += CompilerWarning(
					fileName, stmt.line, "Branching to Data",
					"Target '$scoped' points to a data directive (.fill / .space), not executable code"
				)
			}
		}
	}

	private fun checkUnreachableCode(
		fileName: String,
		stmt: Statement,
		next: Statement?,
		warnings: MutableList<CompilerWarning>
	) {
		if (next == null) return
		val endsFlow = stmt is MacroRet || stmt is MacroHalt ||
				(stmt is SmartBranchStatement && stmt.op == "beq" && stmt.rA == RegisterType.R0 && stmt.rB == RegisterType.R0)
		val nextIsData = next is DirectiveFillString || next is DirectiveFillImmediate ||
				next is DirectiveFillArray || next is DirectiveSpace

		if (endsFlow && !next.hasLabelOnLine && !nextIsData && next.scope == stmt.scope) {
			warnings += CompilerWarning(
				fileName, next.line, "Unreachable Code",
				"Instruction follows unconditional control transfer with no label"
			)
		}
	}

	private fun checkSubroutineAbi(
		fileName: String,
		scopeName: String,
		body: List<Statement>,
		warnings: MutableList<CompilerWarning>
	) {
		var pushCount = 0
		var popCount = 0
		var hasCall = false
		var savedR7 = false
		val savedCallee = mutableSetOf<RegisterType>()
		val clobberedCallee = mutableMapOf<RegisterType, Int>()
		val pushSeq = mutableListOf<RegisterType>()
		val popSeq = mutableListOf<RegisterType>()

		for (stmt in body) {
			when (stmt) {
				is MacroPush -> {
					pushCount++
					pushSeq += stmt.r1
					if (stmt.r1 == RegisterType.R7) savedR7 = true
					if (stmt.r1 == RegisterType.R4 || stmt.r1 == RegisterType.R5) savedCallee += stmt.r1
				}
				is MacroPop -> {
					popCount++
					popSeq += stmt.r1
				}
				is MacroPushm -> {
					pushCount += stmt.regs.size
					pushSeq += stmt.regs
					if (RegisterType.R7 in stmt.regs) savedR7 = true
					stmt.regs.filter { it == RegisterType.R4 || it == RegisterType.R5 }
						.forEach { savedCallee += it }
				}
				is MacroPopm -> {
					popCount += stmt.regs.size
					popSeq += stmt.regs.reversed()
				}
				is MacroCall -> hasCall = true
				else -> {
					val written = writtenRegister(stmt)
					if ((written == RegisterType.R4 || written == RegisterType.R5) && written !in savedCallee) {
						clobberedCallee.putIfAbsent(written, stmt.line)
					}
				}
			}
		}

		if (hasCall && !savedR7) {
			warnings += CompilerWarning(
				fileName, body.first().line, "Lost Link Register",
				"Subroutine '$scopeName' uses 'call' without saving r7 (lr); return address will be overwritten"
			)
		}

		for ((reg, line) in clobberedCallee) {
			warnings += CompilerWarning(
				fileName, line, "Callee-Saved Clobber",
				"Subroutine '$scopeName' mutates callee-saved '$reg' without pushing it first"
			)
		}

		if (pushCount != popCount) {
			warnings += CompilerWarning(
				fileName, body.first().line, "Stack Imbalance",
				"Subroutine '$scopeName' has $pushCount push(es) and $popCount pop(s) before 'ret'"
			)
		} else if (pushSeq.size >= 2 && pushSeq == popSeq && pushSeq.distinct().size >= 2) {
			warnings += CompilerWarning(
				fileName, body.first().line, "LIFO Stack Order",
				"Subroutine '$scopeName' pops $popSeq in the same order they were pushed (expected reverse order)"
			)
		}
	}

	private fun writtenRegister(stmt: Statement): RegisterType? = when (stmt) {
		is RRRStatement -> stmt.r1
		is RIStatement -> stmt.r1
		is RRIStatement -> if (stmt.op == "addi" || stmt.op == "lw") stmt.r1 else null
		is MacroMovi -> stmt.r1
		is MacroLli -> stmt.r1
		is MacroMov -> stmt.rA
		is MacroClr -> stmt.rA
		is MacroNot -> stmt.rA
		is MacroAnd -> stmt.rA
		is MacroOr -> stmt.rA
		is MacroSub -> stmt.rA
		is MacroSubi -> stmt.rA
		else -> null
	}

	private fun collectReferencedLabels(stmt: Statement, out: MutableSet<String>) {
		fun record(arg: Argument) {
			if (arg is SymArg) {
				val scoped = if (arg.name.startsWith(".")) stmt.scope + arg.name else arg.name
				out += scoped
			} else if (arg is ExprArg) {
				collectExprSyms(arg.expr, stmt.scope, out)
			}
		}

		when (stmt) {
			is RRIStatement -> record(stmt.arg)
			is RIStatement -> record(stmt.arg)
			is SmartBranchStatement -> record(stmt.target)
			is MacroMovi -> record(stmt.arg)
			is MacroLli -> record(stmt.arg)
			is MacroCall -> record(stmt.arg)
			is MacroBlt -> record(stmt.target)
			is MacroBgt -> record(stmt.target)
			is DirectiveFillImmediate -> record(stmt.valueArg)
			is DirectiveFillArray -> stmt.elements.forEach(::record)
		}
	}

	private fun collectExprSyms(node: ExprNode, scope: String, out: MutableSet<String>) {
		when (node) {
			is ExprNode.SymbolRef -> out += if (node.name.startsWith(".")) scope + node.name else node.name
			is ExprNode.UnaryMinus -> collectExprSyms(node.inner, scope, out)
			is ExprNode.Binary -> {
				collectExprSyms(node.left, scope, out)
				collectExprSyms(node.right, scope, out)
			}
			else -> {}
		}
	}
}