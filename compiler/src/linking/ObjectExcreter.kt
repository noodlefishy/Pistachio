package io.cuttlefish.linking

import io.cuttlefish.Instruction
import io.cuttlefish.backend.*
import io.cuttlefish.parsing.Parser
import java.io.*

class ObjectExcreter(
    val file: File,
    private val sharedConstants: Map<String, Short> = emptyMap(),
    private val emitWarnings: Boolean = true
) {
    fun generate(): ObjectFile {
        val parser = Parser(file, 0, sharedConstants, emitWarnings = emitWarnings)
        val instructions: List<Instruction> = parser.decode()
        val machineCode: List<UShort> = Backend.encode(instructions)
        val symbols: MutableList<SymbolTable> = mutableListOf()

        for ((name: String, address: Short) in parser.symbolTable) {
            if (!name.startsWith(".") && !name.startsWith("_")) {
                symbols += SymbolTable(name = name, type = SymbolType.Export, offset = address.toUShort())
            }
        }

        parser.imports.forEach { importName: String ->
            symbols += SymbolTable(name = importName, type = SymbolType.Import, offset = 0u)
        }

        val header = Header(
            fileName = file.absolutePath,
            sectionSize = (machineCode.size + 1).toUShort(),
            symbolCount = symbols.size.toUShort(),
            relocationCount = parser.relocations.size.toUShort(),
        )

        return ObjectFile(
            header = header,
            payload = machineCode + 0u,
            symbolTables = symbols,
            relocationTable = parser.relocations
        )
    }
}