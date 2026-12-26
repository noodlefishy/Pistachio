package io.cuttlefish.stdlib

import io.cuttlefish.RegisterType
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class StringTest : StdLibTestBase() {

    @Test
    fun strLen() {
        val [cpu, _] = runBlocking {
            runWithLibs(
                "string.lx",
                asm = "b start\ns: .fill \"hello\"\nstart:\nmovi r1 s\ncall str_len"
            )
        }
        assertReg(cpu, RegisterType.R1, 5)
    }

    @Test
    fun strCmpEqual() {
        val [cpu, _] = runBlocking {
            runWithLibs(
                "string.lx",
                asm = "b start\na: .fill \"hi\"\ns2: .fill \"hi\"\nstart:\nmovi r1 a\nmovi r2 s2\ncall str_cmp"
            )
        }
        assertReg(cpu, RegisterType.R1, 0)
    }

    @Test
    fun strCpy() {
        val [cpu, bus] = runBlocking {
            runWithLibs(
                "string.lx",
                asm = "b start\nsrc: .fill \"hi\"\ndst: .space 8\nstart:\nmovi r1 dst\nmovi r2 src\ncall str_cpy"
            )
        }
        runBlocking {
            assertEquals("hi", readString(bus, cpu.registers.registerData[RegisterType.R1.ordinal].toInt() and 0xFFFF))
        }
    }

    @Test
    fun strCat() {
        val [cpu, bus] = runBlocking {
            runWithLibs(
                "string.lx",
                asm = """
                b start
                a: .fill "hi"
                s2: .fill "!"
                buf: .space 16
                start:
                movi r1 buf
                movi r2 a
                call str_cpy
                movi r1 buf
                movi r2 s2
                call str_cat
            """.trimIndent()
            )
        }
        runBlocking {
            assertEquals("hi!", readString(bus, cpu.registers.registerData[RegisterType.R1.ordinal].toInt() and 0xFFFF))
        }
    }
}
