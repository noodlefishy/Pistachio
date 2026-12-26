package io.cuttlefish.stdlib

import io.cuttlefish.RegisterType
import kotlinx.coroutines.runBlocking
import kotlin.test.Test

class MemTest : StdLibTestBase() {

    @Test
    fun memSet() {
        val [_, bus] = runBlocking {
            runWithLibs(
                "mem.lx",
                asm = "movi r1 0x2000\nmovi r2 0x1234\nmovi r3 4\ncall mem_set"
            )
        }
        for (i in 0 until 4) runBlocking { assertWord(bus, 0x2000 + i, 0x1234) }
    }

    @Test
    fun memCpy() {
        val [_, bus] = runBlocking {
            runWithLibs(
                "mem.lx",
                asm = """
                movi r1 0x2000
                movi r2 0x5678
                movi r3 4
                call mem_set
                movi r1 0x2010
                movi r2 0x2000
                movi r3 4
                call mem_cpy
            """.trimIndent()
            )
        }
        for (i in 0 until 4) runBlocking { assertWord(bus, 0x2010 + i, 0x5678) }
    }

    @Test
    fun memCmpEqual() {
        val [cpu, _] = runBlocking {
            runWithLibs(
                "mem.lx",
                asm = """
                movi r1 0x2000
                movi r2 0x1234
                movi r3 4
                call mem_set
                movi r1 0x2010
                movi r2 0x2000
                movi r3 4
                call mem_cpy
                movi r1 0x2000
                movi r2 0x2010
                movi r3 4
                call mem_cmp
            """.trimIndent()
            )
        }
        assertReg(cpu, RegisterType.R1, 0)
    }
}
