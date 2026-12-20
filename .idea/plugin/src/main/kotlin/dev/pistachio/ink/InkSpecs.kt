package dev.pistachio.ink

data class InstructionSpec(
    val syntax: String,
    val size: String,
    val desc: String,
    val writesFirst: Boolean,
    val reads: List<Int>,
    val expansion: String? = null,
    val imm7Arg: Int? = null,
    val imm7SubArg: Int? = null,
    val imm10Arg: Int? = null,
    val memBrackets: Boolean = false,
    val branchTargetArg: Int? = null,
    val labelArg: Int? = null,
    val isRelativeHardwareBranch: Boolean = false,
    val usesStackScratch: Boolean = false
)

data class DirectiveSpec(
    val syntax: String,
    val desc: String
)

data class RegisterSpec(
    val canonical: String,
    val abi: String,
    val role: String,
    val preservation: String
)

data class MagicConstantSpec(
    val dec: Int,
    val hex: String,
    val desc: String
)

object InkSpecs {
    val CORE_INSTRUCTIONS: Map<String, InstructionSpec> = linkedMapOf(
        "add" to InstructionSpec(
            syntax = "add rA rB rC",
            size = "1 word",
            desc = "Integer addition: `rA <- rB + rC` (RRR-Type).",
            writesFirst = true,
            reads = listOf(1, 2)
        ),
        "addi" to InstructionSpec(
            syntax = "addi rA rB #imm",
            size = "1 word",
            desc = "Add 7-bit signed immediate (`-64` to `63`): `rA <- rB + imm` (RRI-Type).",
            writesFirst = true,
            reads = listOf(1),
            imm7Arg = 2
        ),
        "nand" to InstructionSpec(
            syntax = "nand rA rB rC",
            size = "1 word",
            desc = "Bitwise logical NAND: `rA <- ~(rB & rC)` (RRR-Type).",
            writesFirst = true,
            reads = listOf(1, 2)
        ),
        "lui" to InstructionSpec(
            syntax = "lui rA #imm",
            size = "1 word",
            desc = "Load Upper Immediate (10-bit unsigned `0` to `1023`): `rA <- imm << 6` (RI-Type).",
            writesFirst = true,
            reads = emptyList(),
            imm10Arg = 1
        ),
        "lw" to InstructionSpec(
            syntax = "lw rA [rB + #imm]",
            size = "1 word",
            desc = "Load 16-bit word from memory: `rA <- mem[rB + imm7]` (`-64` to `63`).",
            writesFirst = true,
            reads = listOf(1),
            imm7Arg = 2,
            memBrackets = true
        ),
        "sw" to InstructionSpec(
            syntax = "sw rA [rB + #imm]",
            size = "1 word",
            desc = "Store 16-bit word to memory: `mem[rB + imm7] <- rA` (`-64` to `63`).",
            writesFirst = false,
            reads = listOf(0, 1),
            imm7Arg = 2,
            memBrackets = true
        ),
        "beq" to InstructionSpec(
            syntax = "beq rA rB target",
            size = "1 word",
            desc = "Branch PC-relative if equal (`-64` to `63` words): `if (rA == rB) PC <- PC + 1 + offset`. Does NOT auto-relax.",
            writesFirst = false,
            reads = listOf(0, 1),
            branchTargetArg = 2,
            isRelativeHardwareBranch = true
        ),
        "jalr" to InstructionSpec(
            syntax = "jalr rA rB #imm",
            size = "1 word",
            desc = "Jump & Link Register: `rA <- PC; PC <- rB`. If `imm > 0`, triggers System Trap (`#1` halt, `#2` vSyscall, `#15` vRti).",
            writesFirst = true,
            reads = listOf(1),
            imm7Arg = 2
        )
    )

    val MACRO_INSTRUCTIONS: Map<String, InstructionSpec> = linkedMapOf(
        "movi" to InstructionSpec(
            syntax = "movi rA value",
            size = "2 words",
            expansion = "lui rA (val >> 6)\naddi rA rA (val & 0x3F)",
            desc = "Loads a full 16-bit constant, character literal, expression, or symbol address into `rA`.",
            writesFirst = true,
            reads = emptyList(),
            labelArg = 1
        ),
        "movi32" to InstructionSpec(
            syntax = "movi32 rPair value32",
            size = "4 words",
            expansion = "movi rHi (val >> 16)\nmovi rLo (val & 0xFFFF)",
            desc = "Loads a 32-bit immediate into a register pair (`r12`, `r23`, `r34`, `r45`).",
            writesFirst = true,
            reads = emptyList()
        ),
        "lw32" to InstructionSpec(
            syntax = "lw32 rPair [rB + #imm]",
            size = "2 words",
            expansion = "lw rLo [rB + imm]\nlw rHi [rB + imm + 1]",
            desc = "Loads a 32-bit word pair from memory into a register pair (`r12`, `r23`, `r34`, `r45`).",
            writesFirst = true,
            reads = listOf(1),
            memBrackets = true
        ),
        "sw32" to InstructionSpec(
            syntax = "sw32 rPair [rB + #imm]",
            size = "2 words",
            expansion = "sw rLo [rB + imm]\nsw rHi [rB + imm + 1]",
            desc = "Stores a 32-bit register pair (`r12`, `r23`, `r34`, `r45`) to memory.",
            writesFirst = false,
            reads = listOf(0, 1),
            memBrackets = true
        ),
        "lli" to InstructionSpec(
            syntax = "lli rA #imm",
            size = "1 word",
            expansion = "addi rA rA (imm & 0x3F)",
            desc = "Adds the lower 6 bits of an immediate to `rA` (meant to follow `lui`).",
            writesFirst = true,
            reads = listOf(0)
        ),
        "mov" to InstructionSpec(
            syntax = "mov rA rB",
            size = "1 word",
            expansion = "add rA rB r0",
            desc = "Copies register `rB` into `rA`.",
            writesFirst = true,
            reads = listOf(1)
        ),
        "clr" to InstructionSpec(
            syntax = "clr rA",
            size = "1 word",
            expansion = "add rA r0 r0",
            desc = "Clears register `rA` to `0x0000`.",
            writesFirst = true,
            reads = emptyList()
        ),
        "subi" to InstructionSpec(
            syntax = "subi rA rB #imm",
            size = "1 word",
            expansion = "addi rA rB -imm",
            desc = "Subtracts a 7-bit immediate (`-63` to `64`) from `rB` and stores in `rA`.",
            writesFirst = true,
            reads = listOf(1),
            imm7SubArg = 2
        ),
        "sub" to InstructionSpec(
            syntax = "sub rA rB rC",
            size = "1, 3, or 5 words",
            expansion = "Two's complement subtraction (1w if rA==rB==rC, 3w if distinct, 5w self-restoring if cumulative)",
            desc = "Performs `rA <- rB - rC` without modifying `rB` or `rC`.",
            writesFirst = true,
            reads = listOf(1, 2)
        ),
        "not" to InstructionSpec(
            syntax = "not rA rB",
            size = "1 word",
            expansion = "nand rA rB rB",
            desc = "Bitwise NOT: `rA <- ~rB`.",
            writesFirst = true,
            reads = listOf(1)
        ),
        "and" to InstructionSpec(
            syntax = "and rA rB rC",
            size = "2 words",
            expansion = "nand rA rB rC\nnand rA rA rA",
            desc = "Bitwise AND: `rA <- rB & rC`.",
            writesFirst = true,
            reads = listOf(1, 2)
        ),
        "or" to InstructionSpec(
            syntax = "or rA rB rC",
            size = "2 or 4 words",
            expansion = "Self-restoring nand sequence",
            desc = "Bitwise OR: `rA <- rB | rC`. Restores `rB` in-place.",
            writesFirst = true,
            reads = listOf(1, 2)
        ),
        "b" to InstructionSpec(
            syntax = "b target",
            size = "1 word (3w if relaxed)",
            expansion = "beq r0 r0 target (auto-relaxes to jalr trampoline if out of 7-bit range)",
            desc = "Unconditional branch to `target`.",
            writesFirst = false,
            reads = emptyList(),
            branchTargetArg = 0
        ),
        "j" to InstructionSpec(
            syntax = "j target",
            size = "1 or 3 words",
            expansion = "Unconditional jump to target",
            desc = "Unconditional jump to `target`.",
            writesFirst = false,
            reads = emptyList(),
            branchTargetArg = 0
        ),
        "bne" to InstructionSpec(
            syntax = "bne rA rB target",
            size = "2 words (4w if relaxed)",
            expansion = "beq rA rB 1\nbeq r0 r0 target",
            desc = "Branch if Not Equal (`rA != rB`). Auto-relaxes if out of 7-bit range.",
            writesFirst = false,
            reads = listOf(0, 1),
            branchTargetArg = 2
        ),
        "blt" to InstructionSpec(
            syntax = "blt rA rB target",
            size = "18 words",
            expansion = "Zero-side-effect comparison pipeline (uses r6 stack scratch)",
            desc = "Branch if Less Than (`rA < rB`). **Hazard:** Uses `r6` (`sp`) as scratch — never pass `r6` as an operand.",
            writesFirst = false,
            reads = listOf(0, 1),
            branchTargetArg = 2,
            usesStackScratch = true
        ),
        "bgt" to InstructionSpec(
            syntax = "bgt rA rB target",
            size = "18 words",
            expansion = "blt rB rA target (uses r6 stack scratch)",
            desc = "Branch if Greater Than (`rA > rB`). **Hazard:** Uses `r6` (`sp`) as scratch — never pass `r6` as an operand.",
            writesFirst = false,
            reads = listOf(0, 1),
            branchTargetArg = 2,
            usesStackScratch = true
        ),
        "push" to InstructionSpec(
            syntax = "push rA",
            size = "2 words",
            expansion = "sw rA [r6 + #0]\naddi r6 r6 #1",
            desc = "Pushes `rA` onto the ascending stack (`r6`).",
            writesFirst = false,
            reads = listOf(0)
        ),
        "pop" to InstructionSpec(
            syntax = "pop rA",
            size = "2 words",
            expansion = "addi r6 r6 #-1\nlw rA [r6 + #0]",
            desc = "Pops top of the ascending stack (`r6`) into `rA`.",
            writesFirst = true,
            reads = emptyList()
        ),
        "pushm" to InstructionSpec(
            syntax = "pushm { rA rB ... }",
            size = "2N words",
            expansion = "push rA; push rB; ...",
            desc = "Pushes multiple registers onto `r6` in left-to-right order.",
            writesFirst = false,
            reads = emptyList()
        ),
        "popm" to InstructionSpec(
            syntax = "popm { rA rB ... }",
            size = "2N words",
            expansion = "...; pop rB; pop rA",
            desc = "Pops multiple registers in **automatic reverse order** (use the same register order as `pushm`).",
            writesFirst = false,
            reads = emptyList()
        ),
        "call" to InstructionSpec(
            syntax = "call target",
            size = "3 words",
            expansion = "movi r7 target\njalr r7 r7 #0",
            desc = "Calls subroutine `target`, saving the return address in `r7` (`lr`). Clobbers `r7` unless pushed.",
            writesFirst = false,
            reads = emptyList(),
            labelArg = 0
        ),
        "ret" to InstructionSpec(
            syntax = "ret",
            size = "1 word",
            expansion = "jalr r0 r7 #0",
            desc = "Returns from subroutine using the address in `r7` (`lr`).",
            writesFirst = false,
            reads = emptyList()
        ),
        "syscall" to InstructionSpec(
            syntax = "syscall #imm",
            size = "1 word",
            expansion = "jalr r0 r0 #imm",
            desc = "Triggers a software trap / system call (`imm` in `2..63`, typically `#2` for `vSyscall`).",
            writesFirst = false,
            reads = emptyList(),
            imm7Arg = 0
        ),
        "halt" to InstructionSpec(
            syntax = "halt",
            size = "1 word",
            expansion = "jalr r0 r0 #1",
            desc = "Halts CPU execution loop (Trap `1` / `vPanic`).",
            writesFirst = false,
            reads = emptyList()
        ),
        "nop" to InstructionSpec(
            syntax = "nop",
            size = "1 word",
            expansion = "add r0 r0 r0",
            desc = "No operation (performs harmless zero-write to `r0`).",
            writesFirst = false,
            reads = emptyList()
        )
    )

    val DIRECTIVES: Map<String, DirectiveSpec> = linkedMapOf(
        ".equ" to DirectiveSpec(
            syntax = ".equ NAME value",
            desc = "Defines a compile-time constant referenced via `\$NAME`. Consumes 0 memory words. Never prefix `value` with `#`."
        ),
        ".struct" to DirectiveSpec(
            syntax = ".struct Name { field: size }",
            desc = "Defines sequential word offsets (`\$Name.field`) and total word size (`\$Name.size`). Consumes 0 memory words."
        ),
        ".space" to DirectiveSpec(
            syntax = ".space count",
            desc = "Reserves `count` zero-filled (`0x0000`) 16-bit words. Never prefix `count` with `#`."
        ),
        ".fill" to DirectiveSpec(
            syntax = ".fill value | \"text\" | { list }",
            desc = "Inserts a 16-bit word, null-terminated ASCII string, or space-separated array `{ ... }` into memory. Never prefix arguments with `#`."
        )
    )

    val REGISTERS: Map<String, RegisterSpec> = linkedMapOf(
        "r0" to RegisterSpec("r0", "zr", "Hardwired Zero (`0x0000`)", "N/A (writes ignored)"),
        "r1" to RegisterSpec("r1", "a1", "Argument 1, Primary Return Value, Syscall ID", "Caller-Saved"),
        "r2" to RegisterSpec("r2", "a2", "Argument 2, Syscall Arg 1, IPC Target PID", "Caller-Saved"),
        "r3" to RegisterSpec("r3", "a3", "Argument 3, Secondary Return (rem), Syscall Arg 2, IPC Word 0", "Caller-Saved"),
        "r4" to RegisterSpec("r4", "t1", "Scratch Register, Syscall Arg 3, IPC Word 1", "Callee-Saved *(IPC syscalls clobber)*"),
        "r5" to RegisterSpec("r5", "t2", "Scratch Register, Syscall Arg 4, IPC Word 2", "Callee-Saved *(IPC syscalls clobber)*"),
        "r6" to RegisterSpec("r6", "sp", "Ascending Stack Pointer (grows upward)", "Callee-Saved"),
        "r7" to RegisterSpec("r7", "lr", "Link Register (subroutine return address)", "Caller-Saved")
    )

    val REG_ALIASES: Map<String, String> = linkedMapOf(
        "zr" to "r0",
        "a1" to "r1",
        "rv" to "r1",
        "a2" to "r2",
        "a3" to "r3",
        "t1" to "r4",
        "t2" to "r5",
        "sp" to "r6",
        "lr" to "r7"
    )

    val MAGIC_CONSTANTS: Map<String, MagicConstantSpec> = linkedMapOf(
        "AONS" to MagicConstantSpec(-1, "0xFFFF", "All Ones — bitwise NOT mask (`nand r1 r2 \$AONS`)"),
        "SBIT" to MagicConstantSpec(-32768, "0x8000", "Sign Bit — MSB of 16-bit word (negative test)"),
        "MXIT" to MagicConstantSpec(32767, "0x7FFF", "Max Signed 15-bit Integer"),
        "UNIT" to MagicConstantSpec(1, "0x0001", "Unit Value (`1`)"),
        "M_OC" to MagicConstantSpec(-8192, "0xE000", "Opcode Mask (Bits 15..13)"),
        "M_RA" to MagicConstantSpec(7168, "0x1C00", "Register A Mask (Bits 12..10)"),
        "M_RB" to MagicConstantSpec(896, "0x0380", "Register B Mask (Bits 9..7)"),
        "M_RC" to MagicConstantSpec(7, "0x0007", "Register C Mask (Bits 2..0)"),
        "M_I7" to MagicConstantSpec(127, "0x007F", "Immediate 7-bit Mask (Bits 6..0)"),
        "M_I10" to MagicConstantSpec(1023, "0x03FF", "Immediate 10-bit Mask (Bits 9..0)"),
        "M_LB" to MagicConstantSpec(255, "0x00FF", "Lower Byte Mask (Bits 7..0)"),
        "M_UB" to MagicConstantSpec(-256, "0xFF00", "Upper Byte Mask (Bits 15..8)"),
        "S_OC" to MagicConstantSpec(13, "0x000D", "Opcode Right-Shift"),
        "S_RA" to MagicConstantSpec(10, "0x000A", "Register A Right-Shift"),
        "S_RB" to MagicConstantSpec(7, "0x0007", "Register B Right-Shift"),
        "HPLI" to MagicConstantSpec(63, "0x003F", "Highest Positive Lower Immediate (7-bit max)"),
        "LNLI" to MagicConstantSpec(-64, "0xFFC0", "Lowest Negative Lower Immediate (7-bit min)"),
        "HUI" to MagicConstantSpec(1023, "0x03FF", "Highest Upper Immediate (10-bit max for `lui`)")
    )

    val HARDWARE_KNOWN_ADDRS: Map<Int, String> = mapOf(
        0x1E00 to "LEAF Magic (`lfMagic`: `\"lx\"`)",
        0x2C00 to "JIT Synthesis Space Start (`0x2C00`–`0x2DFF`, 512 words)",
        0x2E00 to "Boot Image Window / Ramdisk (`bootMagic = 0xB0F0`)",
        0x3000 to "User Partition Space Start (`0x3000`–`0xFDFF`)",
        0xB0F0 to "Boot Image Magic (`bootMagic`)",
        0xF11E to "Pistachio-FS Superblock Magic (`dksbMagic`: `\"File Lx\"`)",
        0xFF00 to "MMIO `CONS_OUT` — Terminal Console Character Output (Write, `ablDevConsole`)",
        0xFF01 to "MMIO `CONS_IN` — Terminal Console Keyboard Input (Read, `ablDevConsole`)",
        0xFF02 to "MMIO `CONS_STAT` — Terminal Console Input Status (`1` = ready, `ablDevConsole`)",
        0xFF03 to "MMIO `DD_CTRL` — Pixastachio Display Control (`0` close, `1` open, `2` clear, `4` present)",
        0xFF04 to "MMIO `DD_WIDT` — Display Width (`64`)",
        0xFF05 to "MMIO `DD_HIGT` — Display Height (`64`)",
        0xFF06 to "MMIO `DD_STUS` — Display Status (`1` open, `0` closed)",
        0xFF07 to "MMIO `DD_X` — Display Cursor X (`0..63`)",
        0xFF08 to "MMIO `DD_Y` — Display Cursor Y (`0..63`)",
        0xFF09 to "MMIO `DD_COLR` — Display Pixel Draw Trigger & Auto-Increment X (RGB565)",
        0xFF10 to "MMIO `PIT_CTRL` — Programmable Interval Timer Control (Ring 0)",
        0xFF11 to "MMIO `PIT_RELD` — PIT Reload Interval (ms, Ring 0)",
        0xFF12 to "MMIO `PIT_CURR` — PIT Current Countdown (Ring 0)",
        0xFF13 to "MMIO `PIT_STUS` — PIT Expiry Status (Read-to-clear, Ring 0)",
        0xFF20 to "MMIO `PIC_MASK` — Interrupt Controller Mask (Ring 0)",
        0xFF21 to "MMIO `PIC_PEND` — Interrupt Controller Pending Lines (Ring 0)",
        0xFF22 to "MMIO `PIC_EOI` — Interrupt Controller End-Of-Interrupt (Ring 0)",
        0xFF23 to "MMIO `PIC_VBASE` — Interrupt Controller Vector Base (`0x0008`, Ring 0)",
        0xFF60 to "MMIO `VEC_A[0]` — SIMD Packing Accelerator Input A",
        0xFF64 to "MMIO `VEC_B[0]` — SIMD Packing Accelerator Input B",
        0xFF68 to "MMIO `VEC_CMD` — SIMD Command (`1` PADD, `2` PSUB, `3` PMUL, `4` PDOT, `5` PADD8)",
        0xFF69 to "MMIO `VEC_RES[0]` — SIMD Packing Accelerator Result",
        0xFF80 to "MMIO `DISK_SECT` — Block Storage Sector Index (`ablDevStorage`)",
        0xFF81 to "MMIO `DISK_ADDR` — Block Storage DMA RAM Target (`ablDevStorage`)",
        0xFF82 to "MMIO `DISK_COUNT` — Block Storage Sector Count (`ablDevStorage`)",
        0xFF83 to "MMIO `DISK_CMD` — Block Storage Command (`1` Read, `2` Write, `ablDevStorage`)",
        0xFF84 to "MMIO `DISK_STUS` — Block Storage Status (`Bit0` Busy, `Bit1` Err, `Bit2` Done)",
        0xFF85 to "MMIO `DISK_SCZE` — Block Storage Sector Size (`256` words)",
        0xFFE0 to "MMIO `cpuEpc` — CPU Exception Program Counter (Ring 0)",
        0xFFE1 to "MMIO `cpuPbr` — CPU Partition Base Register (Ring 0)",
        0xFFE2 to "MMIO `cpuPlr` — CPU Partition Limit Register (Ring 0)",
        0xFFE3 to "MMIO `cpuFlags` — CPU Status Flags / Interrupt Enable (Ring 0)"
    )
}
