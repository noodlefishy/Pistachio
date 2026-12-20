package dev.pistachio.ink

import com.intellij.codeInsight.editorActions.SimpleTokenSetQuoteHandler
import com.intellij.codeInsight.template.TemplateActionContext
import com.intellij.codeInsight.template.TemplateContextType
import com.intellij.lang.BracePair
import com.intellij.lang.Commenter
import com.intellij.lang.PairedBraceMatcher
import com.intellij.psi.PsiFile
import com.intellij.psi.tree.IElementType

class InkCommenter : Commenter {
    override fun getLineCommentPrefix(): String = "//"
    override fun getBlockCommentPrefix(): String = "/*"
    override fun getBlockCommentSuffix(): String = "*/"
    override fun getCommentedBlockCommentPrefix(): String? = null
    override fun getCommentedBlockCommentSuffix(): String? = null
}

class InkBraceMatcher : PairedBraceMatcher {
    private val pairs = arrayOf(
        BracePair(InkTokenTypes.LBRACE, InkTokenTypes.RBRACE, true),
        BracePair(InkTokenTypes.LBRACKET, InkTokenTypes.RBRACKET, false),
        BracePair(InkTokenTypes.LPAREN, InkTokenTypes.RPAREN, false)
    )

    override fun getPairs(): Array<BracePair> = pairs
    override fun isPairedBracesAllowedBeforeType(lbraceType: IElementType, contextType: IElementType?): Boolean = true
    override fun getCodeConstructStart(file: PsiFile?, openingBraceOffset: Int): Int = openingBraceOffset
}

class InkQuoteHandler : SimpleTokenSetQuoteHandler(InkTokenTypes.STRING, InkTokenTypes.CHAR)

class InkLiveTemplateContext : TemplateContextType("Ink Assembly") {
    override fun isInContext(templateActionContext: TemplateActionContext): Boolean =
        templateActionContext.file.language == InkLanguage
}
