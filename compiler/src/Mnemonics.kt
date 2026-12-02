package io.cuttlefish

enum class Mnemonics {
    Add, Addi, Nand, Lui, Lw, Sw, Beq, Jalr,

    // Pseudos
    Movi, Lli, Push, Pop, Pushm, Popm, Call, Ret, Syscall, Halt, Nop, Sub, Subi, Clr, Not, And, Or, Bne, Mov, Blt, Bgt, B,
    Lw32, Sw32, Movi32
}