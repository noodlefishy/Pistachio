package io.cuttlefish.stdlib

import io.cuttlefish.RegisterType
import kotlinx.coroutines.runBlocking
import kotlin.test.Test

class LogicTest : StdLibTestBase() {

    @Test
    fun shl() {
        val [cpu, _] = runBlocking { runWithLibs("maths.lx", "logic.lx", asm = "movi r1 3\nmovi r2 4\ncall shl") }
        assertReg(cpu, RegisterType.R1, 48)
    }

    @Test
    fun shr() {
        val [cpu, _] = runBlocking { runWithLibs("maths.lx", "logic.lx", asm = "movi r1 48\nmovi r2 4\ncall shr") }
        assertReg(cpu, RegisterType.R1, 3)
    }

    @Test
    fun not() {
        val [cpu, _] = runBlocking { runWithLibs("maths.lx", "logic.lx", asm = "movi r1 0x00FF\ncall not") }
        assertReg(cpu, RegisterType.R1, 0xFF00)
    }

    @Test
    fun and() {
        val [cpu, _] = runBlocking {  runWithLibs("maths.lx", "logic.lx", asm = "movi r1 0x0F0F\nmovi r2 0x00FF\ncall and") }
        assertReg(cpu, RegisterType.R1, 0x000F)
    }

    @Test
    fun or() {
        val [cpu, _] = runBlocking { runWithLibs("maths.lx", "logic.lx", asm = "movi r1 0x0F00\nmovi r2 0x000F\ncall or") }
        assertReg(cpu, RegisterType.R1, 0x0F0F)
    }

    @Test
    fun xor() {
        val [cpu, _] = runBlocking {  runWithLibs("maths.lx", "logic.lx", asm = "movi r1 0x0F0F\nmovi r2 0x00FF\ncall xor") }
        assertReg(cpu, RegisterType.R1, 0x0FF0)
    }

    @Test
    fun nor() {
        val [cpu, _] = runBlocking {  runWithLibs("maths.lx", "logic.lx", asm = "movi r1 0x0F00\nmovi r2 0x000F\ncall nor") }
        assertReg(cpu, RegisterType.R1, 0xF0F0)
    }

    @Test
    fun xnor() {
        val [cpu, _] = runBlocking {  runWithLibs("maths.lx", "logic.lx", asm = "movi r1 0x0F0F\nmovi r2 0x00FF\ncall xnor") }
        assertReg(cpu, RegisterType.R1, 0xF00F)
    }

    @Test
    fun nand() {
        val [cpu, _] = runBlocking { runWithLibs("maths.lx", "logic.lx", asm = "movi r1 0x0F0F\nmovi r2 0x00FF\ncall nand") }
        assertReg(cpu, RegisterType.R1, 0xFFF0)
    }
}
