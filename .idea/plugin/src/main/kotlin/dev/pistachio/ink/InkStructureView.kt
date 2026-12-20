package dev.pistachio.ink

import com.intellij.icons.AllIcons
import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.structureView.StructureViewBuilder
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.StructureViewModelBase
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.smartTree.SortableTreeElement
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.PsiStructureViewFactory
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import javax.swing.Icon

class InkStructureViewFactory : PsiStructureViewFactory {
    override fun getStructureViewBuilder(psiFile: PsiFile): StructureViewBuilder {
        return object : TreeBasedStructureViewBuilder() {
            override fun createStructureViewModel(editor: Editor?): StructureViewModel =
                InkStructureViewModel(psiFile, editor)
        }
    }
}

private class InkStructureViewModel(psiFile: PsiFile, editor: Editor?) :
    StructureViewModelBase(psiFile, editor, InkStructureFileElement(psiFile))

private class InkStructureFileElement(private val psiFile: PsiFile) : StructureViewTreeElement {
    override fun getValue(): Any = psiFile

    override fun getPresentation(): ItemPresentation =
        PresentationData(psiFile.name, null, InkIcons.FILE, null)

    override fun getChildren(): Array<TreeElement> {
        val vf = psiFile.virtualFile ?: return TreeElement.EMPTY_ARRAY
        val project = psiFile.project
        val parsed = InkWorkspaceIndex.getInstance(project).getOrParse(vf, psiFile.text)
        val out = mutableListOf<TreeElement>()

        for (eq in parsed.equConstants.values) {
            out.add(
                InkSymbolTreeElement(
                    project = project,
                    file = vf,
                    line = eq.line,
                    col = eq.startCol,
                    label = "\$${eq.name}",
                    detail = eq.rawValue,
                    icon = AllIcons.Nodes.Constant,
                    childrenList = emptyList()
                )
            )
        }

        for (st in parsed.structs.values) {
            val fieldChildren = st.fields.values.map { f ->
                InkSymbolTreeElement(
                    project = project,
                    file = vf,
                    line = f.line,
                    col = f.startCol,
                    label = f.name,
                    detail = "+${f.offset} (${f.size}w)",
                    icon = AllIcons.Nodes.Field,
                    childrenList = emptyList()
                )
            }
            out.add(
                InkSymbolTreeElement(
                    project = project,
                    file = vf,
                    line = st.line,
                    col = st.startCol,
                    label = st.name,
                    detail = "${st.totalSize} words",
                    icon = AllIcons.Nodes.Class,
                    childrenList = fieldChildren
                )
            )
        }

        for (gl in parsed.globalLabels.values) {
            val scopedChildren = gl.scopedLabels.values.map { sc ->
                InkSymbolTreeElement(
                    project = project,
                    file = vf,
                    line = sc.line,
                    col = sc.startCol,
                    label = sc.name,
                    detail = "line ${sc.line + 1}",
                    icon = AllIcons.Nodes.Method,
                    childrenList = emptyList()
                )
            }
            val icon = if (gl.kind == "data") AllIcons.Nodes.Variable else AllIcons.Nodes.Function
            val detail = InkParser.getSignatureFromDoc(gl.doc).ifEmpty { gl.dataPreview.orEmpty() }
            out.add(
                InkSymbolTreeElement(
                    project = project,
                    file = vf,
                    line = gl.line,
                    col = gl.startCol,
                    label = gl.name,
                    detail = detail.ifEmpty { null },
                    icon = icon,
                    childrenList = scopedChildren
                )
            )
        }

        return out.toTypedArray()
    }

    override fun navigate(requestFocus: Boolean) = Unit
    override fun canNavigate(): Boolean = false
    override fun canNavigateToSource(): Boolean = false
}

private class InkSymbolTreeElement(
    private val project: Project,
    private val file: VirtualFile,
    private val line: Int,
    private val col: Int,
    private val label: String,
    private val detail: String?,
    private val icon: Icon,
    private val childrenList: List<TreeElement>
) : StructureViewTreeElement, SortableTreeElement {
    override fun getValue(): Any = "$label:$line:$col"
    override fun getAlphaSortKey(): String = label

    override fun getPresentation(): ItemPresentation =
        PresentationData(label, detail, icon, null)

    override fun getChildren(): Array<TreeElement> = childrenList.toTypedArray()

    override fun navigate(requestFocus: Boolean) {
        OpenFileDescriptor(project, file, line, col).navigate(requestFocus)
    }

    override fun canNavigate(): Boolean = true
    override fun canNavigateToSource(): Boolean = true
}
