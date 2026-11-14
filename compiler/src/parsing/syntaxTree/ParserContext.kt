package io.cuttlefish.parsing.syntaxTree

import io.cuttlefish.linking.RelocationTable

data class CompilerWarning(
    val fileName: String,
    val line: Int,
    val category: String,
    val message: String
)

class ParserContext {
    val symbolTable = mutableMapOf<String, Short>()
    val constants = mutableMapOf<String, Short>()
    val dataLabels = mutableSetOf<String>()
    val imports = mutableListOf<String>()
    val relocations = mutableListOf<RelocationTable>()
    val warnings = mutableListOf<CompilerWarning>()
    var currentGlobalScope = ""
}