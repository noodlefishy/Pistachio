package dev.pistachio.ink

import com.intellij.openapi.components.Service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import java.util.concurrent.ConcurrentHashMap

data class InkToken(
    val type: String, // "string", "char", "expr", "punct", "word"
    val text: String,
    val start: Int,
    val end: Int
)

data class TokenAtPos(
    val text: String,
    val start: Int,
    val end: Int
)

interface InkDefinedLabel {
    val name: String
    val file: VirtualFile
    val line: Int
    val startCol: Int
    val endCol: Int
    var wordOffset: Int
}

data class InkScopedLabel(
    override val name: String,
    val fullName: String,
    val parentGlobal: String?,
    override val file: VirtualFile,
    override val line: Int,
    override val startCol: Int,
    override val endCol: Int,
    override var wordOffset: Int,
    val doc: String
) : InkDefinedLabel

data class InkGlobalLabel(
    override val name: String,
    override val file: VirtualFile,
    override val line: Int,
    override val startCol: Int,
    override val endCol: Int,
    override var wordOffset: Int,
    val doc: String,
    val inlineComment: String,
    var kind: String = "unknown",
    var dataPreview: String? = null,
    val scopedLabels: MutableMap<String, InkScopedLabel> = LinkedHashMap(),
    var endLine: Int = line,
    var hasRet: Boolean = false
) : InkDefinedLabel

data class InkEquConstant(
    val name: String,
    val rawValue: String,
    val numericValue: Int?,
    val file: VirtualFile,
    val line: Int,
    val startCol: Int,
    val endCol: Int,
    val doc: String
)

data class InkStructField(
    val name: String,
    val structName: String,
    val offset: Int,
    val size: Int,
    val line: Int,
    val startCol: Int,
    val endCol: Int,
    val file: VirtualFile
)

data class InkStruct(
    val name: String,
    val file: VirtualFile,
    val line: Int,
    var endLine: Int,
    val startCol: Int,
    val endCol: Int,
    var offset: Int = 0,
    var totalSize: Int = 0,
    val fields: MutableMap<String, InkStructField> = LinkedHashMap(),
    val doc: String
)

data class InkLineInfo(
    val lineIdx: Int,
    val rawLine: String,
    val code: String,
    val commentText: String,
    val isBlankOrComment: Boolean,
    val tokens: List<InkToken>,
    var parentGlobal: String?,
    var wordOffset: Int,
    val inStruct: Boolean,
    val inFillBlock: Boolean,
    var mnemonic: String? = null,
    var mnemonicToken: InkToken? = null,
    var operandTokens: List<InkToken> = emptyList(),
    var words: Int = 0,
    var isRelaxed: Boolean = false,
    var branchDelta: Int? = null,
    var definedLabel: InkDefinedLabel? = null
)

data class InkParsedFile(
    val file: VirtualFile,
    val globalLabels: Map<String, InkGlobalLabel>,
    val equConstants: Map<String, InkEquConstant>,
    val structs: Map<String, InkStruct>,
    val lineInfos: List<InkLineInfo>,
    val totalWords: Int,
    val contentHash: Int
)

object InkParser {
    private data class RelaxSpec(val base: Int, val relaxed: Int)
    private data class CommentState(var inBlockComment: Boolean = false)
    private data class StrippedLine(val code: String, val commentText: String, val isBlankOrComment: Boolean)

    private val RELAX_SPEC = mapOf(
        "beq" to RelaxSpec(1, 5),
        "b" to RelaxSpec(1, 3),
        "j" to RelaxSpec(1, 3),
        "bne" to RelaxSpec(2, 4)
    )

    private val HEX_REGEX = Regex("""^-?0x[0-9a-f]+$""", RegexOption.IGNORE_CASE)
    private val DEC_REGEX = Regex("""^-?[0-9]+$""")
    private val CHAR_REGEX = Regex("""^'(?:\\.|[^'\\])'$""")
    private val SEP_REGEX = Regex("""^[-=]+$""")

    private fun stripLineComments(line: String, state: CommentState): StrippedLine {
        val out = StringBuilder(line.length)
        var i = 0
        var inString = false
        var inChar = false
        var lineComment = ""

        while (i < line.length) {
            val ch = line[i]
            val next = if (i + 1 < line.length) line[i + 1] else '\u0000'

            if (state.inBlockComment) {
                if (ch == '*' && next == '/') {
                    state.inBlockComment = false
                    out.append("  ")
                    i += 2
                } else {
                    out.append(' ')
                    i += 1
                }
                continue
            }

            if (inString) {
                out.append(ch)
                if (ch == '\\' && i + 1 < line.length) {
                    out.append(next)
                    i += 2
                    continue
                }
                if (ch == '"') inString = false
                i += 1
                continue
            }

            if (inChar) {
                out.append(ch)
                if (ch == '\\' && i + 1 < line.length) {
                    out.append(next)
                    i += 2
                    continue
                }
                if (ch == '\'') inChar = false
                i += 1
                continue
            }

            when {
                ch == '"' -> {
                    inString = true
                    out.append(ch)
                    i += 1
                }
                ch == '\'' -> {
                    inChar = true
                    out.append(ch)
                    i += 1
                }
                ch == '/' && next == '/' -> {
                    lineComment = line.substring(i + 2).trim()
                    break
                }
                ch == '/' && next == '*' -> {
                    state.inBlockComment = true
                    out.append("  ")
                    i += 2
                }
                else -> {
                    out.append(ch)
                    i += 1
                }
            }
        }

        val code = out.toString()
        return StrippedLine(code, lineComment, code.trim().isEmpty())
    }

    fun tokenizeCodeLine(code: String): List<InkToken> {
        val tokens = mutableListOf<InkToken>()
        var i = 0
        while (i < code.length) {
            if (code[i].isWhitespace()) {
                i++
                continue
            }
            val start = i
            val ch = code[i]
            when (ch) {
                '"' -> {
                    i++
                    while (i < code.length) {
                        if (code[i] == '\\' && i + 1 < code.length) i += 2
                        else if (code[i] == '"') {
                            i++
                            break
                        } else i++
                    }
                    tokens.add(InkToken("string", code.substring(start, i), start, i))
                }
                '\'' -> {
                    i++
                    while (i < code.length) {
                        if (code[i] == '\\' && i + 1 < code.length) i += 2
                        else if (code[i] == '\'') {
                            i++
                            break
                        } else i++
                    }
                    tokens.add(InkToken("char", code.substring(start, i), start, i))
                }
                '(' -> {
                    var depth = 1
                    i++
                    while (i < code.length && depth > 0) {
                        if (code[i] == '(') depth++
                        else if (code[i] == ')') depth--
                        i++
                    }
                    tokens.add(InkToken("expr", code.substring(start, i), start, i))
                }
                '[', ']', '{', '}', ',', '+' -> {
                    tokens.add(InkToken("punct", ch.toString(), start, i + 1))
                    i++
                }
                else -> {
                    while (i < code.length && !code[i].isWhitespace() && code[i] !in "[]{}(),+") {
                        i++
                    }
                    tokens.add(InkToken("word", code.substring(start, i), start, i))
                }
            }
        }
        return tokens
    }

    fun parseNumericLiteral(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        var s = raw.trim()
        if (s.startsWith("#")) s = s.substring(1)
        if (HEX_REGEX.matches(s)) {
            val neg = s.startsWith("-")
            val body = if (neg) s.substring(3) else s.substring(2)
            val v = body.toLongOrNull(16) ?: return null
            return (if (neg) -v else v).toInt()
        }
        if (DEC_REGEX.matches(s)) {
            return s.toIntOrNull(10)
        }
        if (CHAR_REGEX.matches(s)) {
            val inner = s.substring(1, s.length - 1)
            return when (inner) {
                "\\n" -> 10
                "\\r" -> 13
                "\\t" -> 9
                "\\0" -> 0
                "\\\\" -> 92
                "\\'" -> 39
                else -> inner[0].code
            }
        }
        return null
    }

    fun resolveRegister(text: String?): String? {
        if (text.isNullOrEmpty()) return null
        val low = text.lowercase()
        if (InkSpecs.REGISTERS.containsKey(low)) return low
        return InkSpecs.REG_ALIASES[low]
    }

    private fun unescapeStringLength(tokenText: String): Int {
        if (tokenText.length < 2) return 1
        val inner = tokenText.substring(1, tokenText.length - 1)
        var len = 0
        var i = 0
        while (i < inner.length) {
            if (inner[i] == '\\' && i + 1 < inner.length) i++
            len++
            i++
        }
        return len + 1
    }

    private fun estimateInstructionWords(mnemonic: String, operandTokens: List<InkToken>, codeText: String): Int {
        val m = mnemonic.lowercase()
        if (InkSpecs.CORE_INSTRUCTIONS.containsKey(m)) return 1
        return when (m) {
            "lli", "mov", "clr", "subi", "not", "b", "j", "ret", "syscall", "halt", "nop" -> 1
            "movi", "and", "bne", "push", "pop" -> 2
            "call" -> 3
            "sub" -> {
                val rA = resolveRegister(operandTokens.getOrNull(0)?.text)
                val rB = resolveRegister(operandTokens.getOrNull(1)?.text)
                val rC = resolveRegister(operandTokens.getOrNull(2)?.text)
                when {
                    rA != null && rA == rB && rB == rC -> 1
                    rA != null && rA != rB && rA != rC -> 3
                    else -> 5
                }
            }
            "or" -> {
                val rA = resolveRegister(operandTokens.getOrNull(0)?.text)
                val rB = resolveRegister(operandTokens.getOrNull(1)?.text)
                val rC = resolveRegister(operandTokens.getOrNull(2)?.text)
                if (rA != null && rA != rB && rA != rC) 2 else 4
            }
            "blt", "bgt" -> 18
            "pushm", "popm" -> operandTokens.count { resolveRegister(it.text) != null } * 2
            ".space" -> {
                val v = parseNumericLiteral(operandTokens.getOrNull(0)?.text)
                if (v != null && v > 0) v else 1
            }
            ".fill" -> {
                when {
                    operandTokens.getOrNull(0)?.type == "string" -> unescapeStringLength(operandTokens[0].text)
                    codeText.contains('{') -> maxOf(1, operandTokens.count { it.type != "punct" })
                    else -> 1
                }
            }
            else -> 0
        }
    }

    fun getTokenAtPosition(lineText: String, col: Int): TokenAtPos? {
        var inString = false
        var inChar = false
        var i = 0
        while (i < lineText.length && i < col) {
            val c = lineText[i]
            if (inString) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == '"') inString = false
            } else if (inChar) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == '\'') inChar = false
            } else {
                when {
                    c == '"' -> inString = true
                    c == '\'' -> inChar = true
                    c == '/' && i + 1 < lineText.length && lineText[i + 1] == '/' -> return null
                }
            }
            i++
        }
        if (inString || inChar) return null

        fun isTokenChar(ch: Char): Boolean =
            ch in 'a'..'z' || ch in 'A'..'Z' || ch.isDigit() || ch == '_' || ch == '.' || ch == '$' || ch == '#' || ch == '-'

        var start = col.coerceIn(0, lineText.length)
        var end = start
        while (start > 0 && isTokenChar(lineText[start - 1])) start--
        while (end < lineText.length && isTokenChar(lineText[end])) end++

        if (start == end) return null
        var raw = lineText.substring(start, end)
        if (raw.endsWith(":")) {
            raw = raw.dropLast(1)
            end--
        }

        if (raw.contains('-') && parseNumericLiteral(raw) == null) {
            val rel = col - start
            val minusIdx = raw.indexOf('-')
            if (rel <= minusIdx) {
                raw = raw.substring(0, minusIdx)
                end = start + minusIdx
            } else {
                raw = raw.substring(minusIdx + 1)
                start += minusIdx + 1
            }
        }

        return if (raw.isNotEmpty()) TokenAtPos(raw, start, end) else null
    }

    fun getSignatureFromDoc(docText: String?): String {
        if (docText.isNullOrBlank()) return ""
        val firstLine = docText.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !SEP_REGEX.matches(it) }
            ?: return ""
        return firstLine.replace(Regex("^Subroutine:\\s*", RegexOption.IGNORE_CASE), "")
    }

    fun parseInkDocument(text: String, file: VirtualFile): InkParsedFile {
        val lines = text.split(Regex("\\r?\\n"))
        val commentState = CommentState()

        val globalLabels = LinkedHashMap<String, InkGlobalLabel>()
        val equConstants = LinkedHashMap<String, InkEquConstant>()
        val structs = LinkedHashMap<String, InkStruct>()
        val lineInfos = ArrayList<InkLineInfo>(lines.size)

        var currentGlobal: InkGlobalLabel? = null
        var currentStruct: InkStruct? = null
        var inFillBlock = false
        var wordOffset = 0

        fun extractDocComment(lineIdx: Int): String {
            val collected = ArrayDeque<String>()
            var j = lineIdx - 1
            while (j >= 0) {
                val trimmed = lines[j].trim()
                if (trimmed.startsWith("//")) {
                    collected.addFirst(trimmed.replace(Regex("^//\\s?"), ""))
                    j--
                } else {
                    break
                }
            }
            return if (collected.isNotEmpty()) collected.joinToString("\n") else ""
        }

        for (lineIdx in lines.indices) {
            val rawLine = lines[lineIdx]
            val (code, commentText, isBlankOrComment) = stripLineComments(rawLine, commentState)
            val tokens = tokenizeCodeLine(code)

            val info = InkLineInfo(
                lineIdx = lineIdx,
                rawLine = rawLine,
                code = code,
                commentText = commentText,
                isBlankOrComment = isBlankOrComment,
                tokens = tokens,
                parentGlobal = currentGlobal?.name,
                wordOffset = wordOffset,
                inStruct = currentStruct != null,
                inFillBlock = inFillBlock
            )

            if (tokens.isEmpty()) {
                lineInfos.add(info)
                continue
            }

            val activeStruct = currentStruct
            if (activeStruct != null) {
                var t = 0
                while (t < tokens.size) {
                    val tok = tokens[t]
                    if (tok.text == "}") {
                        activeStruct.totalSize = activeStruct.offset
                        activeStruct.endLine = lineIdx
                        currentStruct = null
                        break
                    }
                    if (tok.type == "word" && tok.text.endsWith(":")) {
                        val fieldName = tok.text.dropLast(1)
                        var fieldSize = 1
                        if (t + 1 < tokens.size) {
                            val parsed = parseNumericLiteral(tokens[t + 1].text)
                            if (parsed != null && parsed > 0) fieldSize = parsed
                        }
                        activeStruct.fields[fieldName] = InkStructField(
                            name = fieldName,
                            structName = activeStruct.name,
                            offset = activeStruct.offset,
                            size = fieldSize,
                            line = lineIdx,
                            startCol = tok.start,
                            endCol = tok.start + fieldName.length,
                            file = file
                        )
                        activeStruct.offset += fieldSize
                    }
                    t++
                }
                lineInfos.add(info)
                continue
            }

            if (inFillBlock) {
                var lineWords = 0
                for (tok in tokens) {
                    if (tok.text == "}") inFillBlock = false
                    else if (tok.type != "punct") lineWords++
                }
                info.words = lineWords
                wordOffset += lineWords
                lineInfos.add(info)
                continue
            }

            var idx = 0
            val first = tokens[0]
            if (first.type == "word" && first.text.endsWith(":") && first.text.length > 1) {
                val labelName = first.text.dropLast(1)
                if (labelName.startsWith(".")) {
                    val scopedInfo = InkScopedLabel(
                        name = labelName,
                        fullName = if (currentGlobal != null) "${currentGlobal.name}$labelName" else labelName,
                        parentGlobal = currentGlobal?.name,
                        file = file,
                        line = lineIdx,
                        startCol = first.start,
                        endCol = first.start + labelName.length,
                        wordOffset = wordOffset,
                        doc = extractDocComment(lineIdx).ifEmpty { commentText }
                    )
                    if (currentGlobal != null && !currentGlobal.scopedLabels.containsKey(labelName)) {
                        currentGlobal.scopedLabels[labelName] = scopedInfo
                    }
                    info.definedLabel = scopedInfo
                } else {
                    val globalInfo = InkGlobalLabel(
                        name = labelName,
                        file = file,
                        line = lineIdx,
                        startCol = first.start,
                        endCol = first.start + labelName.length,
                        wordOffset = wordOffset,
                        doc = extractDocComment(lineIdx),
                        inlineComment = commentText
                    )
                    if (currentGlobal != null) currentGlobal.endLine = lineIdx - 1
                    if (!globalLabels.containsKey(labelName)) globalLabels[labelName] = globalInfo
                    currentGlobal = globalInfo
                    info.parentGlobal = labelName
                    info.definedLabel = globalInfo
                }
                idx = 1
            }

            if (idx < tokens.size) {
                val mTok = tokens[idx]
                val mLow = mTok.text.lowercase()
                info.mnemonic = mLow
                info.mnemonicToken = mTok
                info.operandTokens = tokens.subList(idx + 1, tokens.size)

                when {
                    mLow == ".equ" && info.operandTokens.size >= 2 -> {
                        val eqName = info.operandTokens[0].text
                        val eqValRaw = info.operandTokens.drop(1).joinToString(" ") { it.text }
                        equConstants[eqName] = InkEquConstant(
                            name = eqName,
                            rawValue = eqValRaw,
                            numericValue = parseNumericLiteral(info.operandTokens[1].text),
                            file = file,
                            line = lineIdx,
                            startCol = info.operandTokens[0].start,
                            endCol = info.operandTokens[0].end,
                            doc = commentText.ifEmpty { extractDocComment(lineIdx) }
                        )
                    }
                    mLow == ".struct" && info.operandTokens.isNotEmpty() -> {
                        val sName = info.operandTokens[0].text
                        val sObj = InkStruct(
                            name = sName,
                            file = file,
                            line = lineIdx,
                            endLine = lineIdx,
                            startCol = info.operandTokens[0].start,
                            endCol = info.operandTokens[0].end,
                            doc = extractDocComment(lineIdx).ifEmpty { commentText }
                        )
                        structs[sName] = sObj
                        val braceIdx = info.operandTokens.indexOfFirst { it.text == "{" }
                        if (braceIdx != -1) {
                            var closedHere = false
                            for (t in (braceIdx + 1) until info.operandTokens.size) {
                                val tok = info.operandTokens[t]
                                if (tok.text == "}") {
                                    sObj.totalSize = sObj.offset
                                    sObj.endLine = lineIdx
                                    closedHere = true
                                    break
                                }
                                if (tok.type == "word" && tok.text.endsWith(":")) {
                                    val fName = tok.text.dropLast(1)
                                    var fSize = 1
                                    val nextParsed = parseNumericLiteral(info.operandTokens.getOrNull(t + 1)?.text)
                                    if (nextParsed != null && nextParsed > 0) fSize = nextParsed
                                    sObj.fields[fName] = InkStructField(
                                        name = fName,
                                        structName = sName,
                                        offset = sObj.offset,
                                        size = fSize,
                                        line = lineIdx,
                                        startCol = tok.start,
                                        endCol = tok.start + fName.length,
                                        file = file
                                    )
                                    sObj.offset += fSize
                                }
                            }
                            if (!closedHere) currentStruct = sObj
                        } else {
                            currentStruct = sObj
                        }
                    }
                    mLow == ".fill" -> {
                        if (currentGlobal != null && currentGlobal.kind == "unknown") {
                            currentGlobal.kind = "data"
                            currentGlobal.dataPreview = code.substring(mTok.start).trim()
                        }
                        if (code.contains('{') && !code.contains('}')) {
                            inFillBlock = true
                            info.words = info.operandTokens.count { it.type != "punct" }
                        } else {
                            info.words = estimateInstructionWords(mLow, info.operandTokens, code)
                        }
                    }
                    mLow == ".space" -> {
                        if (currentGlobal != null && currentGlobal.kind == "unknown") {
                            currentGlobal.kind = "data"
                            currentGlobal.dataPreview = code.substring(mTok.start).trim()
                        }
                        info.words = estimateInstructionWords(mLow, info.operandTokens, code)
                    }
                    else -> {
                        if (currentGlobal != null && currentGlobal.kind == "unknown") {
                            currentGlobal.kind = "subroutine"
                        }
                        if (mLow == "ret" && currentGlobal != null) currentGlobal.hasRet = true
                        info.words = estimateInstructionWords(mLow, info.operandTokens, code)
                    }
                }
                wordOffset += info.words
            }

            if (currentGlobal != null) currentGlobal.endLine = lineIdx
            lineInfos.add(info)
        }

        // Iterative Pass 1: Branch Relaxation
        for (pass in 0 until 16) {
            var offset = 0
            for (info in lineInfos) {
                info.wordOffset = offset
                info.definedLabel?.wordOffset = offset
                offset += info.words
            }
            wordOffset = offset

            var changed = false
            for (info in lineInfos) {
                if (info.inStruct || info.inFillBlock || info.mnemonic == null) continue
                val rSpec = RELAX_SPEC[info.mnemonic] ?: continue
                val cleanOps = info.operandTokens.filter { it.type != "punct" }
                val spec = InkSpecs.CORE_INSTRUCTIONS[info.mnemonic] ?: InkSpecs.MACRO_INSTRUCTIONS[info.mnemonic]
                val targetArg = spec?.branchTargetArg ?: continue
                val targetTok = cleanOps.getOrNull(targetArg) ?: continue
                if (targetTok.type != "word") continue

                val targetInfo: InkDefinedLabel? = if (targetTok.text.startsWith(".")) {
                    val parent = info.parentGlobal?.let { globalLabels[it] }
                    parent?.scopedLabels?.get(targetTok.text)
                } else {
                    globalLabels[targetTok.text]
                }
                if (targetInfo == null) continue

                val delta = targetInfo.wordOffset - (info.wordOffset + rSpec.base)
                info.branchDelta = delta

                if (!info.isRelaxed && (delta < -64 || delta > 63)) {
                    info.isRelaxed = true
                    info.words = rSpec.relaxed
                    changed = true
                }
            }
            if (!changed) break
        }

        return InkParsedFile(file, globalLabels, equConstants, structs, lineInfos, wordOffset, text.hashCode())
    }
}

@Service(Service.Level.PROJECT)
class InkWorkspaceIndex(private val project: Project) {
    private val cache = ConcurrentHashMap<String, InkParsedFile>()

    fun getOrParse(file: VirtualFile, text: String? = null): InkParsedFile {
        val docText = text ?: readFileText(file)
        val hash = docText.hashCode()
        val existing = cache[file.path]
        if (existing != null && existing.contentHash == hash && existing.file == file) {
            return existing
        }
        val parsed = InkParser.parseInkDocument(docText, file)
        cache[file.path] = parsed
        return parsed
    }

    fun getAllParsedFiles(includeCurrent: VirtualFile? = null, currentText: String? = null): Collection<InkParsedFile> {
        refreshWorkspaceFiles()
        if (includeCurrent != null && currentText != null) {
            getOrParse(includeCurrent, currentText)
        }
        return cache.values.filter { it.file.isValid }
    }

    fun refreshWorkspaceFiles() {
        val scope = GlobalSearchScope.projectScope(project)
        val files = FilenameIndex.getAllFilesByExt(project, "lx", scope)
        val validPaths = HashSet<String>()
        for (vf in files) {
            val p = vf.path
            if (p.contains("/node_modules/") || p.contains("/.git/") || p.contains("/build/") || p.contains("/out/")) {
                continue
            }
            validPaths.add(p)
            val text = readFileText(vf)
            val existing = cache[p]
            val hash = text.hashCode()
            if (existing == null || existing.contentHash != hash) {
                cache[p] = InkParser.parseInkDocument(text, vf)
            }
        }
        cache.keys.retainAll { it in validPaths }
    }

    fun findGlobalLabel(name: String, preferredFile: VirtualFile? = null): InkGlobalLabel? {
        if (preferredFile != null) {
            cache[preferredFile.path]?.globalLabels?.get(name)?.let { return it }
        }
        for (f in cache.values) {
            if (!f.file.isValid) continue
            f.globalLabels[name]?.let { return it }
        }
        refreshWorkspaceFiles()
        for (f in cache.values) {
            if (!f.file.isValid) continue
            f.globalLabels[name]?.let { return it }
        }
        return null
    }

    fun findEqu(name: String): InkEquConstant? {
        for (f in cache.values) {
            if (!f.file.isValid) continue
            f.equConstants[name]?.let { return it }
        }
        refreshWorkspaceFiles()
        for (f in cache.values) {
            if (!f.file.isValid) continue
            f.equConstants[name]?.let { return it }
        }
        return null
    }

    fun findStruct(name: String): InkStruct? {
        for (f in cache.values) {
            if (!f.file.isValid) continue
            f.structs[name]?.let { return it }
        }
        refreshWorkspaceFiles()
        for (f in cache.values) {
            if (!f.file.isValid) continue
            f.structs[name]?.let { return it }
        }
        return null
    }

    private fun readFileText(file: VirtualFile): String {
        val doc: Document? = FileDocumentManager.getInstance().getCachedDocument(file)
        if (doc != null) return doc.text
        return try {
            String(file.contentsToByteArray(), file.charset)
        } catch (_: Exception) {
            ""
        }
    }

    companion object {
        fun getInstance(project: Project): InkWorkspaceIndex =
            project.getService(InkWorkspaceIndex::class.java)
    }
}
