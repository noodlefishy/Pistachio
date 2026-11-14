package io.cuttlefish

import io.cuttlefish.backend.Backend
import io.cuttlefish.components.Cpu
import io.cuttlefish.components.MemoryBus
import io.cuttlefish.components.PhysicalMemory
import io.cuttlefish.parsing.Parser
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NewFeaturesTest {

	@Test
	fun testCharEquStructExprAndPushmPopm(): Unit = runBlocking {
		val asm = $$"""
            .equ VAL_A 10
            .struct Pair {
                first: 1
                second: 1
            }

            main:
                movi r6 stack
                movi r1 'A'
                movi r2 $VAL_A
                add r1 r1 r2
                movi r4 #11
                movi r5 #22
                pushm { r4 r5 }
                clr r4
                clr r5
                popm { r4 r5 }

                movi r3 my_pair
                sw r4 [r3 + $Pair.first]
                sw r5 [r3 + $Pair.second]
                lw r2 [r3 + $Pair.second]
                halt

            my_pair: .space ($Pair.size * 2)
            stack: .space (16 * 2)
        """.trimIndent()

		val temp = File.createTempFile("ink_features", ".lx")
		temp.writeText(asm)

		val parser = Parser(temp, 0.toShort(), emitWarnings = false)
		val instructions = parser.decode()
		val code = Backend.encode(instructions)

		val bus = MemoryBus(PhysicalMemory())
		code.forEachIndexed { i, w -> bus.ram.internals[i] = w.toShort() }
		val cpu = Cpu(bus).apply { isKernelMode = true; pc = 0u }
		while (!cpu.isHalted) cpu.tick()

		assertEquals(('A'.code + 10).toShort(), cpu.registers.registerData[RegisterType.R1.ordinal])
		assertEquals(11.toShort(), cpu.registers.registerData[RegisterType.R4.ordinal])
		assertEquals(22.toShort(), cpu.registers.registerData[RegisterType.R5.ordinal])
		assertEquals(22.toShort(), cpu.registers.registerData[RegisterType.R2.ordinal])
		temp.delete()
	}

	@Test
	fun testStaticSafetyWarnings() {
		val badAsm = """
            bad_sub:
                push r4
                push r5
                mov r1 r1
                addi r1 r1 #100
                call helper
                lw r0 [r1 + #0]
                pop r4
                pop r5
                ret
                clr r2

            helper:
                ret
        """.trimIndent()

		val temp = File.createTempFile("ink_warnings", ".lx")
		temp.writeText(badAsm)
		val parser = Parser(temp, 0.toShort(), emitWarnings = false)
		parser.decode()

		val categories = parser.warnings.map { it.category }
		assertTrue("Zero-Register Write" in categories)
		assertTrue("Immediate Truncation" in categories)
		assertTrue("Lost Link Register" in categories)
		assertTrue("Redundant Instruction" in categories)
		assertTrue("LIFO Stack Order" in categories)
		assertTrue("Unreachable Code" in categories)
		temp.delete()
	}
}