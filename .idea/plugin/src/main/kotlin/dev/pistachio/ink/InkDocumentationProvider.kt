package dev.pistachio.ink

import com.intellij.lang.documentation.AbstractDocumentationProvider
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile

class InkDocumentationProvider : AbstractDocumentationProvider() {
    override fun getCustomDocumentationElement(
        editor: Editor,
        file: PsiFile,
        contextElement: PsiElement?,
        targetOffset: Int
    ): PsiElement? {
        if (file.language != InkLanguage) return null
        return contextElement
    }

    override fun generateDoc(element: PsiElement, originalElement: PsiElement?): String? {
        val anchor = originalElement ?: element
        val file = anchor.containingFile ?: return null
        if (file.language != InkLanguage) return null
        val vf = file.virtualFile ?: return null
        val project = file.project
        val text = file.text
        val offset = anchor.textRange.startOffset

        val doc = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(vf)
        val lineIdx = if (doc != null && offset <= doc.textLength) {
            doc.getLineNumber(offset)
        } else {
            text.substring(0, offset.coerceAtMost(text.length)).count { it == '\n' }
        }
        val lineStart = if (doc != null && lineIdx < doc.lineCount) {
            doc.getLineStartOffset(lineIdx)
        } else {
            val prevNl = text.lastIndexOf('\n', (offset - 1).coerceAtLeast(0))
            if (prevNl < 0) 0 else prevNl + 1
        }
        val lineEnd = if (doc != null && lineIdx < doc.lineCount) {
            doc.getLineEndOffset(lineIdx)
        } else {
            val nextNl = text.indexOf('\n', offset)
            if (nextNl < 0) text.length else nextNl
        }

        val lineText = text.substring(lineStart, lineEnd)
        val col = (offset - lineStart).coerceIn(0, lineText.length)
        val tok = InkParser.getTokenAtPosition(lineText, col) ?: return null

        val index = InkWorkspaceIndex.getInstance(project)
        val fileData = index.getOrParse(vf, text)
        index.refreshWorkspaceFiles()
        val lineInfo = fileData.lineInfos.getOrNull(lineIdx)

        val word = tok.text
        val low = word.lowercase()
        val sb = StringBuilder()

        // 1. Core instruction
        InkSpecs.CORE_INSTRUCTIONS[low]?.let { info ->
            val sizeText = if (lineInfo?.isRelaxed == true) {
                "Auto-relaxed: <b>${lineInfo.words} words</b> on this line <i>(normally ${esc(info.size)})</i>"
            } else {
                esc(info.size)
            }
            sb.append("<b>Core Instruction</b> <code>${esc(info.syntax)}</code> <i>($sizeText)</i>")
            sb.append("<p>${renderInlineMd(info.desc)}</p>")
            return sb.toString()
        }

        // 2. Macro instruction
        InkSpecs.MACRO_INSTRUCTIONS[low]?.let { info ->
            val sizeText = if (lineInfo?.isRelaxed == true) {
                "Auto-relaxed: <b>${lineInfo.words} words</b> on this line <i>(normally ${esc(info.size)})</i>"
            } else {
                esc(info.size)
            }
            sb.append("<b>Macro Instruction</b> <code>${esc(info.syntax)}</code> <i>($sizeText)</i>")
            sb.append("<p>${renderInlineMd(info.desc)}</p>")
            if (info.expansion != null) {
                sb.append("<p><b>Hardware Expansion:</b></p><pre><code>${esc(info.expansion)}</code></pre>")
            }
            return sb.toString()
        }

        // 3. Directive
        InkSpecs.DIRECTIVES[low]?.let { info ->
            sb.append("<b>Assembler Directive</b> <code>${esc(info.syntax)}</code>")
            sb.append("<p>${renderInlineMd(info.desc)}</p>")
            return sb.toString()
        }

        // 4. Register (canonical or alias)
        InkParser.resolveRegister(low)?.let { canon ->
            val info = InkSpecs.REGISTERS[canon] ?: return@let
            sb.append("<b>Register <code>${esc(info.canonical)}</code> (<code>${esc(info.abi)}</code>)</b>")
            sb.append("<ul>")
            sb.append("<li><b>Role:</b> ${renderInlineMd(info.role)}</li>")
            sb.append("<li><b>Preservation:</b> ${renderInlineMd(info.preservation)}</li>")
            sb.append("</ul>")
            return sb.toString()
        }

        // 5. '$' Constants (.equ, .struct, magic)
        if (word.startsWith('$')) {
            val constName = word.substring(1)
            index.findEqu(constName)?.let { eq ->
                sb.append("<b>Constant <code>\$${esc(eq.name)}</code></b> = <code>${esc(eq.rawValue)}</code>")
                if (eq.numericValue != null) {
                    val u16 = eq.numericValue and 0xFFFF
                    sb.append(" <i>(hex <code>0x${u16.toString(16).uppercase().padStart(4, '0')}</code>)</i>")
                }
                sb.append("<p><i>Defined at ${esc(eq.file.name)}:${eq.line + 1}</i></p>")
                appendCleanDoc(sb, eq.doc)
                return sb.toString()
            }

            if (constName.contains('.')) {
                val parts = constName.split('.', limit = 2)
                val st = index.findStruct(parts[0])
                if (st != null) {
                    val fName = parts[1]
                    if (fName == "size") {
                        sb.append("<b>Struct Size <code>\$${esc(st.name)}.size</code></b> = <code>${st.totalSize}</code> words")
                        sb.append("<p><i>Defined at ${esc(st.file.name)}:${st.line + 1}</i></p>")
                        return sb.toString()
                    }
                    st.fields[fName]?.let { field ->
                        sb.append("<b>Struct Field <code>\$${esc(st.name)}.${esc(field.name)}</code></b>")
                        sb.append("<ul>")
                        sb.append("<li><b>Offset:</b> <code>+${field.offset}</code> (<code>[reg + \$${esc(st.name)}.${esc(field.name)}]</code>)</li>")
                        sb.append("<li><b>Field Size:</b> <code>${field.size}</code> word(s)</li>")
                        sb.append("<li><b>Total Struct Size:</b> <code>${st.totalSize}</code> words</li>")
                        sb.append("</ul>")
                        return sb.toString()
                    }
                }
            }

            InkSpecs.MAGIC_CONSTANTS[constName]?.let { m ->
                sb.append("<b>Magic Constant <code>\$${esc(constName)}</code></b>")
                sb.append("<ul>")
                sb.append("<li><b>Hex:</b> <code>${esc(m.hex)}</code></li>")
                sb.append("<li><b>Signed Decimal:</b> <code>${m.dec}</code></li>")
                sb.append("<li><b>Description:</b> ${renderInlineMd(m.desc)}</li>")
                sb.append("</ul>")
                return sb.toString()
            }
        }

        // 6. Scoped label
        if (word.startsWith('.')) {
            val parent = lineInfo?.parentGlobal?.let { fileData.globalLabels[it] }
            val scoped = parent?.scopedLabels?.get(word)
            if (scoped != null) {
                sb.append("<b>Scoped Label</b> <code>${esc(scoped.fullName)}</code> <i>(line ${scoped.line + 1}, word ${scoped.wordOffset})</i>")
                if (lineInfo.lineIdx != scoped.line) {
                    val delta = lineInfo.branchDelta
                        ?: (scoped.wordOffset - (lineInfo.wordOffset + maxOf(1, lineInfo.words)))
                    val rangeNote = when {
                        delta in -64..63 -> "within 7-bit <code>beq</code> range <code>[-64..63]</code>"
                        lineInfo.isRelaxed -> "&#9888;&#65039; <b>outside 7-bit range <code>[-64..63]</code></b> — auto-relaxed to <b>${lineInfo.words} words</b>"
                        else -> "&#9888;&#65039; <b>outside 7-bit range <code>[-64..63]</code></b>"
                    }
                    sb.append("<ul><li><b>Relative Branch Offset:</b> <code>${if (delta >= 0) "+" else ""}$delta</code> words ($rangeNote)</li></ul>")
                }
                appendCleanDoc(sb, scoped.doc)
                return sb.toString()
            }
        }

        // 7. Global label
        index.findGlobalLabel(word, vf)?.let { globalHit ->
            val kindLabel = if (globalHit.kind == "data") "Data Label" else "Subroutine / Label"
            sb.append("<b>$kindLabel</b> <code>${esc(globalHit.name)}</code> <i>(${esc(globalHit.file.name)}:${globalHit.line + 1})</i>")
            if (lineInfo?.branchDelta != null && globalHit.file.path == vf.path) {
                val delta = lineInfo.branchDelta!!
                val rangeNote = when {
                    delta in -64..63 -> "within 7-bit range <code>[-64..63]</code>"
                    lineInfo.isRelaxed -> "&#9888;&#65039; <b>outside 7-bit range <code>[-64..63]</code></b> — auto-relaxed to <b>${lineInfo.words} words</b>"
                    else -> "&#9888;&#65039; <b>outside 7-bit range <code>[-64..63]</code></b>"
                }
                sb.append("<ul><li><b>Relative Branch Offset:</b> <code>${if (delta >= 0) "+" else ""}$delta</code> words ($rangeNote)</li></ul>")
            }
            if (globalHit.dataPreview != null) {
                sb.append("<pre><code>${esc(globalHit.dataPreview!!)}</code></pre>")
            }
            appendCleanDoc(sb, globalHit.doc.ifEmpty { globalHit.inlineComment })
            return sb.toString()
        }

        // 8. Numeric literal
        InkParser.parseNumericLiteral(word)?.let { numVal ->
            val u16 = numVal and 0xFFFF
            val s16 = if (u16 >= 0x8000) u16 - 0x10000 else u16
            val hexStr = "0x${u16.toString(16).uppercase().padStart(4, '0')}"
            val binStr = u16.toString(2).padStart(16, '0').chunked(4).joinToString(" ")

            sb.append("<b>16-bit Value</b> <code>$hexStr</code>")
            sb.append("<ul>")
            if (numVal > 0xFFFF || numVal < -0x8000) {
                sb.append("<li>&#9888;&#65039; <b>Out of 16-bit range</b> (raw: <code>$numVal</code>, truncated to 16 bits)</li>")
            }
            if (s16 == u16) {
                sb.append("<li><b>Decimal:</b> <code>$u16</code> <i>(same in signed &amp; unsigned — bit 15 is <code>0</code>)</i></li>")
            } else {
                sb.append("<li><b>Signed (i16):</b> <code>$s16</code> | <b>Unsigned (u16):</b> <code>$u16</code></li>")
            }
            sb.append("<li><b>Binary:</b> <code>$binStr</code></li>")
            if (u16 in 32..126) {
                sb.append("<li><b>ASCII:</b> <code>'${esc(u16.toChar().toString())}'</code></li>")
            }
            sb.append("</ul>")
            InkSpecs.HARDWARE_KNOWN_ADDRS[u16]?.let { hw ->
                sb.append("<p><b>Hardware Mapping:</b> ${renderInlineMd(hw)}</p>")
            }
            return sb.toString()
        }

        return null
    }

    private fun appendCleanDoc(sb: StringBuilder, docText: String?) {
        if (docText.isNullOrBlank()) return
        val lines = docText.split('\n')
            .filterNot { SEP_LINE_REGEX.matches(it) }
            .toMutableList()
        while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
        while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
        if (lines.isEmpty()) return

        sb.append("<hr/>")
        if (lines.size == 1) {
            sb.append("<p>${esc(lines[0].trim())}</p>")
        } else {
            sb.append("<pre><code>${esc(lines.joinToString("\n"))}</code></pre>")
        }
    }

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    private fun renderInlineMd(raw: String): String = esc(raw)
        .replace(CODE_SPAN_REGEX) { "<code>${it.groupValues[1]}</code>" }
        .replace(BOLD_REGEX) { "<b>${it.groupValues[1]}</b>" }
        .replace(ITALIC_REGEX) { "<i>${it.groupValues[1]}</i>" }

    companion object {
        private val SEP_LINE_REGEX = Regex("""^\s*[-=*_]{3,}\s*$""")
        private val CODE_SPAN_REGEX = Regex("""`([^`]+)`""")
        private val BOLD_REGEX = Regex("""\*\*([^*]+)\*\*""")
        private val ITALIC_REGEX = Regex("""\*([^*]+)\*""")
    }
}
