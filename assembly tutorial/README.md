# Project Calamari Fighter's Manual

> The deep-sea squids are staying ☹️. Armed with crates of yummy carrots and the **.S.S Pistachio**
> pilot Jamie must descend into the Challenger Deep.
> Unfortunately, the previous pilot left the sub's 16-bit flight computer riddled n diddled with buggy, sabotaged code.
> For documentation go to https://github.com/noodlefishy/Pistachio/wiki/ and check the **3. Ink Assembly Language** in
> the sidebar.

## How to play

Run any mission directly with the `lx` command:

```shell
`./lx -i "assembly tutorial/Act I/01 reactor.lx"`
```

If a missing hangs or fails, don't worry, use the interactive debugger to inspect registers and step though
instructions:

```shell
`./lx -i "assembly tutorial/Act I/01 reactor.lx"` --debug
```

Inside `(lx-dbg) > `:

- **`s [N]`**: Step forward N instructions.
- **`regs`**: Inspect registers `r0` until `r7`
- **`xvon [ADDR]`**: View disassembled instructions at ADDR
- **`t`**: View last instructions
- **`u [LABLE]`**: run until LABEL

## Mission Timetable

### Act I: Surface Diagnostics (0m - 500m)

- `01 reactor.lx` — The Zero Register; why won't the temperature dial stay set?
- `02 disinfect.lx` — Register Sanitation; ink contamination in `r1` and `r2`.
- `03 blender.lx` — The 7-Bit Trap; why is Pip's soup turning negative?
- `04 ballast.lx` — Buoyancy Inversion; the sub is sinking backwards.
- `05 airlock.lx` — Valve Logic; the hatch seal riddle.
- `06 constants.lx` — Nutritional Equates; standardising carrot doses.

### Act II: The Descent (500m - 1000m)

- `07 lift.lx` — The Depth Loop; overshooting target depth.
- `08 freezing.lx` — The Thermocline; negative temperature decrement loops.
- `09 hull crush.lx` — Pressure Logic; inverted comparison checks.
- `10 trampoline.lx` — The Long Jump; branch range overflow.

### Act III: Cargo & Feeding Logistics (1000m - 4000m)

- `11 ram buffer.lx` — Empty Crates; using `.space` versus `.fill`.
- `12 feed squid.lx` — The Memory Glitch; loading over cargo instead of storing.
- `13 conga line.lx` — The Infinite Squid; forgetting to step the pointer.
- `14 torpedo stack.lx` — Tube Inversion; popping stack items in the wrong order.

### Act IV: Subroutines (4000m - 8000m)

- `15 subroutines.lx` — The Runaway Thruster; forgetting to return.
- `16 nested calls.lx` — The Link Register; clobbering return addresses.
- `17 char literals.lx` — Distorted Text; character literals and console output.

### Act V: Trench Triage (8000m - 11000m)

- `18 squid struct.lx` — Medical Dossier; hardcoded versus struct offsets.
- `19 scanner.lx` — Critical Patient; walking arrays of structs.

### Act VI: Challenger Deep (11000m)

- `20 cuttlefish king.lx` — The Dark Canvas; the missing display refresh.