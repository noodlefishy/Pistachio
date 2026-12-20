package dev.pistachio.ink

import com.intellij.lexer.Lexer
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.HighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.colors.TextAttributesKey.createTextAttributesKey
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.options.colors.AttributesDescriptor
import com.intellij.openapi.options.colors.ColorDescriptor
import com.intellij.openapi.options.colors.ColorSettingsPage
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.tree.IElementType
import javax.swing.Icon

object InkHighlightingColors {
    val LINE_COMMENT = createTextAttributesKey("INK_LINE_COMMENT", DefaultLanguageHighlighterColors.LINE_COMMENT)
    val BLOCK_COMMENT = createTextAttributesKey("INK_BLOCK_COMMENT", DefaultLanguageHighlighterColors.BLOCK_COMMENT)
    val STRING = createTextAttributesKey("INK_STRING", DefaultLanguageHighlighterColors.STRING)
    val CHAR = createTextAttributesKey("INK_CHAR", DefaultLanguageHighlighterColors.VALID_STRING_ESCAPE)
    val GLOBAL_LABEL = createTextAttributesKey("INK_GLOBAL_LABEL", DefaultLanguageHighlighterColors.FUNCTION_DECLARATION)
    val SCOPED_LABEL = createTextAttributesKey("INK_SCOPED_LABEL", DefaultLanguageHighlighterColors.LABEL)
    val STRUCT_FIELD = createTextAttributesKey("INK_STRUCT_FIELD", DefaultLanguageHighlighterColors.INSTANCE_FIELD)
    val DIRECTIVE = createTextAttributesKey("INK_DIRECTIVE", DefaultLanguageHighlighterColors.METADATA)
    val REGISTER = createTextAttributesKey("INK_REGISTER", DefaultLanguageHighlighterColors.INSTANCE_METHOD)
    val MAGIC_CONSTANT = createTextAttributesKey("INK_MAGIC_CONSTANT", DefaultLanguageHighlighterColors.CONSTANT)
    val USER_CONSTANT = createTextAttributesKey("INK_USER_CONSTANT", DefaultLanguageHighlighterColors.GLOBAL_VARIABLE)
    val CORE_INSTRUCTION = createTextAttributesKey("INK_CORE_INSTRUCTION", DefaultLanguageHighlighterColors.KEYWORD)
    val PSEUDO_INSTRUCTION = createTextAttributesKey("INK_PSEUDO_INSTRUCTION", DefaultLanguageHighlighterColors.KEYWORD)
    val NUMBER = createTextAttributesKey("INK_NUMBER", DefaultLanguageHighlighterColors.NUMBER)
    val OPERATOR = createTextAttributesKey("INK_OPERATOR", DefaultLanguageHighlighterColors.OPERATION_SIGN)
    val BRACKET = createTextAttributesKey("INK_BRACKET", DefaultLanguageHighlighterColors.BRACKETS)
    val IDENTIFIER = createTextAttributesKey("INK_IDENTIFIER", DefaultLanguageHighlighterColors.IDENTIFIER)
    val BAD_CHARACTER = createTextAttributesKey("INK_BAD_CHARACTER", HighlighterColors.BAD_CHARACTER)
}

class InkSyntaxHighlighter : SyntaxHighlighterBase() {
    override fun getHighlightingLexer(): Lexer = InkLexer()

    override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> = when (tokenType) {
        InkTokenTypes.LINE_COMMENT -> pack(InkHighlightingColors.LINE_COMMENT)
        InkTokenTypes.BLOCK_COMMENT -> pack(InkHighlightingColors.BLOCK_COMMENT)
        InkTokenTypes.STRING -> pack(InkHighlightingColors.STRING)
        InkTokenTypes.CHAR -> pack(InkHighlightingColors.CHAR)
        InkTokenTypes.GLOBAL_LABEL_DEF -> pack(InkHighlightingColors.GLOBAL_LABEL)
        InkTokenTypes.SCOPED_LABEL_DEF, InkTokenTypes.SCOPED_LABEL_REF -> pack(InkHighlightingColors.SCOPED_LABEL)
        InkTokenTypes.STRUCT_FIELD_DEF -> pack(InkHighlightingColors.STRUCT_FIELD)
        InkTokenTypes.DIRECTIVE -> pack(InkHighlightingColors.DIRECTIVE)
        InkTokenTypes.REGISTER -> pack(InkHighlightingColors.REGISTER)
        InkTokenTypes.MAGIC_CONSTANT -> pack(InkHighlightingColors.MAGIC_CONSTANT)
        InkTokenTypes.USER_CONSTANT -> pack(InkHighlightingColors.USER_CONSTANT)
        InkTokenTypes.CORE_INSTRUCTION -> pack(InkHighlightingColors.CORE_INSTRUCTION)
        InkTokenTypes.PSEUDO_INSTRUCTION -> pack(InkHighlightingColors.PSEUDO_INSTRUCTION)
        InkTokenTypes.HEX_NUMBER, InkTokenTypes.DEC_NUMBER -> pack(InkHighlightingColors.NUMBER)
        InkTokenTypes.OPERATOR -> pack(InkHighlightingColors.OPERATOR)
        InkTokenTypes.LBRACE, InkTokenTypes.RBRACE,
        InkTokenTypes.LBRACKET, InkTokenTypes.RBRACKET,
        InkTokenTypes.LPAREN, InkTokenTypes.RPAREN -> pack(InkHighlightingColors.BRACKET)
        InkTokenTypes.BAD_CHARACTER -> pack(InkHighlightingColors.BAD_CHARACTER)
        else -> emptyArray()
    }
}

class InkSyntaxHighlighterFactory : SyntaxHighlighterFactory() {
    override fun getSyntaxHighlighter(project: Project?, virtualFile: VirtualFile?): SyntaxHighlighter =
        InkSyntaxHighlighter()
}

class InkColorSettingsPage : ColorSettingsPage {
    private val descriptors = arrayOf(
        AttributesDescriptor("Line comment", InkHighlightingColors.LINE_COMMENT),
        AttributesDescriptor("Block comment", InkHighlightingColors.BLOCK_COMMENT),
        AttributesDescriptor("String literal", InkHighlightingColors.STRING),
        AttributesDescriptor("Character literal", InkHighlightingColors.CHAR),
        AttributesDescriptor("Global label", InkHighlightingColors.GLOBAL_LABEL),
        AttributesDescriptor("Scoped label", InkHighlightingColors.SCOPED_LABEL),
        AttributesDescriptor("Struct field", InkHighlightingColors.STRUCT_FIELD),
        AttributesDescriptor("Directive", InkHighlightingColors.DIRECTIVE),
        AttributesDescriptor("Register", InkHighlightingColors.REGISTER),
        AttributesDescriptor("Magic constant", InkHighlightingColors.MAGIC_CONSTANT),
        AttributesDescriptor("User constant", InkHighlightingColors.USER_CONSTANT),
        AttributesDescriptor("Core instruction", InkHighlightingColors.CORE_INSTRUCTION),
        AttributesDescriptor("Pseudo / macro instruction", InkHighlightingColors.PSEUDO_INSTRUCTION),
        AttributesDescriptor("Number", InkHighlightingColors.NUMBER),
        AttributesDescriptor("Operator", InkHighlightingColors.OPERATOR),
        AttributesDescriptor("Bracket", InkHighlightingColors.BRACKET)
    )

    override fun getIcon(): Icon = InkIcons.FILE
    override fun getHighlighter(): SyntaxHighlighter = InkSyntaxHighlighter()
    override fun getDemoText(): String = """
        // Ink Assembly sample
        .equ CONS_OUT 0xFF00
        .struct Node {
          val: 1
          next: 1
        }

        main:
          pushm { r7 r4 }
          movi r1 ${'$'}CONS_OUT
          movi r2 'A'
          sw r2 [r1 + #0]
          lw r4 [r1 + ${'$'}Node.val]
          add r4 r4 r0
          nand r4 r4 ${'$'}AONS
          b .done
        .done:
          popm { r7 r4 }
          halt
    """.trimIndent()

    override fun getAdditionalHighlightingTagToDescriptorMap(): Map<String, TextAttributesKey>? = null
    override fun getAttributeDescriptors(): Array<AttributesDescriptor> = descriptors
    override fun getColorDescriptors(): Array<ColorDescriptor> = ColorDescriptor.EMPTY_ARRAY
    override fun getDisplayName(): String = "Ink Assembly"
}
