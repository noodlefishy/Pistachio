package io.cuttlefish.parsing

import MacroBlt
import io.cuttlefish.RegisterType
import io.cuttlefish.parsing.macros.*
import io.cuttlefish.parsing.syntaxTree.*
import java.io.File

object StaticAnalyser {

	private val knownCategories = setOf(
		"Zero-Register Write",
		"Immediate Truncation",
		"Invalid Syscall",
		"Stack Compare Hazard",
		"Direct SP Mutation",
		"Redundant Instruction",
		"Branching to Data",
		"Unreachable Code",
		"Lost Link Register",
		"Callee-Saved Clobber",
		"Stack Imbalance",
		"LIFO Stack Order"
	)

	fun analyze(
		fileName: File,
		statements: List<Statement>,
		context: ParserContext,
		@Suppress("UNUSED_PARAMETER") definedLabels: Set<String> = emptySet(),
		rawLines: List<String> = emptyList()
	) {
		val candidateWarnings = mutableListOf<CompilerWarning>()

		// 1. Per-statement safety checks
		for (i in statements.indices) {
			val stmt: Statement= statements[i]
			if ("ink-ignore" in rawLines[stmt.line-1]) continue
			if ("ink-disable" in rawLines[0]) continue
			// TODO one day make the Analyser actually know whats being ignored, at least vs code knows
			
			checkZeroRegisterWrite(fileName, stmt, candidateWarnings)
			checkImmediateRanges(fileName, stmt, context, candidateWarnings)
			checkStackPointerMisuse(fileName, stmt, candidateWarnings)
			checkRedundantOps(fileName, stmt, context, candidateWarnings)
			checkBranchToData(fileName, stmt, context, candidateWarnings)
			checkUnreachableCode(fileName, stmt, statements.getOrNull(i + 1), candidateWarnings)
		}

		// 2. Subroutine-level ABI & stack balance checks (for scopes containing 'ret')
		val byScope = statements.groupBy { it.scope }
		for ((scopeName, body) in byScope) {
			if (scopeName.isBlank()) continue
			val hasRet = body.any { it is MacroRet }
			if (!hasRet) continue

			checkSubroutineAbi("${fileName.parentFile.name}/${fileName.name}", scopeName, body, candidateWarnings)
		}

		// 3. Filter out any warnings suppressed via // @suppress
		for (w in candidateWarnings) {
			if (!isSuppressed(w, rawLines)) {
				context.warnings += w
			}
		}
	}

	private fun isSuppressed(warning: CompilerWarning, rawLines: List<String>): Boolean {
		if (rawLines.isEmpty() || warning.line <= 0) return false

		val lineIdx = warning.line - 1
		val currentLine = rawLines.getOrNull(lineIdx)
		if (currentLine != null && lineMatchesSuppress(currentLine, warning.category)) {
			return true
		}

		// Also allow // @suppress on a comment-only or label-only line immediately above
		var checkIdx = lineIdx - 1
		while (checkIdx >= 0) {
			val prev = rawLines[checkIdx]
			val codePart = stripComment(prev).trim()
			val isCommentOnly = codePart.isEmpty()
			val isLabelOnly = codePart.endsWith(":")

			if (!isCommentOnly && !isLabelOnly) break
			if (lineMatchesSuppress(prev, warning.category)) return true
			checkIdx--
		}

		return false
	}

	private fun lineMatchesSuppress(rawLine: String, warningCategory: String): Boolean {
		val comment = extractTrailingComment(rawLine) ?: return false
		val idx = comment.indexOf("@suppress", ignoreCase = true)
		if (idx == -1) return false

		val afterTag = comment.substring(idx + "@suppress".length).trim()
		if (afterTag.isEmpty()) return true

		// Form 1: @suppress("Category Name") or @suppress(Category Name)
		if (afterTag.startsWith("(")) {
			val endParen = afterTag.indexOf(')')
			if (endParen != -1) {
				val inner = afterTag.substring(1, endParen).trim().trim('"', '\'')
				return inner.isEmpty() || warningCategory.equals(inner, ignoreCase = true)
			}
		}

		// Form 2: @suppress Category Name (if it starts with a known category name)
		val matchedKnown = knownCategories.firstOrNull { afterTag.startsWith(it, ignoreCase = true) }
		if (matchedKnown != null) {
			return warningCategory.equals(matchedKnown, ignoreCase = true)
		}

		// Form 3: @suppress <freeform human note> -> treat as suppress-all for that line
		return true
	}

	private fun extractTrailingComment(line: String): String? {
		var inDouble = false
		var inSingle = false
		var i = 0
		while (i < line.length) {
			val c = line[i]
			when {
				c == '"' && !inSingle -> inDouble = !inDouble
				c == '\'' && !inDouble -> {
					inSingle = !inSingle
				}

				c == '\\' && (inDouble || inSingle) -> i++
				c == '/' && !inDouble && !inSingle && i + 1 < line.length && line[i + 1] == '/' -> {
					return line.substring(i + 2)
				}
			}
			i++
		}
		return null
	}

	private fun stripComment(line: String): String {
		val comment = extractTrailingComment(line) ?: return line
		val commentStart = line.length - comment.length - 2
		return line.substring(0, commentStart)
	}

	private fun checkZeroRegisterWrite(fileName: File, stmt: Statement, warnings: MutableList<CompilerWarning>) {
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
				"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Zero-Register Write",
				"Instruction writes to hardwired zero register 'r0'; result will be discarded"
			)
		}
	}

	private fun checkImmediateRanges(
		fileName: File,
		stmt: Statement,
		context: ParserContext,
		warnings: MutableList<CompilerWarning>
	) {
		when (stmt) {
			is RRIStatement -> {
				val v = stmt.tryEvalImm(stmt.arg, context)?.toInt() ?: return
				if (stmt.op != "jalr" && v !in -64..63) {
					warnings += CompilerWarning(
						"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Immediate Truncation",
						"Immediate '$v' in '${stmt.op}' exceeds 7-bit signed range [-64..63] and will truncate"
					)
				}
			}

			is MacroSubi -> {
				val v = stmt.tryEvalImm(stmt.imm, context)?.toInt() ?: return
				if (-v !in -64..63) {
					warnings += CompilerWarning(
						"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Immediate Truncation",
						"Immediate '$v' in 'subi' exceeds 7-bit signed range [-64..63]"
					)
				}
			}

			is RIStatement -> {
				val v = stmt.tryEvalImm(stmt.arg, context)?.toInt() ?: return
				if (v !in 0..1023) {
					warnings += CompilerWarning(
						"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Immediate Truncation",
						"Immediate '$v' in 'lui' exceeds 10-bit unsigned range [0..1023]"
					)
				}
			}

			is MacroSyscall -> {
				val v = stmt.tryEvalImm(stmt.arg, context)?.toInt() ?: return
				if (v !in 1..63) {
					warnings += CompilerWarning(
						"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Invalid Syscall",
						"'syscall #$v' is invalid (must be 1..63; 0 jumps to 0x0000 without trapping)"
					)
				}
			}
		}
	}

	private fun checkStackPointerMisuse(fileName: File, stmt: Statement, warnings: MutableList<CompilerWarning>) {
		if (stmt is MacroBlt && (stmt.rA == RegisterType.R6 || stmt.rB == RegisterType.R6)) {
			warnings += CompilerWarning(
				"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Stack Compare Hazard",
				"'blt' pushes temp registers onto r6 before comparing; comparing r6 directly will read offset +2"
			)
		}
		if (stmt is MacroBgt && (stmt.rA == RegisterType.R6 || stmt.rB == RegisterType.R6)) {
			warnings += CompilerWarning(
				"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Stack Compare Hazard",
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
				"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Direct SP Mutation",
				"Register 'r6' (sp) modified via non-stack arithmetic; use r4/r5 instead"
			)
		}
	}

	private fun checkRedundantOps(
		fileName: File,
		stmt: Statement,
		context: ParserContext,
		warnings: MutableList<CompilerWarning>
	) {
		when (stmt) {
			is MacroMov if stmt.rA == stmt.rB -> {
				warnings += CompilerWarning(
					"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Redundant Instruction",
					"'mov ${stmt.rA} ${stmt.rB}' has no effect"
				)
			}

			is RRIStatement if stmt.op == "addi" && stmt.r1 == stmt.r2 -> {
				val imm = stmt.tryEvalImm(stmt.arg, context)?.toInt()
				if (imm == 0) {
					warnings += CompilerWarning(
						"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Redundant Instruction",
						"'addi ${stmt.r1} ${stmt.r2} #0' has no effect"
					)
				}
			}

			is MacroSubi if stmt.rA == stmt.rB -> {
				val imm = stmt.tryEvalImm(stmt.imm, context)?.toInt()
				if (imm == 0) {
					warnings += CompilerWarning(
						"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Redundant Instruction",
						"'subi ${stmt.rA} ${stmt.rB} #0' has no effect"
					)
				}
			}
		}
	}

	private fun checkBranchToData(
		fileName: File,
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
					"${fileName.parentFile.name}/${fileName.name}", stmt.line, "Branching to Data",
					"Target '$scoped' points to a data directive (.fill / .space), not executable code"
				)
			}
		}
	}

	private fun checkUnreachableCode(
		fileName: File,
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
				"${fileName.parentFile.name}/${fileName.name}", next.line, "Unreachable Code",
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
		val retCount = body.count { it is MacroRet }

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

		if (retCount == 1) {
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
		} else if (pushCount > 0 && popCount == 0) {
			warnings += CompilerWarning(
				fileName, body.first().line, "Stack Imbalance",
				"Subroutine '$scopeName' pushes $pushCount time(s) but never pops before returning"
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
}