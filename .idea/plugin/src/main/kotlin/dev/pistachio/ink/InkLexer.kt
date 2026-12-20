package dev.pistachio.ink

import com.intellij.lexer.LexerBase
import com.intellij.psi.tree.IElementType

class InkLexer : LexerBase() {
    private var buffer: CharSequence = ""
    private var startOffset = 0
    private var endOffset = 0
    private var bufferEnd = 0
    private var state = STATE_NORMAL
    private var tokenType: IElementType? = null

    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
        this.buffer = buffer
        this.startOffset = startOffset
        this.endOffset = startOffset
        this.bufferEnd = endOffset
        this.state = initialState
        advance()
    }

    override fun getState(): Int = state
    override fun getTokenType(): IElementType? = tokenType
    override fun getTokenStart(): Int = startOffset
    override fun getTokenEnd(): Int = endOffset
    override fun getBufferSequence(): CharSequence = buffer
    override fun getBufferEnd(): Int = bufferEnd

    override fun advance() {
        startOffset = endOffset
        if (startOffset >= bufferEnd) {
            tokenType = null
            return
        }

        if (state == STATE_BLOCK_COMMENT) {
            var i = startOffset
            while (i < bufferEnd) {
                if (buffer[i] == '*' && i + 1 < bufferEnd && buffer[i + 1] == '/') {
                    endOffset = i + 2
                    state = STATE_NORMAL
                    tokenType = InkTokenTypes.BLOCK_COMMENT
                    return
                }
                i++
            }
            endOffset = bufferEnd
            tokenType = InkTokenTypes.BLOCK_COMMENT
            return
        }

        val ch = buffer[startOffset]

        // Whitespace
        if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
            var i = startOffset + 1
            while (i < bufferEnd && (buffer[i] == ' ' || buffer[i] == '\t' || buffer[i] == '\r' || buffer[i] == '\n')) i++
            endOffset = i
            tokenType = InkTokenTypes.WHITE_SPACE
            return
        }

        // Line comment
        if (ch == '/' && startOffset + 1 < bufferEnd && buffer[startOffset + 1] == '/') {
            var i = startOffset + 2
            while (i < bufferEnd && buffer[i] != '\n' && buffer[i] != '\r') i++
            endOffset = i
            tokenType = InkTokenTypes.LINE_COMMENT
            return
        }

        // Block comment
        if (ch == '/' && startOffset + 1 < bufferEnd && buffer[startOffset + 1] == '*') {
            var i = startOffset + 2
            while (i < bufferEnd) {
                if (buffer[i] == '*' && i + 1 < bufferEnd && buffer[i + 1] == '/') {
                    endOffset = i + 2
                    tokenType = InkTokenTypes.BLOCK_COMMENT
                    return
                }
                i++
            }
            endOffset = bufferEnd
            state = STATE_BLOCK_COMMENT
            tokenType = InkTokenTypes.BLOCK_COMMENT
            return
        }

        // Double-quoted string
        if (ch == '"') {
            var i = startOffset + 1
            while (i < bufferEnd) {
                val c = buffer[i]
                if (c == '\\' && i + 1 < bufferEnd) {
                    i += 2
                } else if (c == '"') {
                    i++
                    break
                } else if (c == '\n') {
                    break
                } else {
                    i++
                }
            }
            endOffset = i
            tokenType = InkTokenTypes.STRING
            return
        }

        // Single-quoted char literal
        if (ch == '\'') {
            var i = startOffset + 1
            if (i < bufferEnd && buffer[i] == '\\' && i + 1 < bufferEnd) {
                i += 2
            } else if (i < bufferEnd && buffer[i] != '\'' && buffer[i] != '\n') {
                i++
            }
            if (i < bufferEnd && buffer[i] == '\'') {
                endOffset = i + 1
                tokenType = InkTokenTypes.CHAR
                return
            }
            endOffset = startOffset + 1
            tokenType = InkTokenTypes.BAD_CHARACTER
            return
        }

        // Label definitions at line start (or indented)
        val lineStartInfo = isAtLineStartOrIndent(startOffset)
        if (lineStartInfo != LINE_MID) {
            if (ch == '.' && startOffset + 1 < bufferEnd && isIdentStart(buffer[startOffset + 1])) {
                var i = startOffset + 2
                while (i < bufferEnd && isIdentPart(buffer[i])) i++
                if (i < bufferEnd && buffer[i] == ':') {
                    endOffset = i + 1
                    tokenType = InkTokenTypes.SCOPED_LABEL_DEF
                    return
                }
            } else if (isIdentStart(ch)) {
                var i = startOffset + 1
                while (i < bufferEnd && isIdentPart(buffer[i])) i++
                if (i < bufferEnd && buffer[i] == ':') {
                    endOffset = i + 1
                    tokenType = if (lineStartInfo == LINE_COL0) {
                        InkTokenTypes.GLOBAL_LABEL_DEF
                    } else {
                        InkTokenTypes.STRUCT_FIELD_DEF
                    }
                    return
                }
            }
        }

        // Directives & scoped label references starting with '.'
        if (ch == '.' && startOffset + 1 < bufferEnd && isIdentStart(buffer[startOffset + 1])) {
            var i = startOffset + 2
            while (i < bufferEnd && isIdentPart(buffer[i])) i++
            val word = buffer.subSequence(startOffset, i).toString().lowercase()
            endOffset = i
            tokenType = if (word in DIRECTIVE_WORDS) {
                InkTokenTypes.DIRECTIVE
            } else {
                InkTokenTypes.SCOPED_LABEL_REF
            }
            return
        }

        // Magic constants & user constants starting with '$'
        if (ch == '$' && startOffset + 1 < bufferEnd && isIdentStart(buffer[startOffset + 1])) {
            var i = startOffset + 2
            while (i < bufferEnd && isIdentPart(buffer[i])) i++
            val baseName = buffer.subSequence(startOffset + 1, i).toString()
            if (i < bufferEnd && buffer[i] == '.' && i + 1 < bufferEnd && isIdentStart(buffer[i + 1])) {
                var j = i + 2
                while (j < bufferEnd && isIdentPart(buffer[j])) j++
                endOffset = j
                tokenType = InkTokenTypes.USER_CONSTANT
                return
            }
            endOffset = i
            tokenType = if (baseName in MAGIC_NAMES) {
                InkTokenTypes.MAGIC_CONSTANT
            } else {
                InkTokenTypes.USER_CONSTANT
            }
            return
        }

        // Numbers: optional '#' and/or '-', then 0x... or digits
        if (ch == '#' || (ch == '-' && startOffset + 1 < bufferEnd && buffer[startOffset + 1].isDigit()) || ch.isDigit()) {
            val numEnd = matchNumber(startOffset)
            if (numEnd > startOffset) {
                val slice = buffer.subSequence(startOffset, numEnd).toString()
                endOffset = numEnd
                tokenType = if (slice.contains("0x", ignoreCase = true)) {
                    InkTokenTypes.HEX_NUMBER
                } else {
                    InkTokenTypes.DEC_NUMBER
                }
                return
            }
        }

        // Identifiers, instructions, registers
        if (isIdentStart(ch)) {
            var i = startOffset + 1
            while (i < bufferEnd && isIdentPart(buffer[i])) i++
            val word = buffer.subSequence(startOffset, i).toString().lowercase()
            endOffset = i
            tokenType = when {
                word in REGISTER_WORDS -> InkTokenTypes.REGISTER
                word in CORE_MNEMONICS -> InkTokenTypes.CORE_INSTRUCTION
                word in PSEUDO_MNEMONICS -> InkTokenTypes.PSEUDO_INSTRUCTION
                else -> InkTokenTypes.IDENTIFIER
            }
            return
        }

        // Single-character tokens
        endOffset = startOffset + 1
        tokenType = when (ch) {
            '+', '-', '*', '/' -> InkTokenTypes.OPERATOR
            '{' -> InkTokenTypes.LBRACE
            '}' -> InkTokenTypes.RBRACE
            '[' -> InkTokenTypes.LBRACKET
            ']' -> InkTokenTypes.RBRACKET
            '(' -> InkTokenTypes.LPAREN
            ')' -> InkTokenTypes.RPAREN
            ',' -> InkTokenTypes.COMMA
            ':' -> InkTokenTypes.COLON
            else -> InkTokenTypes.IDENTIFIER
        }
    }

    private fun matchNumber(pos: Int): Int {
        var i = pos
        if (i < bufferEnd && buffer[i] == '#') {
            i++
            if (i < bufferEnd && buffer[i] == '-') i++
            if (i >= bufferEnd || !buffer[i].isDigit()) return -1
        } else if (i < bufferEnd && buffer[i] == '-') {
            // Only treat '-' as part of number if previous char isn't an identifier/number
            if (pos > 0 && isIdentPart(buffer[pos - 1])) return -1
            i++
            if (i >= bufferEnd || !buffer[i].isDigit()) return -1
        }
        if (i + 1 < bufferEnd && buffer[i] == '0' && (buffer[i + 1] == 'x' || buffer[i + 1] == 'X')) {
            i += 2
            val hexStart = i
            while (i < bufferEnd && isHexDigit(buffer[i])) i++
            if (i == hexStart) return -1
            return i
        }
        val decStart = i
        while (i < bufferEnd && buffer[i].isDigit()) i++
        return if (i > decStart) i else -1
    }

    private fun isAtLineStartOrIndent(pos: Int): Int {
        if (pos == 0) return LINE_COL0
        var i = pos - 1
        var sawIndent = false
        while (i >= 0) {
            val c = buffer[i]
            if (c == '\n' || c == '\r') {
                return if (sawIndent) LINE_INDENTED else LINE_COL0
            }
            if (c == ' ' || c == '\t') {
                sawIndent = true
                i--
            } else {
                return LINE_MID
            }
        }
        return if (sawIndent) LINE_INDENTED else LINE_COL0
    }

    private fun isIdentStart(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z') || c == '_'
    private fun isIdentPart(c: Char): Boolean = isIdentStart(c) || c.isDigit()
    private fun isHexDigit(c: Char): Boolean = c.isDigit() || (c in 'a'..'f') || (c in 'A'..'F')

    companion object {
        private const val STATE_NORMAL = 0
        private const val STATE_BLOCK_COMMENT = 1

        private const val LINE_COL0 = 0
        private const val LINE_INDENTED = 1
        private const val LINE_MID = 2

        private val DIRECTIVE_WORDS = setOf(".equ", ".struct", ".fill", ".space")
        private val REGISTER_WORDS = setOf(
            "r0", "r1", "r2", "r3", "r4", "r5", "r6", "r7",
            "r12", "r23", "r34", "r45",
            "sp", "lr", "zr", "rv", "a1", "a2", "a3", "t1", "t2"
        )
        private val CORE_MNEMONICS = setOf("add", "addi", "nand", "lui", "lw", "sw", "beq", "jalr")
        private val PSEUDO_MNEMONICS = setOf(
            "movi", "movi32", "lw32", "sw32", "lli", "mov", "clr", "not", "and", "or", "sub", "subi",
            "bne", "blt", "bgt", "b", "j", "push", "pop", "pushm", "popm",
            "call", "ret", "syscall", "halt", "nop"
        )
        private val MAGIC_NAMES = setOf(
            "AONS", "SBIT", "MXIT", "UNIT",
            "M_OC", "M_RA", "M_RB", "M_RC", "M_I7", "M_I10", "M_LB", "M_UB",
            "S_OC", "S_RA", "S_RB", "HPLI", "LNLI", "HUI"
        )
    }
}
