package dev.pistachio.ink

import com.intellij.extapi.psi.PsiFileBase
import com.intellij.lang.ASTNode
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.ParserDefinition
import com.intellij.lang.PsiBuilder
import com.intellij.lang.PsiParser
import com.intellij.lexer.Lexer
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IFileElementType
import com.intellij.psi.tree.TokenSet

class InkTokenType(debugName: String) : IElementType(debugName, InkLanguage)

object InkTokenTypes {
    @JvmField val WHITE_SPACE = TokenType.WHITE_SPACE
    @JvmField val LINE_COMMENT = InkTokenType("LINE_COMMENT")
    @JvmField val BLOCK_COMMENT = InkTokenType("BLOCK_COMMENT")
    @JvmField val STRING = InkTokenType("STRING")
    @JvmField val CHAR = InkTokenType("CHAR")
    @JvmField val GLOBAL_LABEL_DEF = InkTokenType("GLOBAL_LABEL_DEF")
    @JvmField val SCOPED_LABEL_DEF = InkTokenType("SCOPED_LABEL_DEF")
    @JvmField val STRUCT_FIELD_DEF = InkTokenType("STRUCT_FIELD_DEF")
    @JvmField val DIRECTIVE = InkTokenType("DIRECTIVE")
    @JvmField val SCOPED_LABEL_REF = InkTokenType("SCOPED_LABEL_REF")
    @JvmField val REGISTER = InkTokenType("REGISTER")
    @JvmField val MAGIC_CONSTANT = InkTokenType("MAGIC_CONSTANT")
    @JvmField val USER_CONSTANT = InkTokenType("USER_CONSTANT")
    @JvmField val CORE_INSTRUCTION = InkTokenType("CORE_INSTRUCTION")
    @JvmField val PSEUDO_INSTRUCTION = InkTokenType("PSEUDO_INSTRUCTION")
    @JvmField val HEX_NUMBER = InkTokenType("HEX_NUMBER")
    @JvmField val DEC_NUMBER = InkTokenType("DEC_NUMBER")
    @JvmField val OPERATOR = InkTokenType("OPERATOR")
    @JvmField val LBRACE = InkTokenType("LBRACE")
    @JvmField val RBRACE = InkTokenType("RBRACE")
    @JvmField val LBRACKET = InkTokenType("LBRACKET")
    @JvmField val RBRACKET = InkTokenType("RBRACKET")
    @JvmField val LPAREN = InkTokenType("LPAREN")
    @JvmField val RPAREN = InkTokenType("RPAREN")
    @JvmField val COMMA = InkTokenType("COMMA")
    @JvmField val COLON = InkTokenType("COLON")
    @JvmField val IDENTIFIER = InkTokenType("IDENTIFIER")
    @JvmField val BAD_CHARACTER = TokenType.BAD_CHARACTER

    @JvmField val COMMENTS = TokenSet.create(LINE_COMMENT, BLOCK_COMMENT)
    @JvmField val STRINGS = TokenSet.create(STRING, CHAR)
    @JvmField val WHITE_SPACES = TokenSet.create(WHITE_SPACE)
}

class InkFile(viewProvider: FileViewProvider) : PsiFileBase(viewProvider, InkLanguage) {
    override fun getFileType(): FileType = InkFileType.INSTANCE
    override fun toString(): String = "Ink Assembly File"
}

class InkParserDefinition : ParserDefinition {
    override fun createLexer(project: Project?): Lexer = InkLexer()

    override fun createParser(project: Project?): PsiParser = PsiParser { root, builder: PsiBuilder ->
        val rootMarker = builder.mark()
        while (!builder.eof()) {
            builder.advanceLexer()
        }
        rootMarker.done(root)
        builder.treeBuilt
    }

    override fun getFileNodeType(): IFileElementType = FILE

    override fun getCommentTokens(): TokenSet = InkTokenTypes.COMMENTS

    override fun getStringLiteralElements(): TokenSet = InkTokenTypes.STRINGS

    override fun createElement(node: ASTNode): PsiElement =
        throw UnsupportedOperationException("No composite PSI elements in flat Ink tree: ${node.elementType}")

    override fun createFile(viewProvider: FileViewProvider): PsiFile = InkFile(viewProvider)

    override fun spaceExistenceTypeBetweenTokens(left: ASTNode?, right: ASTNode?): ParserDefinition.SpaceRequirements =
        ParserDefinition.SpaceRequirements.MAY

    companion object {
        val FILE = IFileElementType(InkLanguage)
    }
}
