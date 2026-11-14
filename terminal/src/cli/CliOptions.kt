package io.cuttlefish.cli

import io.cuttlefish.components.Clock
import io.cuttlefish.config.EmulatorConfig
import io.cuttlefish.config.GlobalConfig
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException

data class CliFlags(
	val shouldDump: Boolean,
	val isDebug: Boolean,
	val isDebugF: Boolean,
	val isProfile: Boolean,
	val outPath: String?,
	val kernelPaths: List<String>,
	val libraryPaths: List<String>,
	val positionalArgs: List<String>
) {
	val resolvedOutPath: String get() = outPath ?: "out.bin"
	val baseName: String get() = resolvedOutPath.substringBeforeLast(".")

	companion object {
		fun parse(args: List<String>): CliFlags {
			var shouldDump = false
			var isDebug = false
			var isDebugF = false
			var isProfile = false
			var outPath: String? = null
			val kernelPaths = mutableListOf<String>()
			val libraryPaths = mutableListOf<String>()
			val positional = mutableListOf<String>()

			var i = 0
			while (i < args.size) {
				when (val arg = args[i]) {
					"--dump" -> shouldDump = true
					"--debug" -> isDebug = true
					"--debugf" -> isDebugF = true
					"--profile" -> isProfile = true
					"-o" -> {
						if (i + 1 >= args.size) throw IllegalArgumentException("Missing output path after -o")
						outPath = args[++i]
					}
					"-k" -> {
						if (i + 1 >= args.size) throw IllegalArgumentException("Missing kernel path after -k")
						kernelPaths.add(args[++i])
					}
					"-l" -> {
						if (i + 1 >= args.size) throw IllegalArgumentException("Missing library path after -l")
						libraryPaths.add(args[++i])
					}
					else -> positional.add(arg)
				}
				i++
			}

			return CliFlags(shouldDump, isDebug, isDebugF, isProfile, outPath, kernelPaths, libraryPaths, positional)
		}
	}
}

fun getFileOrThrow(path: String): File {
	val file = File(path)
	if (!file.exists()) throw FileNotFoundException("File not found: $path")
	return file
}

fun expandPaths(inputPaths: List<String>): List<String> {
	val expanded = mutableListOf<String>()
	for (path in inputPaths) {
		val file = getFileOrThrow(path)
		if (file.isDirectory) {
			file.listFiles()?.filter { it.isFile && (it.name.endsWith(".lx") || it.name.endsWith(".kar")) }
				?.sortedBy { it.name }
				?.forEach { child -> expanded.add(child.absolutePath) }
		} else {
			expanded.add(file.absolutePath)
		}
	}
	if (expanded.isEmpty()) throw IllegalArgumentException("No input files resolved from $inputPaths")
	return expanded.distinctBy { File(it).canonicalPath }
}

fun expandKernelPaths(inputPaths: List<String>): List<String> {
	val expanded = mutableListOf<String>()
	val entryPointNames = listOf("boot.lx", "kernel.lx", "v_boot.lx", "vectors.lx", "vtable.lx", "v_table.lx", "main.lx")

	for (path in inputPaths) {
		val file = getFileOrThrow(path)
		if (file.isDirectory) {
			val files = file.listFiles()?.filter { it.isFile && (it.name.endsWith(".lx") || it.name.endsWith(".kar")) } ?: emptyList()

			// Prioritize the vector table file so it is placed at physical 0x0000
			val entryFile = files.firstOrNull { it.name.lowercase() in entryPointNames }
			val otherFiles = files.filter { it != entryFile }.sortedBy { it.name }

			if (entryFile != null) expanded.add(entryFile.absolutePath)
			otherFiles.forEach { expanded.add(it.absolutePath) }
		} else {
			expanded.add(file.absolutePath)
		}
	}
	if (expanded.isEmpty()) throw IllegalArgumentException("No kernel files resolved from $inputPaths")
	return expanded.distinctBy { File(it).canonicalPath }
}

fun loadConfig() {
	val configFile = File("configurations/Emulator config.json")
	val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

	val config = if (configFile.exists()) {
		try {
			json.decodeFromString<EmulatorConfig>(configFile.readText())
		} catch (e: Exception) {
			println("[WARNING] Failed to parse emulator_config.json. Using defaults. (${e.message})")
			EmulatorConfig()
		}
	} else {
		val defaultConfig = EmulatorConfig()
		configFile.parentFile?.mkdirs()
		configFile.writeText(json.encodeToString(defaultConfig))
		defaultConfig
	}

	Clock.applyConfig(config.clock)
	GlobalConfig.debug = config.debug
}