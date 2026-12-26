package io.cuttlefish.stdlib

import io.cuttlefish.RegisterType
import kotlinx.coroutines.runBlocking
import kotlin.test.Test

class MathsTest : StdLibTestBase() {

    @Test
    fun multiply() {
        val [cpu, _] = runBlocking { runWithLibs("maths.lx", asm = "movi r1 7\nmovi r2 6\ncall multiply") }
        assertReg(cpu, RegisterType.R1, 42)
    }

    @Test
    fun divide() {
        val [cpu, _] = runBlocking { runWithLibs("maths.lx", asm = "movi r1 47\nmovi r2 5\ncall divide") }
        assertReg(cpu, RegisterType.R1, 9)
        assertReg(cpu, RegisterType.R3, 2)
    }

    @Test
    fun modulus() {
        val [cpu, _] = runBlocking { runWithLibs("maths.lx", asm = "movi r1 47\nmovi r2 5\ncall modulus") }
        assertReg(cpu, RegisterType.R1, 2)
    }

    @Test
    fun subtract() {
        val [cpu, _] = runBlocking { runWithLibs("maths.lx", asm = "movi r1 10\nmovi r2 25\ncall subtract") }
        assertReg(cpu, RegisterType.R1, -15)
    }

    @Test
    fun lessThan() {
        val [cpu, _] = runBlocking { runWithLibs("maths.lx", asm = "movi r1 3\nmovi r2 5\ncall lessThan") }
        assertReg(cpu, RegisterType.R1, 0x8000)
    }

    @Test
    fun random() {
        val [cpu, _] = runBlocking { runWithLibs("maths.lx", asm = "movi r1 1337\ncall random") }
        assertReg(cpu, RegisterType.R1, (1337 * 25173 + 13849) and 0xFFFF)
    }
}
