package io.cuttlefish.parsing

import io.cuttlefish.MagicValues
import java.io.File

object ConstantScanner {

	data class PendingEqu(
		val name: String,
		val valueTokens: List<Token>,
		val line: Int
	)

	data class PendingStruct(
		val name: String,
		val fields: List<Pair<String, Token>>,
		val line: Int
	)

	/**
	 * Pre-scans multiple files so .equ and .struct constants defined in one file
	 * (e.g., lib/constants.lx) are visible to all other files in the link unit.
	 */
	fun preScanFiles(filePaths: List<String>): Map<String, Short> {
		val allEqus = mutableListOf<PendingEqu>()
		val allStructs = mutableListOf<PendingStruct>()

		for (path in filePaths) {
			val file = File(path)
			if (!file.exists() || !file.isFile) continue
			val tokens = Lexer(file.readText()).tokenise()
			val lines = groupLines(tokens)
			val (equs, structs, _) = extractDeclarations(lines, file.name)
			allEqus += equs
			allStructs += structs
		}

		val resolved = mutableMapOf<String, Short>()
		resolveDeclarations(allEqus, allStructs, resolved, "<pre-scan>")
		return resolved
	}

	fun groupLines(tokens: List<Token>): List<List<Token>> {
		val lines = mutableListOf<List<Token>>()
		var currentLine = mutableListOf<Token>()
		var inArrayBrace = false

		for (t in tokens) {
			if (t is BraceToken && t.isOpen) {
				val isStructStart = currentLine.firstOrNull() is MnemonicToken &&
						(currentLine.first() as MnemonicToken).lexeme == ".struct"
				if (!isStructStart) inArrayBrace = true
			} else if (t is BraceToken && !t.isOpen) {
				inArrayBrace = false
			}

			if (t is EndOfLineToken) {
				if (!inArrayBrace && currentLine.isNotEmpty()) {
					lines.add(currentLine)
					currentLine = mutableListOf()
				}
			} else {
				currentLine.add(t)
			}
		}
		if (currentLine.isNotEmpty()) lines.add(currentLine)
		return lines
	}

	data class ExtractedDeclarations(
		val equs: List<PendingEqu>,
		val structs: List<PendingStruct>,
		val remainingLines: List<List<Token>>
	)

	fun extractDeclarations(lines: List<List<Token>>, fileName: String): ExtractedDeclarations {
		val equs = mutableListOf<PendingEqu>()
		val structs = mutableListOf<PendingStruct>()
		val remaining = mutableListOf<List<Token>>()

		var i = 0
		while (i < lines.size) {
			val lineTokens = lines[i]
			val first = lineTokens.firstOrNull()

			if (first is MnemonicToken && first.lexeme == ".equ") {
				val nameTok = lineTokens.getOrNull(1)
				val name = when (nameTok) {
					is SymbolReferenceToken -> nameTok.symbolName
					is ConstantRefToken -> nameTok.constName
					else -> throw CompilationException(
						fileName,
						SourceLine(first.line, ""),
						"Expected constant name after '.equ'"
					)
				}
				if (lineTokens.size < 3) {
					throw CompilationException(
						fileName,
						SourceLine(first.line, ""),
						"Expected constant value after '.equ $name'"
					)
				}
				equs += PendingEqu(name, lineTokens.drop(2), first.line)
				i++
				continue
			}

			if (first is MnemonicToken && first.lexeme == ".struct") {
				val nameTok = lineTokens.getOrNull(1) as? SymbolReferenceToken
					?: throw CompilationException(
						fileName,
						SourceLine(first.line, ""),
						"Expected struct name after '.struct'"
					)

				val openTok = lineTokens.getOrNull(2) as? BraceToken
				if (openTok == null || !openTok.isOpen) {
					throw CompilationException(
						fileName,
						SourceLine(first.line, ""),
						"Expected '{' after '.struct ${nameTok.symbolName}'"
					)
				}

				val fields = mutableListOf<Pair<String, Token>>()
				var closed = false
				i++
				while (i < lines.size) {
					val fLine = lines[i]
					val fFirst = fLine.firstOrNull()
					if (fFirst is BraceToken && !fFirst.isOpen) {
						closed = true
						i++
						break
					}

					val fieldName = when (fFirst) {
						is LabelDefToken -> fFirst.labelName
						is SymbolReferenceToken -> fFirst.symbolName
						else -> throw CompilationException(
							fileName,
							SourceLine(fFirst?.line ?: first.line, ""),
							"Expected field name inside '.struct ${nameTok.symbolName}'"
						)
					}

					val sizeTok = fLine.getOrNull(1) ?: ImmediateToken(1, "1", fFirst.line, fFirst.column)
					fields += fieldName to sizeTok
					i++
				}

				if (!closed) {
					throw CompilationException(
						fileName,
						SourceLine(first.line, ""),
						"Unclosed '.struct ${nameTok.symbolName}' (missing '}')"
					)
				}

				structs += PendingStruct(nameTok.symbolName, fields, first.line)
				continue
			}

			remaining += lineTokens
			i++
		}

		return ExtractedDeclarations(equs, structs, remaining)
	}

	fun resolveDeclarations(
		equs: List<PendingEqu>,
		structs: List<PendingStruct>,
		constants: MutableMap<String, Short>,
		fileName: String
	) {
		val pendingEqus = equs.toMutableList()
		val pendingStructs = structs.toMutableList()

		repeat(20) {
			var madeProgress = false

			val equIt = pendingEqus.iterator()
			while (equIt.hasNext()) {
				val equ = equIt.next()
				val v = tryEvalTokenList(equ.valueTokens, constants)
				if (v != null) {
					constants[equ.name] = v
					equIt.remove()
					madeProgress = true
				}
			}

			val structIt = pendingStructs.iterator()
			while (structIt.hasNext()) {
				val st = structIt.next()
				var offset = 0
				var failed = false
				val tempEntries = mutableListOf<Pair<String, Short>>()

				for ((fieldName, sizeTok) in st.fields) {
					val fieldSize = tryEvalSingleToken(sizeTok, constants)?.toInt()
					if (fieldSize == null) {
						failed = true
						break
					}
					tempEntries += "${st.name}.$fieldName" to offset.toShort()
					offset += fieldSize
				}

				if (!failed) {
					tempEntries.forEach { (k, v) -> constants[k] = v }
					constants["${st.name}.size"] = offset.toShort()
					structIt.remove()
					madeProgress = true
				}
			}

			if (pendingEqus.isEmpty() && pendingStructs.isEmpty()) return
			if (!madeProgress) return@repeat
		}

		if (pendingEqus.isNotEmpty()) {
			val bad = pendingEqus.first()
			throw CompilationException(fileName, SourceLine(bad.line, ""), "Could not resolve '.equ ${bad.name}'")
		}
		if (pendingStructs.isNotEmpty()) {
			val bad = pendingStructs.first()
			throw CompilationException(
				fileName,
				SourceLine(bad.line, ""),
				"Could not resolve field sizes in '.struct ${bad.name}'"
			)
		}
	}

	private fun tryEvalTokenList(tokens: List<Token>, constants: Map<String, Short>): Short? {
		if (tokens.size != 1) return null
		return tryEvalSingleToken(tokens[0], constants)
	}

	private fun tryEvalSingleToken(token: Token, constants: Map<String, Short>): Short? {
		return when (token) {
			is ImmediateToken -> token.value
			is ConstantRefToken -> constants[token.constName]
				?: MagicValues.entries.find { it.name.equals(token.constName, ignoreCase = true) }?.value

			is ExpressionToken -> ExpressionEvaluator.tryEvalConstant(
				ExpressionEvaluator.parse(token.rawExpression, token.line, token.column),
				constants
			)

			else -> null
		}
	}
}