package dev.pistachio.ink

import com.intellij.codeInsight.intention.impl.BaseIntentionAction
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.ExternalAnnotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile

data class InkDiagnostic(
    val line: Int,
    val startCol: Int,
    val endCol: Int,
    val message: String,
    val severity: HighlightSeverity,
    val code: String
)

data class InkAnnotationInput(
    val text: String,
    val fileData: InkParsedFile,
    val styleHints: Boolean
)

class InkExternalAnnotator : ExternalAnnotator<InkAnnotationInput, List<InkDiagnostic>>() {
    override fun collectInformation(file: PsiFile): InkAnnotationInput? {
        if (file.language != InkLanguage) return null
        val settings = InkSettings.getInstance()
        if (!settings.diagnosticsEnable) return null
        val vf = file.originalFile.virtualFile ?: file.viewProvider.virtualFile ?: return null
        val text = file.viewProvider.document?.text ?: file.text
        val parsed = InkWorkspaceIndex.getInstance(file.project).getOrParse(vf, text)
        return InkAnnotationInput(text, parsed, settings.diagnosticsStyleHints)
    }

    override fun collectInformation(file: PsiFile, editor: Editor, hasErrors: Boolean): InkAnnotationInput? {
        if (file.language != InkLanguage) return null
        val settings = InkSettings.getInstance()
        if (!settings.diagnosticsEnable) return null
        val vf = file.originalFile.virtualFile ?: file.viewProvider.virtualFile ?: return null
        val text = editor.document.text
        val parsed = InkWorkspaceIndex.getInstance(file.project).getOrParse(vf, text)
        return InkAnnotationInput(text, parsed, settings.diagnosticsStyleHints)
    }

    override fun doAnnotate(collectedInfo: InkAnnotationInput?): List<InkDiagnostic> {
        val input = collectedInfo ?: return emptyList()
        return analyze(input.fileData, input.styleHints)
    }

    override fun apply(file: PsiFile, annotationResult: List<InkDiagnostic>?, holder: AnnotationHolder) {
        val diags = annotationResult ?: return
        val doc = file.viewProvider.document
            ?: file.originalFile.virtualFile?.let { FileDocumentManager.getInstance().getDocument(it) }
            ?: return

        for (d in diags) {
            if (d.line < 0 || d.line >= doc.lineCount) continue
            val lineStart = doc.getLineStartOffset(d.line)
            val lineEnd = doc.getLineEndOffset(d.line)
            val startOff = (lineStart + maxOf(0, d.startCol)).coerceIn(lineStart, lineEnd)
            val endOff = (lineStart + maxOf(d.startCol + 1, d.endCol)).coerceIn(startOff, lineEnd)
            val range = if (endOff > startOff) TextRange(startOff, endOff) else TextRange(startOff, startOff)

            val builder = holder.newAnnotation(d.severity, d.message).range(range)
            val shortCode = d.code.removePrefix("ink.")

            if (d.code == "ink.noComma") {
                builder.withFix(RemoveCommaFix(startOff, endOff))
            } else if (d.code == "ink.directiveHash") {
                builder.withFix(RemoveHashPrefixFix(startOff, endOff))
            }
            builder.withFix(IgnoreLineFix(d.line, shortCode))
            builder.withFix(IgnoreFileFix(shortCode))
            builder.create()
        }
    }

    private fun parseDirectiveRules(tailText: String?): Set<String>? {
        if (tailText.isNullOrBlank()) return null
        val beforeDash = tailText.split(DASH_SPLIT_REGEX, limit = 2)[0]
        val tokens = beforeDash.trim().split(RULE_SPLIT_REGEX).filter { it.isNotEmpty() }
        val matched = HashSet<String>()
        for (tok in tokens) {
            val clean = tok.replace(INK_PREFIX_REGEX, "").lowercase()
            if (clean in KNOWN_CODES) matched.add(clean)
        }
        return if (matched.isNotEmpty()) matched else null
    }

    private fun buildSuppressionChecker(lineInfos: List<InkLineInfo>): (Int, String) -> Boolean {
        val lineRules = HashMap<Int, MutableSet<String>?>() // null => all rules
        var disabledAll = false
        val disabledRules = HashSet<String>()
        val lineDisabledSnapshot = ArrayList<Pair<Boolean, Set<String>>>(lineInfos.size)

        fun addLineRule(lineIdx: Int, rules: Set<String>?) {
            if (!lineRules.containsKey(lineIdx)) {
                lineRules[lineIdx] = rules?.toMutableSet()
                return
            }
            val existing = lineRules[lineIdx]
            if (existing == null || rules == null) {
                lineRules[lineIdx] = null
            } else {
                existing.addAll(rules)
            }
        }

        for (i in lineInfos.indices) {
            val info = lineInfos[i]
            if (info.commentText.isNotEmpty()) {
                val m = DIRECTIVE_RE.find(info.commentText)
                if (m != null) {
                    val kind = m.groupValues[1].lowercase()
                    val rules = parseDirectiveRules(m.groupValues[2])
                    when (kind) {
                        "ignore" -> addLineRule(i, rules)
                        "ignore-next-line", "disable-next-line" -> addLineRule(i + 1, rules)
                        "disable" -> if (rules == null) disabledAll = true else disabledRules.addAll(rules)
                        "enable" -> if (rules == null) {
                            disabledAll = false
                            disabledRules.clear()
                        } else {
                            disabledRules.removeAll(rules)
                        }
                    }
                }
            }
            lineDisabledSnapshot.add(disabledAll to disabledRules.toSet())
        }

        return { lineIdx, code ->
            val shortCode = code.replace(INK_PREFIX_REGEX, "").lowercase()
            val block = lineDisabledSnapshot.getOrNull(lineIdx)
            val blockHit = block != null && (block.first || (shortCode.isNotEmpty() && shortCode in block.second))
            val lineHit = if (lineRules.containsKey(lineIdx)) {
                val rules = lineRules[lineIdx]
                rules == null || (shortCode.isNotEmpty() && shortCode in rules)
            } else false
            blockHit || lineHit
        }
    }

    private fun analyze(fileData: InkParsedFile, styleHints: Boolean): List<InkDiagnostic> {
        val isSuppressed = buildSuppressionChecker(fileData.lineInfos)
        val diagnostics = ArrayList<InkDiagnostic>()

        fun addDiag(line: Int, startCol: Int, endCol: Int, message: String, severity: HighlightSeverity, code: String) {
            if (isSuppressed(line, code)) return
            diagnostics.add(InkDiagnostic(line, maxOf(0, startCol), maxOf(startCol + 1, endCol), message, severity, code))
        }

        val seenGlobals = HashSet<String>()

        for (info in fileData.lineInfos) {
            if (info.isBlankOrComment) continue

            if (styleHints) {
                for (tok in info.tokens) {
                    if (tok.type == "punct" && tok.text == ",") {
                        addDiag(
                            info.lineIdx, tok.start, tok.end,
                            "Commas are prohibited in Ink Assembly. Separate operands with single spaces.",
                            HighlightSeverity.WARNING, "ink.noComma"
                        )
                    }
                }
                val hashSpace = HASH_SPACE_REGEX.find(info.code)
                if (hashSpace != null) {
                    addDiag(
                        info.lineIdx, hashSpace.range.first, hashSpace.range.last + 1,
                        "Do not put whitespace between `#` and the numeric value.",
                        HighlightSeverity.WEAK_WARNING, "ink.hashSpace"
                    )
                }
            }

            if (info.inStruct || info.inFillBlock) continue

            info.definedLabel?.let { dl ->
                if (!dl.name.startsWith('.')) {
                    if (dl.name in seenGlobals) {
                        addDiag(
                            info.lineIdx, dl.startCol, dl.endCol,
                            "Duplicate global label '${dl.name}'.",
                            HighlightSeverity.ERROR, "ink.duplicateLabel"
                        )
                    }
                    seenGlobals.add(dl.name)
                }
            }

            val m = info.mnemonic ?: continue
            val ops = info.operandTokens
            val spec = InkSpecs.CORE_INSTRUCTIONS[m] ?: InkSpecs.MACRO_INSTRUCTIONS[m]

            if (m == ".space" || m == ".fill" || m == ".equ") {
                for (tok in ops) {
                    if (tok.type == "word" && tok.text.startsWith('#')) {
                        addDiag(
                            info.lineIdx, tok.start, tok.end,
                            "Directives ($m) must never prefix arguments with '#'.",
                            HighlightSeverity.ERROR, "ink.directiveHash"
                        )
                    }
                }
                continue
            }

            if (spec == null) continue

            if (styleHints && spec.memBrackets && !info.code.contains('[')) {
                addDiag(
                    info.lineIdx, info.mnemonicToken?.start ?: 0, info.rawLine.length,
                    "Use explicit bracket syntax: `$m rA [rB + #offset]`.",
                    HighlightSeverity.WEAK_WARNING, "ink.explicitBrackets"
                )
            }

            val cleanOps = ops.filter { it.type != "punct" }

            if (spec.writesFirst && cleanOps.isNotEmpty()) {
                val reg0 = InkParser.resolveRegister(cleanOps[0].text)
                if (reg0 == "r0" && m != "jalr" && m != "pop") {
                    addDiag(
                        info.lineIdx, cleanOps[0].start, cleanOps[0].end,
                        "Writing to `r0` (Zero Register) is ignored by hardware.",
                        HighlightSeverity.WARNING, "ink.writeR0"
                    )
                }
            }

            if (spec.writesFirst && cleanOps.isNotEmpty() && m != "movi" && m != "pop") {
                if (InkParser.resolveRegister(cleanOps[0].text) == "r6") {
                    addDiag(
                        info.lineIdx, cleanOps[0].start, cleanOps[0].end,
                        "Direct mutation of `r6` (`sp`). Prefer `push`, `pop`, `pushm`, `popm`, or `movi`.",
                        HighlightSeverity.INFORMATION, "ink.directSpMutation"
                    )
                }
            }

            if (spec.usesStackScratch) {
                for (tok in cleanOps.take(2)) {
                    if (InkParser.resolveRegister(tok.text) == "r6") {
                        addDiag(
                            info.lineIdx, tok.start, tok.end,
                            "`$m` uses `r6` (`sp`) internally for stack scratch — passing `r6` as an operand causes corruption!",
                            HighlightSeverity.WARNING, "ink.stackCompareHazard"
                        )
                    }
                }
            }

            spec.imm7Arg?.let { argIdx ->
                cleanOps.getOrNull(argIdx)?.let { tok ->
                    InkParser.parseNumericLiteral(tok.text)?.let { valNum ->
                        if (m == "syscall") {
                            when {
                                valNum <= 0 || valNum > 63 -> addDiag(
                                    info.lineIdx, tok.start, tok.end,
                                    "`syscall` trap immediate must be in 1..63 (got $valNum).",
                                    HighlightSeverity.ERROR, "ink.invalidSyscall"
                                )
                                valNum == 1 -> addDiag(
                                    info.lineIdx, tok.start, tok.end,
                                    "`syscall #1` triggers Trap 1 (`vPanic` / halt). Did you mean `syscall #2`?",
                                    HighlightSeverity.WARNING, "ink.haltSyscall"
                                )
                            }
                        } else if (valNum < -64 || valNum > 63) {
                            addDiag(
                                info.lineIdx, tok.start, tok.end,
                                "7-bit signed immediate ($valNum) is out of range [-64..63] for `$m`.",
                                HighlightSeverity.ERROR, "ink.imm7Range"
                            )
                        }
                    }
                }
            }

            spec.imm7SubArg?.let { argIdx ->
                cleanOps.getOrNull(argIdx)?.let { tok ->
                    InkParser.parseNumericLiteral(tok.text)?.let { valNum ->
                        if (-valNum < -64 || -valNum > 63) {
                            addDiag(
                                info.lineIdx, tok.start, tok.end,
                                "Negated immediate (${-valNum}) is out of 7-bit range [-64..63] for `subi`.",
                                HighlightSeverity.ERROR, "ink.imm7Range"
                            )
                        }
                    }
                }
            }

            spec.imm10Arg?.let { argIdx ->
                cleanOps.getOrNull(argIdx)?.let { tok ->
                    InkParser.parseNumericLiteral(tok.text)?.let { valNum ->
                        if (valNum < 0 || valNum > 1023) {
                            addDiag(
                                info.lineIdx, tok.start, tok.end,
                                "10-bit unsigned immediate ($valNum) is out of range [0..1023] for `lui`.",
                                HighlightSeverity.ERROR, "ink.imm10Range"
                            )
                        }
                    }
                }
            }

            if (m == "mov" && cleanOps.size >= 2) {
                val rA = InkParser.resolveRegister(cleanOps[0].text)
                val rB = InkParser.resolveRegister(cleanOps[1].text)
                if (rA != null && rA == rB) {
                    addDiag(
                        info.lineIdx, info.mnemonicToken?.start ?: 0, cleanOps[1].end,
                        "Redundant `mov $rA $rB`.",
                        HighlightSeverity.WEAK_WARNING, "ink.redundant"
                    )
                }
            }
            if ((m == "addi" || m == "subi") && cleanOps.size >= 3) {
                val rA = InkParser.resolveRegister(cleanOps[0].text)
                val rB = InkParser.resolveRegister(cleanOps[1].text)
                if (rA != null && rA == rB && InkParser.parseNumericLiteral(cleanOps[2].text) == 0) {
                    addDiag(
                        info.lineIdx, info.mnemonicToken?.start ?: 0, cleanOps[2].end,
                        "Redundant `$m $rA $rB #0`.",
                        HighlightSeverity.WEAK_WARNING, "ink.redundant"
                    )
                }
            }

            val targetArgIdx = spec.branchTargetArg ?: spec.labelArg
            if (targetArgIdx != null) {
                cleanOps.getOrNull(targetArgIdx)?.let { tTok ->
                    if (tTok.type == "word" && tTok.text.startsWith('.')) {
                        val parent = info.parentGlobal?.let { fileData.globalLabels[it] }
                        val scoped = parent?.scopedLabels?.get(tTok.text)
                        if (scoped == null) {
                            addDiag(
                                info.lineIdx, tTok.start, tTok.end,
                                "Unresolved local label '${tTok.text}' in scope '${info.parentGlobal ?: "<top-level>"}'.",
                                HighlightSeverity.ERROR, "ink.unresolvedLocalLabel"
                            )
                        } else if (spec.isRelativeHardwareBranch) {
                            val delta = info.branchDelta ?: (scoped.wordOffset - (info.wordOffset + 1))
                            if (delta < -64 || delta > 63) {
                                addDiag(
                                    info.lineIdx, tTok.start, tTok.end,
                                    "Hardware `beq` target '${tTok.text}' is $delta words away (outside [-64..63]; auto-relaxes to ${info.words} words).",
                                    HighlightSeverity.ERROR, "ink.beqOutOfRange"
                                )
                            }
                        }
                    }
                }
            }
        }

        // Subroutine ABI & stack analysis
        data class PushPopOp(val kind: String, val regs: List<String>, val info: InkLineInfo)
        data class ClobberLoc(val info: InkLineInfo, val tok: InkToken)

        for (gl in fileData.globalLabels.values) {
            if (!gl.hasRet || gl.kind == "data") continue

            var usesCall = false
            val pushedRegs = HashSet<String>()
            val clobberedCalleeRegs = LinkedHashMap<String, ClobberLoc>()
            val pushOps = ArrayList<PushPopOp>()
            val popOps = ArrayList<PushPopOp>()
            var retCount = 0

            for (l in gl.line..gl.endLine) {
                val info = fileData.lineInfos.getOrNull(l) ?: continue
                val m = info.mnemonic ?: continue
                val cleanOps = info.operandTokens.filter { it.type != "punct" }

                if (m == "ret") retCount++
                if (m == "call") usesCall = true

                when {
                    m == "push" && cleanOps.isNotEmpty() -> {
                        InkParser.resolveRegister(cleanOps[0].text)?.let { r ->
                            pushedRegs.add(r)
                            pushOps.add(PushPopOp("single", listOf(r), info))
                        }
                    }
                    m == "pop" && cleanOps.isNotEmpty() -> {
                        InkParser.resolveRegister(cleanOps[0].text)?.let { r ->
                            popOps.add(PushPopOp("single", listOf(r), info))
                        }
                    }
                    m == "pushm" -> {
                        val regs = cleanOps.mapNotNull { InkParser.resolveRegister(it.text) }
                        pushedRegs.addAll(regs)
                        if (regs.isNotEmpty()) pushOps.add(PushPopOp("multi", regs, info))
                    }
                    m == "popm" -> {
                        val regs = cleanOps.mapNotNull { InkParser.resolveRegister(it.text) }
                        if (regs.isNotEmpty()) popOps.add(PushPopOp("multi", regs, info))
                    }
                    else -> {
                        val spec = InkSpecs.CORE_INSTRUCTIONS[m] ?: InkSpecs.MACRO_INSTRUCTIONS[m]
                        if (spec?.writesFirst == true && cleanOps.isNotEmpty()) {
                            val r = InkParser.resolveRegister(cleanOps[0].text)
                            if ((r == "r4" || r == "r5") && !clobberedCalleeRegs.containsKey(r)) {
                                clobberedCalleeRegs[r] = ClobberLoc(info, cleanOps[0])
                            }
                        }
                    }
                }
            }

            if (usesCall && "r7" !in pushedRegs) {
                addDiag(
                    gl.line, gl.startCol, gl.endCol,
                    "Subroutine '${gl.name}' uses `call` without saving Link Register `r7` (`push r7` or `pushm { r7 ... }`).",
                    HighlightSeverity.WARNING, "ink.lostLinkRegister"
                )
            }

            for ((reg, loc) in clobberedCalleeRegs) {
                if (reg !in pushedRegs) {
                    addDiag(
                        loc.info.lineIdx, loc.tok.start, loc.tok.end,
                        "Callee-saved register `$reg` is mutated in '${gl.name}' without being saved on the stack.",
                        HighlightSeverity.WARNING, "ink.calleeSavedClobber"
                    )
                }
            }

            if (retCount == 1) {
                val totalPushed = pushOps.sumOf { it.regs.size }
                val totalPopped = popOps.sumOf { it.regs.size }
                when {
                    totalPushed != totalPopped -> {
                        addDiag(
                            gl.line, gl.startCol, gl.endCol,
                            "Stack imbalance in '${gl.name}': $totalPushed register push(es) vs $totalPopped pop(s).",
                            HighlightSeverity.WARNING, "ink.stackImbalance"
                        )
                    }
                    pushOps.size == 1 && popOps.size == 1 && pushOps[0].kind == "multi" && popOps[0].kind == "multi" -> {
                        val pRegs = pushOps[0].regs
                        val qRegs = popOps[0].regs
                        if (pRegs.size > 1 && pRegs == qRegs.reversed() && pRegs != qRegs) {
                            addDiag(
                                popOps[0].info.lineIdx,
                                popOps[0].info.mnemonicToken?.start ?: 0,
                                popOps[0].info.rawLine.length,
                                "`popm` automatically reverses the pop order! Pass the SAME register order as `pushm { ${pRegs.joinToString(" ")} }`.",
                                HighlightSeverity.WARNING, "ink.popmOrder"
                            )
                        }
                    }
                    pushOps.size == popOps.size && pushOps.all { it.kind == "single" } && popOps.all { it.kind == "single" } -> {
                        val pSeq = pushOps.map { it.regs[0] }
                        val qSeq = popOps.map { it.regs[0] }
                        if (pSeq.size > 1 && pSeq == qSeq && pSeq != qSeq.reversed()) {
                            addDiag(
                                popOps[0].info.lineIdx,
                                popOps[0].info.mnemonicToken?.start ?: 0,
                                popOps[0].info.rawLine.length,
                                "LIFO violation: `pop` order matches `push` order instead of reversing it (expected `${pSeq.reversed().joinToString(", ")}`).",
                                HighlightSeverity.WARNING, "ink.lifoOrder"
                            )
                        }
                    }
                }
            }
        }

        return diagnostics
    }

    companion object {
        private val KNOWN_CODES = setOf(
            "nocomma",
            "hashspace",
            "duplicatelabel",
            "directivehash",
            "explicitbrackets",
            "writer0",
            "directspmutation",
            "stackcomparehazard",
            "invalidsyscall",
            "haltsyscall",
            "imm7range",
            "imm10range",
            "redundant",
            "unresolvedlocallabel",
            "beqoutofrange",
            "lostlinkregister",
            "calleesavedclobber",
            "stackimbalance",
            "popmorder",
            "lifoorder"
        )

        private val DIRECTIVE_RE = Regex("""(?:^|\s)@?ink-(ignore-next-line|disable-next-line|ignore|disable|enable)(?:\s*:\s*|\s+)?([^\n]*)""", RegexOption.IGNORE_CASE)
        private val DASH_SPLIT_REGEX = Regex("""\s+--?\s+""")
        private val RULE_SPLIT_REGEX = Regex("""[\s,]+""")
        private val INK_PREFIX_REGEX = Regex("""^ink\.""", RegexOption.IGNORE_CASE)
        private val HASH_SPACE_REGEX = Regex("""#\s+[0-9-]""")
    }
}

private class RemoveCommaFix(private val startOff: Int, private val endOff: Int) : BaseIntentionAction() {
    override fun getText(): String = "Remove comma"
    override fun getFamilyName(): String = "Ink Assembly quick fix"
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = file?.language == InkLanguage
    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val doc = editor?.document ?: return
        WriteCommandAction.runWriteCommandAction(project) {
            if (startOff >= 0 && endOff <= doc.textLength && startOff < endOff) {
                doc.deleteString(startOff, endOff)
            }
        }
    }
}

private class RemoveHashPrefixFix(private val startOff: Int, private val endOff: Int) : BaseIntentionAction() {
    override fun getText(): String = "Remove '#' prefix"
    override fun getFamilyName(): String = "Ink Assembly quick fix"
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = file?.language == InkLanguage
    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val doc = editor?.document ?: return
        WriteCommandAction.runWriteCommandAction(project) {
            if (startOff >= 0 && endOff <= doc.textLength && startOff < endOff) {
                val txt = doc.getText(TextRange(startOff, endOff))
                if (txt.startsWith("#")) {
                    doc.replaceString(startOff, endOff, txt.substring(1))
                }
            }
        }
    }
}

private class IgnoreLineFix(private val lineIdx: Int, private val shortCode: String) : BaseIntentionAction() {
    override fun getText(): String = "Ignore '$shortCode' on this line"
    override fun getFamilyName(): String = "Ink Assembly suppression"
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = file?.language == InkLanguage
    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val doc = editor?.document ?: return
        if (lineIdx < 0 || lineIdx >= doc.lineCount) return
        val lineStart = doc.getLineStartOffset(lineIdx)
        val lineEnd = doc.getLineEndOffset(lineIdx)
        val lineText = doc.getText(TextRange(lineStart, lineEnd))
        val hasComment = lineText.replace(Regex(""""(?:\\.|[^"\\])*""""), "").contains("//")
        val suffix = if (hasComment) " | ink-ignore $shortCode" else " // ink-ignore $shortCode"
        WriteCommandAction.runWriteCommandAction(project) {
            doc.insertString(lineEnd, suffix)
        }
    }
}

private class IgnoreFileFix(private val shortCode: String) : BaseIntentionAction() {
    override fun getText(): String = "Ignore '$shortCode' in entire file"
    override fun getFamilyName(): String = "Ink Assembly suppression"
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = file?.language == InkLanguage
    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val doc = editor?.document ?: return
        WriteCommandAction.runWriteCommandAction(project) {
            doc.insertString(0, "// ink-disable $shortCode\n")
        }
    }
}
