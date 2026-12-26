package io.cuttlefish.stdlib

import io.cuttlefish.RegisterType
import io.cuttlefish.backend.Backend
import io.cuttlefish.components.Clock
import io.cuttlefish.components.Cpu
import io.cuttlefish.components.MemoryBus
import io.cuttlefish.components.PhysicalMemory
import io.cuttlefish.devices.DMAController
import io.cuttlefish.linking.RelocationType
import io.cuttlefish.parsing.Parser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.test.assertEquals

abstract class StdLibTestBase {

    protected suspend fun runWithLibs(vararg libs: String, asm: String, maxTicks: Int = 50_000): Pair<Cpu, MemoryBus> {
        val libDir = listOf(File("ink/lib"), File("../ink/lib")).firstOrNull { it.isDirectory }
            ?: error("Could not locate ink/lib from ${File(".").absolutePath}")

        val combined = buildString {
            appendLine(File(libDir, "constants.lx").readText())
            appendLine("movi r6 0xEFFF")
            appendLine(asm)
            appendLine("halt")
            for (lib in libs) {
                appendLine(File(libDir, lib).readText())
            }
        }

        val tmp = withContext(Dispatchers.IO) {
            File.createTempFile("ink_stdlib_", ".lx")
        }
        try {
            tmp.writeText(combined)
            val parser = Parser(tmp, 0.toShort())
            val machineCode = Backend.encode(parser.decode()).toMutableList()
            for (rel in parser.relocations) {
                val baseTarget = parser.symbolTable[rel.name]
                    ?: error("Unresolved symbol '${rel.name}' in stdlib test")
                val targetAddr = (baseTarget.toInt() + rel.addend.toInt()).toUShort()
                val idx = rel.offset.toInt()
                val instr = machineCode[idx]
                machineCode[idx] = when (rel.type) {
                    RelocationType.ABS_16 -> targetAddr
                    RelocationType.ABS_LUI -> instr or ((targetAddr.toInt() ushr 6) and 0x3FF).toUShort()
                    RelocationType.ABS_LLI -> instr or (targetAddr.toInt() and 0x3F).toUShort()
                    RelocationType.REL_7 -> {
                        val offset = targetAddr.toInt() - (idx + 1)
                        check(offset in -64..63) { "Branch Target Out of Range Error: $offset" }
                        instr or (offset and 0x7F).toUShort()
                    }
                }
            }

            Clock.ALU_CALCULATION_TIME = 0L
            Clock.MEMORY_READ_TIME = 0L
            Clock.MEMORY_WRITE_TIME = 0L
            Clock.REGISTER_READ_TIME = 0L
            Clock.REGISTER_WRITE_TIME = 0L
            Clock.DEVICE_CONSOLE_WRITE_TIME = 0L
            Clock.DEVICE_CONSOLE_READ_TIME = 0L

            val phys = PhysicalMemory()
            val bus = MemoryBus(phys)
            bus.attach(DMAController(bus))
            val cpu = Cpu(bus).apply {
                pbr = 0u
                isKernelMode = true
            }
            machineCode.forEachIndexed { i, word -> bus.write(i.toUShort(), word.toShort()) }
            var ticks = 0
            while (!cpu.isHalted && ticks < maxTicks) {
                cpu.tick()
                ticks++
            }
            check(cpu.isHalted) { "CPU did not halt within $maxTicks ticks" }
            return cpu to bus
        } finally {
            tmp.delete()
        }
    }

    protected fun assertReg(cpu: Cpu, reg: RegisterType, expected: Int) {
        val actual = cpu.registers.registerData[reg.ordinal].toInt() and 0xFFFF
        val exp = expected and 0xFFFF
        assertEquals(exp, actual, "Register $reg: expected 0x${exp.toString(16)}, got 0x${actual.toString(16)}")
    }

    protected suspend fun assertWord(bus: MemoryBus, addr: Int, expected: Int) {
        val actual = bus.read(addr.toUShort()).toInt() and 0xFFFF
        val exp = expected and 0xFFFF
        assertEquals(exp, actual, "Memory[0x${addr.toString(16)}]: expected 0x${exp.toString(16)}, got 0x${actual.toString(16)}")
    }

    protected suspend fun readString(bus: MemoryBus, addr: Int): String = buildString {
        var i = 0
        while (i < 256) {
            val ch = bus.read((addr + i).toUShort()).toInt() and 0xFFFF
            if (ch == 0) break
            append(ch.toChar())
            i++
        }
    }
}
