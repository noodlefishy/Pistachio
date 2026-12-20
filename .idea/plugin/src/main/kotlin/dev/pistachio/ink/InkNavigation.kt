package dev.pistachio.ink

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.refactoring.rename.RenameHandler
import com.intellij.util.Processor

sealed class InkResolvedSymbol {
    abstract val targetFile: VirtualFile
    abstract val targetLine: Int
    abstract val targetStartCol: Int
    abstract val targetEndCol: Int
    abstract val word: String
    abstract val tok: TokenAtPos

    data class Equ(
        val target: InkEquConstant,
        override val word: String,
        override val tok: TokenAtPos
    ) : InkResolvedSymbol() {
        override val targetFile = target.file
        override val targetLine = target.line
        override val targetStartCol = target.startCol
        override val targetEndCol = target.endCol
    }

    data class Struct(
        val target: InkStruct,
        override val word: String,
        override val tok: TokenAtPos
    ) : InkResolvedSymbol() {
        override val targetFile = target.file
        override val targetLine = target.line
        override val targetStartCol = target.startCol
        override val targetEndCol = target.endCol
    }

    data class StructField(
        val target: InkStructField,
        val struct: InkStruct,
        override val word: String,
        override val tok: TokenAtPos
    ) : InkResolvedSymbol() {
        override val targetFile = target.file
        override val targetLine = target.line
        override val targetStartCol = target.startCol
        override val targetEndCol = target.endCol
    }

    data class Scoped(
        val target: InkScopedLabel,
        val parent: InkGlobalLabel,
        val fileData: InkParsedFile,
        override val word: String,
        override val tok: TokenAtPos
    ) : InkResolvedSymbol() {
        override val targetFile = target.file
        override val targetLine = target.line
        override val targetStartCol = target.startCol
        override val targetEndCol = target.endCol
    }

    data class Global(
        val target: InkGlobalLabel,
        override val word: String,
        override val tok: TokenAtPos
    ) : InkResolvedSymbol() {
        override val targetFile = target.file
        override val targetLine = target.line
        override val targetStartCol = target.startCol
        override val targetEndCol = target.endCol
    }
}

data class InkRefLocation(
    val file: VirtualFile,
    val line: Int,
    val startCol: Int,
    val endCol: Int
)

object InkSymbolResolver {
    fun resolveAtOffset(project: Project, vf: VirtualFile, text: String, offset: Int): InkResolvedSymbol? {
        val doc = FileDocumentManager.getInstance().getCachedDocument(vf)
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
        val word = tok.text

        val index = InkWorkspaceIndex.getInstance(project)
        val fileData = index.getOrParse(vf, text)
        index.refreshWorkspaceFiles()

        if (word.startsWith('$')) {
            val name = word.substring(1)
            index.findEqu(name)?.let { return InkResolvedSymbol.Equ(it, word, tok) }
            if (name.contains('.')) {
                val parts = name.split('.', limit = 2)
                val st = index.findStruct(parts[0])
                if (st != null) {
                    if (parts[1] == "size") return InkResolvedSymbol.Struct(st, word, tok)
                    st.fields[parts[1]]?.let { return InkResolvedSymbol.StructField(it, st, word, tok) }
                }
            }
            return null
        }

        if (word.startsWith('.')) {
            if (InkSpecs.DIRECTIVES.containsKey(word.lowercase())) return null
            val lineInfo = fileData.lineInfos.getOrNull(lineIdx)
            val parent = lineInfo?.parentGlobal?.let { fileData.globalLabels[it] } ?: return null
            val scoped = parent.scopedLabels[word] ?: return null
            return InkResolvedSymbol.Scoped(scoped, parent, fileData, word, tok)
        }

        index.findGlobalLabel(word, vf)?.let { return InkResolvedSymbol.Global(it, word, tok) }
        return null
    }

    fun findReferences(
        project: Project,
        resolved: InkResolvedSymbol,
        includeDeclaration: Boolean
    ): List<InkRefLocation> {
        val index = InkWorkspaceIndex.getInstance(project)
        val locations = ArrayList<InkRefLocation>()

        fun addFromFile(pf: InkParsedFile, regex: Regex, lineFilter: ((InkLineInfo) -> Boolean)? = null) {
            for (info in pf.lineInfos) {
                if (lineFilter != null && !lineFilter(info)) continue
                for (m in regex.findAll(info.code)) {
                    locations.add(InkRefLocation(pf.file, info.lineIdx, m.range.first, m.range.last + 1))
                }
            }
        }

        when (resolved) {
            is InkResolvedSymbol.Scoped -> {
                val esc = Regex.escape(resolved.target.name)
                val re = Regex("(?<![a-zA-Z0-9_\$])$esc(?![a-zA-Z0-9_])")
                addFromFile(resolved.fileData, re) { it.parentGlobal == resolved.parent.name }
            }
            is InkResolvedSymbol.Global -> {
                val esc = Regex.escape(resolved.target.name)
                val re = Regex("(?<![a-zA-Z0-9_.\$])$esc(?![a-zA-Z0-9_])")
                for (pf in index.getAllParsedFiles()) addFromFile(pf, re)
            }
            is InkResolvedSymbol.Equ -> {
                val esc = Regex.escape(resolved.target.name)
                val re = Regex("\\\$$esc(?![a-zA-Z0-9_])")
                for (pf in index.getAllParsedFiles()) addFromFile(pf, re)
                if (includeDeclaration) {
                    locations.add(
                        InkRefLocation(
                            resolved.target.file,
                            resolved.target.line,
                            resolved.target.startCol,
                            resolved.target.endCol
                        )
                    )
                }
            }
            is InkResolvedSymbol.StructField -> {
                val re = Regex("\\\$${Regex.escape(resolved.struct.name)}\\.${Regex.escape(resolved.target.name)}(?![a-zA-Z0-9_])")
                for (pf in index.getAllParsedFiles()) addFromFile(pf, re)
                if (includeDeclaration) {
                    locations.add(
                        InkRefLocation(
                            resolved.target.file,
                            resolved.target.line,
                            resolved.target.startCol,
                            resolved.target.endCol
                        )
                    )
                }
            }
            is InkResolvedSymbol.Struct -> {
                if (includeDeclaration) {
                    locations.add(
                        InkRefLocation(
                            resolved.target.file,
                            resolved.target.line,
                            resolved.target.startCol,
                            resolved.target.endCol
                        )
                    )
                }
            }
        }
        return locations
    }

    fun offsetForLineCol(text: String, line: Int, col: Int): Int {
        var curLine = 0
        var i = 0
        while (curLine < line && i < text.length) {
            if (text[i] == '\n') curLine++
            i++
        }
        return (i + col).coerceIn(0, text.length)
    }

    fun findPsiElementAt(project: Project, vf: VirtualFile, line: Int, col: Int): PsiElement? {
        val psiFile = PsiManager.getInstance(project).findFile(vf) ?: return null
        val text = psiFile.text
        val off = offsetForLineCol(text, line, col)
        return psiFile.findElementAt(off) ?: psiFile
    }
}

class InkGotoDeclarationHandler : GotoDeclarationHandler {
    override fun getGotoDeclarationTargets(
        sourceElement: PsiElement?,
        offset: Int,
        editor: Editor?
    ): Array<PsiElement>? {
        val file = sourceElement?.containingFile ?: return null
        if (file.language != InkLanguage) return null
        val vf = file.virtualFile ?: return null
        val project = file.project
        val text = editor?.document?.text ?: file.text
        val resolved = InkSymbolResolver.resolveAtOffset(project, vf, text, offset) ?: return null
        val target = InkSymbolResolver.findPsiElementAt(project, resolved.targetFile, resolved.targetLine, resolved.targetStartCol)
            ?: return null
        return arrayOf(target)
    }
}

class InkReferencesSearch : QueryExecutorBase<PsiReference, ReferencesSearch.SearchParameters>(true) {
    override fun processQuery(
        queryParameters: ReferencesSearch.SearchParameters,
        consumer: Processor<in PsiReference>
    ) {
        val element = queryParameters.elementToSearch
        val file = element.containingFile ?: return
        if (file.language != InkLanguage) return
        val vf = file.virtualFile ?: return
        val project = file.project
        val offset = element.textRange.startOffset
        val resolved = InkSymbolResolver.resolveAtOffset(project, vf, file.text, offset) ?: return
        val refs = InkSymbolResolver.findReferences(project, resolved, includeDeclaration = false)
        val psiManager = PsiManager.getInstance(project)

        for (loc in refs) {
            val targetPsiFile = psiManager.findFile(loc.file) ?: continue
            val text = targetPsiFile.text
            val startOff = InkSymbolResolver.offsetForLineCol(text, loc.line, loc.startCol)
            val endOff = InkSymbolResolver.offsetForLineCol(text, loc.line, loc.endCol).coerceAtLeast(startOff + 1)
            val refEl = targetPsiFile.findElementAt(startOff) ?: continue
            val relRange = TextRange(
                (startOff - refEl.textRange.startOffset).coerceAtLeast(0),
                (endOff - refEl.textRange.startOffset).coerceIn(1, refEl.textLength)
            )
            consumer.process(object : PsiReferenceBase<PsiElement>(refEl, relRange, true) {
                override fun resolve(): PsiElement = element
            })
        }
    }
}

class InkRenameHandler : RenameHandler {
    override fun isAvailableOnDataContext(dataContext: DataContext): Boolean {
        val file = CommonDataKeys.PSI_FILE.getData(dataContext) ?: return false
        if (file.language != InkLanguage) return false
        val editor = CommonDataKeys.EDITOR.getData(dataContext) ?: return false
        val vf = file.virtualFile ?: return false
        val resolved = InkSymbolResolver.resolveAtOffset(file.project, vf, editor.document.text, editor.caretModel.offset)
        return resolved != null && resolved !is InkResolvedSymbol.Struct
    }

    override fun isRenaming(dataContext: DataContext): Boolean = isAvailableOnDataContext(dataContext)

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?, dataContext: DataContext?) {
        val ed = editor ?: return
        val f = file ?: return
        if (f.language != InkLanguage) return
        val vf = f.virtualFile ?: return
        val resolved = InkSymbolResolver.resolveAtOffset(project, vf, ed.document.text, ed.caretModel.offset) ?: return
        if (resolved is InkResolvedSymbol.Struct) {
            Messages.showErrorDialog(project, "Cannot rename this symbol.", "Ink Assembly Rename")
            return
        }

        val currentName = when (resolved) {
            is InkResolvedSymbol.Equ -> resolved.target.name
            is InkResolvedSymbol.Global -> resolved.target.name
            is InkResolvedSymbol.Scoped -> resolved.target.name
            is InkResolvedSymbol.StructField -> resolved.target.name
            is InkResolvedSymbol.Struct -> return
        }

        val newName = Messages.showInputDialog(
            project,
            "Rename '${resolved.word}' to:",
            "Rename Ink Symbol",
            Messages.getQuestionIcon(),
            currentName,
            null
        )?.trim()

        if (newName.isNullOrEmpty() || newName == currentName) return

        val locs = InkSymbolResolver.findReferences(project, resolved, includeDeclaration = true)
        val byFile = locs.groupBy { it.file }

        WriteCommandAction.runWriteCommandAction(project, "Rename Ink Symbol", null, {
            val fdm = FileDocumentManager.getInstance()
            for ((targetVf, fileLocs) in byFile) {
                val doc = fdm.getDocument(targetVf) ?: continue
                // Sort descending so earlier replacements don't shift later offsets
                val sorted = fileLocs.sortedWith(compareByDescending<InkRefLocation> { it.line }.thenByDescending { it.startCol })
                for (loc in sorted) {
                    if (loc.line >= doc.lineCount) continue
                    val lineStart = doc.getLineStartOffset(loc.line)
                    val lineEnd = doc.getLineEndOffset(loc.line)
                    val startOff = (lineStart + loc.startCol).coerceIn(lineStart, lineEnd)
                    val endOff = (lineStart + loc.endCol).coerceIn(startOff, lineEnd)
                    val oldSlice = doc.getText(TextRange(startOff, endOff))

                    val replacement = when (resolved) {
                        is InkResolvedSymbol.Scoped -> if (newName.startsWith(".")) newName else ".$newName"
                        is InkResolvedSymbol.Equ -> {
                            val clean = if (newName.startsWith("$")) newName.substring(1) else newName
                            if (oldSlice.startsWith("$")) "\$$clean" else clean
                        }
                        else -> newName
                    }
                    doc.replaceString(startOff, endOff, replacement)
                }
            }
        })
    }

    override fun invoke(project: Project, elements: Array<out PsiElement>, dataContext: DataContext?) {
        val editor = dataContext?.let { CommonDataKeys.EDITOR.getData(it) }
        val file = dataContext?.let { CommonDataKeys.PSI_FILE.getData(it) } ?: elements.firstOrNull()?.containingFile
        if (editor != null && file != null) {
            invoke(project, editor, file, dataContext)
        }
    }
}
