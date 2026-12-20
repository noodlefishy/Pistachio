package dev.pistachio.ink

import com.intellij.lang.ASTNode
import com.intellij.lang.folding.FoldingBuilderEx
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile

class InkFoldingBuilder : FoldingBuilderEx() {
    override fun buildFoldRegions(root: PsiElement, document: Document, quick: Boolean): Array<FoldingDescriptor> {
        val file = root as? PsiFile ?: return FoldingDescriptor.EMPTY_ARRAY
        if (file.language != InkLanguage) return FoldingDescriptor.EMPTY_ARRAY
        val vf = file.originalFile.virtualFile ?: return FoldingDescriptor.EMPTY_ARRAY
        val parsed = InkWorkspaceIndex.getInstance(file.project).getOrParse(vf, document.text)
        val descriptors = mutableListOf<FoldingDescriptor>()

        for (gl in parsed.globalLabels.values) {
            if (gl.endLine <= gl.line || gl.line >= document.lineCount) continue
            val startOff = document.getLineEndOffset(gl.line)
            val endLine = gl.endLine.coerceAtMost(document.lineCount - 1)
            val endOff = document.getLineEndOffset(endLine)
            if (endOff > startOff) {
                descriptors.add(FoldingDescriptor(root.node, TextRange(startOff, endOff)))
            }
        }

        for (st in parsed.structs.values) {
            if (st.endLine <= st.line || st.line >= document.lineCount) continue
            val startOff = document.getLineEndOffset(st.line)
            val endLine = st.endLine.coerceAtMost(document.lineCount - 1)
            val endOff = document.getLineEndOffset(endLine)
            if (endOff > startOff) {
                descriptors.add(FoldingDescriptor(root.node, TextRange(startOff, endOff)))
            }
        }

        return descriptors.toTypedArray()
    }

    override fun getPlaceholderText(node: ASTNode): String = "..."

    override fun isCollapsedByDefault(node: ASTNode): Boolean = false
}
