package io.cuttlefish.parsing.macros

import io.cuttlefish.Instruction
import io.cuttlefish.RegisterType
import io.cuttlefish.parsing.CompilationException
import io.cuttlefish.parsing.PairRegisterToken
import io.cuttlefish.parsing.SourceLine
import io.cuttlefish.parsing.syntaxTree.Argument
import io.cuttlefish.parsing.syntaxTree.ParserContext
import io.cuttlefish.parsing.syntaxTree.Statement

class MacroLw32(
    val dest: PairRegisterToken,
    val base: RegisterType,
    val offset: Argument,
    line: Int,
    col: Int
) : Statement(line, col) {
    override val size = 2

    override fun generate(context: ParserContext, address: Short): List<Instruction> {
        val off = resolveConstant(offset, context).toInt()
        if (off !in -64..62) {
            throw CompilationException(
                "???",
                SourceLine(line, "???"),
                "lw32 offset '$off' out of range [-64..62] (needs offset and offset + 1)"
            )
        }

        val loadLo = Instruction.Lw(dest.lo, base, off.toShort())
        val loadHi = Instruction.Lw(dest.hi, base, (off + 1).toShort())

        // Load hi first if base == dest.lo so we don't clobber the pointer before the 2nd load
        return if (base == dest.lo) listOf(loadHi, loadLo) else listOf(loadLo, loadHi)
    }
}

class MacroSw32(
    val src: PairRegisterToken,
    val base: RegisterType,
    val offset: Argument,
    line: Int,
    col: Int
) : Statement(line, col) {
    override val size = 2

    override fun generate(context: ParserContext, address: Short): List<Instruction> {
        val off = resolveConstant(offset, context).toInt()
        if (off !in -64..62) {
            throw CompilationException(
                "???",
                SourceLine(line, "???"),
                "sw32 offset '$off' out of range [-64..62] (needs offset and offset + 1)"
            )
        }

        return listOf(
            Instruction.Sw(src.lo, base, off.toShort()),
            Instruction.Sw(src.hi, base, (off + 1).toShort())
        )
    }
}

class MacroMovi32(
    val dest: PairRegisterToken,
    val value: Int,
    line: Int,
    col: Int
) : Statement(line, col) {
    override val size = 4

    override fun generate(context: ParserContext, address: Short): List<Instruction> {
        val hi = (value ushr 16).toShort()
        val lo = (value and 0xFFFF).toShort()
        val hiMovi = MacroMovi(dest.hi, ImmArg(hi), line, col).apply { scope = this@MacroMovi32.scope }
        val loMovi = MacroMovi(dest.lo, ImmArg(lo), line, col).apply { scope = this@MacroMovi32.scope }
        return hiMovi.generate(context, address) +
                loMovi.generate(context, (address + 2).toShort())
    }
}