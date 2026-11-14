package io.cuttlefish.parsing

import io.cuttlefish.*
import io.cuttlefish.parsing.syntaxTree.*
import java.io.*

class Parser(
    val file: File,
    val baseAddress: Short,
    sharedConstants: Map<String, Short> = emptyMap(),
    private val emitWarnings: Boolean = true
) {

    private val rawSource = file.readText()
    private val rawLines = file.readLines()
    private val ctx = ParserContext().apply {
        constants.putAll(sharedConstants)
    }

    val symbolTable get() = ctx.symbolTable
    val imports get() = ctx.imports
    val relocations get() = ctx.relocations
    val warnings get() = ctx.warnings

    private fun throwCompileError(message: String, line: Int): Nothing {
        val rawText = rawLines.getOrElse(line - 1) { "" }
        throw CompilationException(file.name, SourceLine(line, rawText), message)
    }

    fun decode(): List<Instruction> {
        // 1. Lexing
        val tokens = try {
            Lexer(rawSource, ctx.constants).tokenise()
        } catch (e: LexerException) {
            throwCompileError(e.message ?: "Lexer error", e.line)
        }

        // 2. Group tokens into logical lines & extract Pass 0 (.equ / .struct)
        val rawGroupedLines = ConstantScanner.groupLines(tokens)
        val extracted = try {
            ConstantScanner.extractDeclarations(rawGroupedLines, file.name)
        } catch (e: CompilationException) {
            throwCompileError(e.errorMessage, e.sourceLine.lineNumber)
        }

        ConstantScanner.resolveDeclarations(extracted.equs, extracted.structs, ctx.constants, file.name)
        val lines = extracted.remainingLines

        // 3. Syntax Analysis (Tokens -> AST Statements)
        val statements = mutableListOf<Statement>()
        val definedLabels = mutableSetOf<String>()
        val labelOnlyLineScopes = mutableListOf<Pair<Int, String>>()
        var pendingLabelForNextStmt = false

        for (lineTokens in lines) {
            val reader = TokenReader(lineTokens)
            val first = reader.peek() ?: continue
            var hadLabel = false

            if (first is LabelDefToken) {
                hadLabel = true
                var labelName = first.labelName
                if (!labelName.startsWith(".")) ctx.currentGlobalScope = labelName
                else labelName = ctx.currentGlobalScope + labelName

                ctx.symbolTable[labelName] = 0
                definedLabels += labelName
                reader.index++

                if (!reader.hasNext()) {
                    labelOnlyLineScopes += first.line to labelName
                    pendingLabelForNextStmt = true
                    continue
                }
            }

            if (!reader.hasNext()) continue

            val opToken = lineTokens[reader.index]
            if (opToken !is MnemonicToken) {
                throwCompileError("Expected instruction, got '${opToken.lexeme}'", opToken.line)
            }

            reader.index++

            try {
                val builder = StatementRegistry.builders[opToken.lexeme]
                    ?: throwCompileError("Unsupported instruction or macro '${opToken.lexeme}'", opToken.line)

                val stmt = builder(reader, opToken.line, opToken.column)
                stmt.scope = ctx.currentGlobalScope
                stmt.hasLabelOnLine = hadLabel || pendingLabelForNextStmt
                pendingLabelForNextStmt = false
                statements.add(stmt)


                if (stmt is DirectiveSpace) stmt.evaluateSize(ctx)

                val isData = stmt is DirectiveFillString || stmt is DirectiveFillImmediate ||
                        stmt is DirectiveFillArray || stmt is DirectiveSpace
                if (isData && hadLabel && first is LabelDefToken) {
                    val scopedLbl = if (first.labelName.startsWith(".")) ctx.currentGlobalScope + first.labelName else first.labelName
                    ctx.dataLabels += scopedLbl
                }
            } catch (e: SyntaxException) {
                throwCompileError(e.message ?: "Syntax Error", opToken.line)
            }
        }

        // Mark labels sitting right above data directives on their own line as dataLabels too
        val stmtByLine = statements.associateBy { it.line }
        for ((lblLine, lblName) in labelOnlyLineScopes) {
            val nextStmt = statements.firstOrNull { it.line > lblLine }
            if (nextStmt != null && (nextStmt is DirectiveFillString || nextStmt is DirectiveFillImmediate ||
                        nextStmt is DirectiveFillArray || nextStmt is DirectiveSpace)) {
                ctx.dataLabels += lblName
            }
        }

        // =====================================================================
        // 4. PASS 1: Iterative Branch Relaxation Loop
        // =====================================================================
        var needsRelaxation = true
        var iterations = 0
        val maxIterations = 50

        while (needsRelaxation) {
            needsRelaxation = false
            iterations++
            if (iterations > maxIterations) {
                throwCompileError("Infinite branch relaxation loop detected! Sizing could not stabilize.", 1)
            }

            var pcCounter = baseAddress
            ctx.currentGlobalScope = ""
            val stmtAddresses = mutableMapOf<Statement, Short>()

            for (lineTokens in lines) {
                val first = lineTokens[0]
                if (first is LabelDefToken) {
                    val labelName = if (first.labelName.startsWith(".")) {
                        ctx.currentGlobalScope + first.labelName
                    } else {
                        ctx.currentGlobalScope = first.labelName
                        first.labelName
                    }
                    ctx.symbolTable[labelName] = pcCounter
                }
                val stmtMatch = stmtByLine[first.line]
                if (stmtMatch != null) {
                    stmtAddresses[stmtMatch] = pcCounter
                    pcCounter = (pcCounter + stmtMatch.size).toShort()
                }
            }

            for (stmt in statements) {
                if (stmt is SmartBranchStatement && !stmt.isLong) {
                    val targetName = stmt.getScopedTargetName()
                    val targetAddr = ctx.symbolTable[targetName]
                    val stmtAddr = stmtAddresses[stmt] ?: continue

                    if (targetAddr != null) {
                        val branchOrigin = if (stmt.op == "bne") stmtAddr + 2 else stmtAddr + 1
                        val offset = targetAddr - branchOrigin

                        if (offset !in -64..63) {
                            stmt.isLong = true
                            needsRelaxation = true
                        }
                    }
                }
            }
        }

        val finalInstructions = mutableListOf<Instruction>()
        var currentGenAddress = baseAddress

        for (stmt in statements) {
            val generated = try {
                stmt.generate(ctx, currentGenAddress)
            } catch (e: CompilationException) {
                throwCompileError(e.errorMessage, stmt.line)
            } catch (e: SyntaxException) {
                throwCompileError(e.message ?: "Expression error", stmt.line)
            }
            finalInstructions.addAll(generated)
            currentGenAddress = (currentGenAddress + generated.size).toShort()
        }

        StaticAnalyser.analyze(file.name, statements, ctx, definedLabels)
        if (emitWarnings) {
            for (w in ctx.warnings) {
                val loc = if (w.line > 0) "line ${w.line}" else "file scope"
                System.err.println("\u001B[33m[WARN ${w.category}]\u001B[0m ${w.fileName} ($loc): ${w.message}")
            }
        }

        return finalInstructions
    }
}