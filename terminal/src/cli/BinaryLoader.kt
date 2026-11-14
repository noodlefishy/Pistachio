package io.cuttlefish.cli

import io.cuttlefish.linking.*
import java.io.File

data class BinaryImage(
	val baseAddress: UShort,
	val words: List<UShort>
)

data class LinkedProgram(
	val words: List<UShort>,
	val symbolMap: Map<String, UShort>
)

fun readBinaryImage(file: File): BinaryImage {
	val lines = file.readLines().filter { it.isNotBlank() }
	if (lines.isEmpty()) throw IllegalArgumentException("Binary file '${file.name}' is empty")

	val hasHeader = lines[0].startsWith("@")
	val baseAddr = if (hasHeader) lines[0].drop(1).trim().toUShort() else 0u
	val words = (if (hasHeader) lines.drop(1) else lines).map { it.trim().toUShort() }
	return BinaryImage(baseAddr, words)
}

fun linkUserSources(
	inputPaths: List<String>,
	libraryPaths: List<String> = emptyList(),
	baseAddress: UShort = 0u
): LinkedProgram {
	val expandedPaths = expandPaths(inputPaths + libraryPaths)
	val objects = expandedPaths.map { path -> ObjectExcreter(getFileOrThrow(path)).generate() }
	val linker = Linker(*objects.toTypedArray(), baseAddressUnsedRightNow = baseAddress)
	val symbolMap = linker.passOne()
	val machineCode = linker.passTwo(symbolMap).toList()
	return LinkedProgram(machineCode, symbolMap)
}

fun assembleAndLinkKernel(
	kernelSources: List<String>,
	libraryPaths: List<String> = emptyList()
): LinkedProgram {
	val kernelFiles = expandKernelPaths(kernelSources)
	val libFiles = if (libraryPaths.isEmpty()) emptyList() else expandPaths(libraryPaths)
	val allFiles = (kernelFiles + libFiles).distinctBy { File(it).canonicalPath }

	val objects = allFiles.map { ObjectExcreter(getFileOrThrow(it)).generate() }

	// Pin the first kernel file at 0x0000 (Vector Space), append others sequentially
	var currentOffset = 0
	val baseOffsets = mutableMapOf<ObjectFile, Int>()
	val globalSymbols = mutableMapOf<String, UShort>()

	for (obj in objects) {
		baseOffsets[obj] = currentOffset
		for (sym in obj.symbolTables) {
			if (sym.type == SymbolType.Export) {
				if (sym.name in globalSymbols) {
					throw IllegalStateException("Duplicate symbol in kernel link: '${sym.name}'")
				}
				globalSymbols[sym.name] = (currentOffset + sym.offset.toInt()).toUShort()
			}
		}
		currentOffset += obj.payload.size
	}

	val words = objects.flatMap { it.payload }.toMutableList()

	for (obj in objects) {
		val objBase = baseOffsets[obj]!!
		for ((relOffset, name, type) in obj.relocationTable) {
			val targetAddr = globalSymbols[name]
				?: throw LinkerException(obj.header.fileName, name, "Unresolved symbol in kernel")
			val instrIdx = objBase + relOffset.toInt()
			val currentWord = words[instrIdx]

			val patched = when (type) {
				RelocationType.ABS_16 -> targetAddr
				RelocationType.ABS_LUI -> {
					val top10 = ((targetAddr.toInt() ushr 6) and 0x3FF).toUShort()
					currentWord or top10
				}
				RelocationType.ABS_LLI -> {
					val bottom6 = (targetAddr.toInt() and 0x3F).toUShort()
					currentWord or bottom6
				}
				RelocationType.REL_7 -> {
					val offsetVal = targetAddr.toInt() - (instrIdx + 1)
					if (offsetVal !in -64..63) {
						throw IllegalStateException("Kernel branch target '$name' out of range: $offsetVal")
					}
					(currentWord.toInt() or (offsetVal and 0x7F)).toUShort()
				}
			}
			words[instrIdx] = patched
		}
	}

	return LinkedProgram(words, globalSymbols)
}