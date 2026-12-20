package dev.pistachio.ink

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.completion.PrioritizedLookupElement
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.util.TextRange

class InkCompletionContributor : CompletionContributor() {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        val file = parameters.originalFile
        if (file.language != InkLanguage) return

        val vf = file.virtualFile ?: return
        val project = file.project
        val document = parameters.editor.document
        val offset = parameters.offset
        val lineIdx = document.getLineNumber(offset)
        val lineStart = document.getLineStartOffset(lineIdx)
        val linePrefix = document.getText(TextRange(lineStart, offset))

        // Suppress inside line comments (ignoring // inside strings)
        val withoutStrings = linePrefix.replace(STRING_REGEX, "")
        if (withoutStrings.contains("//")) return

        val index = InkWorkspaceIndex.getInstance(project)
        val fileData = index.getOrParse(vf, document.text)
        index.refreshWorkspaceFiles()
        val lineInfo = fileData.lineInfos.getOrNull(lineIdx)
        val parentGlobal = lineInfo?.parentGlobal?.let { fileData.globalLabels[it] }

        // 1. Constants after '$'
        val dollarMatch = DOLLAR_REGEX.find(linePrefix)
        if (dollarMatch != null) {
            val prefixResult = result.withPrefixMatcher(dollarMatch.value)
            val allFiles = index.getAllParsedFiles(vf, document.text)

            for (pf in allFiles) {
                for (eq in pf.equConstants.values) {
                    val el = LookupElementBuilder.create("\$${eq.name}")
                        .withIcon(AllIcons.Nodes.Constant)
                        .withTypeText(".equ ${eq.name} = ${eq.rawValue}", true)
                    prefixResult.addElement(PrioritizedLookupElement.withPriority(el, 100.0))
                }
                for (st in pf.structs.values) {
                    val sizeEl = LookupElementBuilder.create("\$${st.name}.size")
                        .withIcon(AllIcons.Nodes.Class)
                        .withTypeText("Struct total size = ${st.totalSize} words", true)
                    prefixResult.addElement(PrioritizedLookupElement.withPriority(sizeEl, 80.0))

                    for (field in st.fields.values) {
                        val fEl = LookupElementBuilder.create("\$${st.name}.${field.name}")
                            .withIcon(AllIcons.Nodes.Field)
                            .withTypeText("Offset +${field.offset} (${field.size} word${if (field.size > 1) "s" else ""})", true)
                        prefixResult.addElement(PrioritizedLookupElement.withPriority(fEl, 79.0 - field.offset * 0.001))
                    }
                }
            }

            for ((name, magic) in InkSpecs.MAGIC_CONSTANTS) {
                val el = LookupElementBuilder.create("\$$name")
                    .withIcon(AllIcons.Nodes.Enum)
                    .withTypeText("${magic.hex} (${magic.dec})", true)
                prefixResult.addElement(PrioritizedLookupElement.withPriority(el, 60.0))
            }
            return
        }

        // 2. Dot-prefixed tokens (scoped labels first in operand position; directives at line start)
        val dotMatch = DOT_REGEX.find(linePrefix)
        if (dotMatch != null) {
            val prefix = "." + dotMatch.groupValues[1]
            val prefixResult = result.withPrefixMatcher(prefix)
            val atLineStart = LINE_START_DOT_REGEX.matches(linePrefix)

            if (parentGlobal != null) {
                for (scoped in parentGlobal.scopedLabels.values) {
                    val el = LookupElementBuilder.create(scoped.name)
                        .withIcon(AllIcons.Nodes.Method)
                        .withTypeText("Scoped label in ${parentGlobal.name} (line ${scoped.line + 1})", true)
                    val prio = if (atLineStart) 50.0 else 120.0
                    prefixResult.addElement(PrioritizedLookupElement.withPriority(el, prio))
                }
            }

            if (atLineStart) {
                for ((dir, info) in InkSpecs.DIRECTIVES) {
                    val el = LookupElementBuilder.create(dir)
                        .withIcon(AllIcons.Nodes.Tag)
                        .withTypeText(info.syntax, true)
                    prefixResult.addElement(PrioritizedLookupElement.withPriority(el, 100.0))
                }
            }
            return
        }

        // 3. Mnemonic position
        val trimmedPrefix = linePrefix.trimStart()
        val withoutLeadingLabel = trimmedPrefix.replace(LEADING_LABEL_REGEX, "")
        val parts = withoutLeadingLabel.split(WS_REGEX)
        val isMnemonicPosition = parts.size <= 1 && !linePrefix.endsWith(' ') && !linePrefix.endsWith('\t')

        if (isMnemonicPosition) {
            for ((name, info) in InkSpecs.CORE_INSTRUCTIONS) {
                val el = LookupElementBuilder.create(name)
                    .withIcon(AllIcons.Nodes.Static)
                    .withTypeText("[Core, ${info.size}] ${info.syntax}", true)
                result.addElement(PrioritizedLookupElement.withPriority(el, 100.0))
            }
            for ((name, info) in InkSpecs.MACRO_INSTRUCTIONS) {
                val el = LookupElementBuilder.create(name)
                    .withIcon(AllIcons.Nodes.Template)
                    .withTypeText("[Macro, ${info.size}] ${info.syntax}", true)
                result.addElement(PrioritizedLookupElement.withPriority(el, 80.0))
            }
            for ((dir, info) in InkSpecs.DIRECTIVES) {
                val el = LookupElementBuilder.create(dir)
                    .withIcon(AllIcons.Nodes.Tag)
                    .withTypeText("[Directive] ${info.syntax}", true)
                result.addElement(PrioritizedLookupElement.withPriority(el, 60.0))
            }
        }

        // 4. Operand position -> Labels & Registers
        val currentMnemonic = parts.getOrNull(0)?.lowercase().orEmpty()
        val expectsLabel = currentMnemonic in LABEL_MNEMONICS || linePrefix.contains('(')

        if (parentGlobal != null) {
            for (scoped in parentGlobal.scopedLabels.values) {
                val el = LookupElementBuilder.create(scoped.name)
                    .withIcon(AllIcons.Nodes.Method)
                    .withTypeText("Local label (${parentGlobal.name}, line ${scoped.line + 1})", true)
                result.addElement(PrioritizedLookupElement.withPriority(el, if (expectsLabel) 110.0 else 40.0))
            }
        }

        val allFiles = index.getAllParsedFiles(vf, document.text)
        for (pf in allFiles) {
            val isLocalFile = pf.file.path == vf.path
            val fileLabel = if (isLocalFile) "this file" else pf.file.name
            for (lbl in pf.globalLabels.values) {
                val sig = InkParser.getSignatureFromDoc(lbl.doc)
                val detail = sig.ifEmpty {
                    val kind = if (lbl.kind == "data") lbl.dataPreview ?: "Data" else "Label"
                    "$kind ($fileLabel:${lbl.line + 1})"
                }
                val icon = if (lbl.kind == "data") AllIcons.Nodes.Variable else AllIcons.Nodes.Function
                val el = LookupElementBuilder.create(lbl.name)
                    .withIcon(icon)
                    .withTypeText(if (sig.isNotEmpty()) "$sig ($fileLabel)" else detail, true)
                val prio = when {
                    expectsLabel && isLocalFile -> 100.0
                    expectsLabel -> 90.0
                    isLocalFile -> 30.0
                    else -> 20.0
                }
                result.addElement(PrioritizedLookupElement.withPriority(el, prio))
            }
        }

        for ((reg, info) in InkSpecs.REGISTERS) {
            val el = LookupElementBuilder.create(reg)
                .withIcon(AllIcons.Nodes.Variable)
                .withTypeText("$reg (${info.abi}) — ${info.preservation}", true)
            result.addElement(PrioritizedLookupElement.withPriority(el, if (expectsLabel) 15.0 else 85.0))
        }

        for ((alias, canonical) in InkSpecs.REG_ALIASES) {
            val info = InkSpecs.REGISTERS[canonical] ?: continue
            val el = LookupElementBuilder.create(alias)
                .withIcon(AllIcons.Nodes.Variable)
                .withTypeText("Alias for $canonical — ${info.role}", true)
                .withInsertHandler { ctx: InsertionContext, _ ->
                    ctx.document.replaceString(ctx.startOffset, ctx.tailOffset, canonical)
                    ctx.editor.caretModel.moveToOffset(ctx.startOffset + canonical.length)
                }
            result.addElement(PrioritizedLookupElement.withPriority(el, 10.0))
        }
    }

    companion object {
        private val STRING_REGEX = Regex(""""(?:\\.|[^"\\])*"""")
        private val DOLLAR_REGEX = Regex("""\$([a-zA-Z0-9_.]*)$""")
        private val DOT_REGEX = Regex("""(?:^|\s|\()\.([a-zA-Z0-9_]*)$""")
        private val LINE_START_DOT_REGEX = Regex("""^\s*\.[a-zA-Z0-9_]*$""")
        private val LEADING_LABEL_REGEX = Regex("""^\.?[a-zA-Z_][a-zA-Z0-9_]*:\s*""")
        private val WS_REGEX = Regex("""\s+""")
        private val LABEL_MNEMONICS = setOf("call", "b", "j", "beq", "bne", "blt", "bgt", "movi", "movi32", "lw32", "sw32", ".fill")
    }
}
