'use strict';

const vscode = require('vscode');
const path = require('path');
const {
  CORE_INSTRUCTIONS,
  MACRO_INSTRUCTIONS,
  DIRECTIVES,
  REGISTERS,
  MAGIC_CONSTANTS,
  HARDWARE_KNOWN_ADDRS,
} = require('./specs');
const { parseNumericLiteral, resolveRegister, getTokenAtPosition } = require('./parser');

function appendCleanDoc(md, docText) {
  if (!docText) return;
  const lines = docText
    .split('\n')
    .filter((l) => !/^\s*[-=*_]{3,}\s*$/.test(l));
  while (lines.length && !lines[0].trim()) lines.shift();
  while (lines.length && !lines[lines.length - 1].trim()) lines.pop();
  if (lines.length === 0) return;

  md.appendMarkdown('\n\n---\n\n');
  if (lines.length === 1) {
    md.appendText(lines[0].trim());
  } else {
    md.appendCodeblock(lines.join('\n'), 'text');
  }
}

function createHoverProvider(index) {
  return {
    provideHover(document, position) {
      const fileData = index.updateDocument(document);
      const lineInfo = fileData?.lineInfos[position.line];
      const lineText = document.lineAt(position.line).text;
      const tok = getTokenAtPosition(lineText, position.character);
      if (!tok) return null;

      const word = tok.text;
      const low = word.toLowerCase();
      const hoverRange = new vscode.Range(position.line, tok.start, position.line, tok.end);
      const md = new vscode.MarkdownString();
      md.isTrusted = true;

      if (CORE_INSTRUCTIONS[low]) {
        const info = CORE_INSTRUCTIONS[low];
        const sizeText = lineInfo?.isRelaxed
          ? `Auto-relaxed: **${lineInfo.words} words** on this line *(normally ${info.size})*`
          : info.size;
        md.appendMarkdown(`**Core Instruction** \`${info.syntax}\` *(${sizeText})*\n\n${info.desc}`);
        return new vscode.Hover(md, hoverRange);
      }

      if (MACRO_INSTRUCTIONS[low]) {
        const info = MACRO_INSTRUCTIONS[low];
        const sizeText = lineInfo?.isRelaxed
          ? `Auto-relaxed: **${lineInfo.words} words** on this line *(normally ${info.size})*`
          : info.size;
        md.appendMarkdown(`**Macro Instruction** \`${info.syntax}\` *(${sizeText})*\n\n${info.desc}`);
        md.appendMarkdown(`\n\n**Hardware Expansion:**\n\`\`\`assembly\n${info.expansion}\n\`\`\``);
        return new vscode.Hover(md, hoverRange);
      }

      if (DIRECTIVES[low]) {
        const info = DIRECTIVES[low];
        md.appendMarkdown(`**Assembler Directive** \`${info.syntax}\`\n\n${info.desc}`);
        return new vscode.Hover(md, hoverRange);
      }

      const canonReg = resolveRegister(low);
      if (canonReg) {
        const info = REGISTERS[canonReg];
        md.appendMarkdown(
          `**Register \`${info.canonical}\` (\`${info.abi}\`)**\n\n` +
          `- **Role:** ${info.role}\n` +
          `- **Preservation:** ${info.preservation}`
        );
        return new vscode.Hover(md, hoverRange);
      }

      if (word.startsWith('$')) {
        const constName = word.slice(1);
        const equ = index.findEqu(constName);
        if (equ) {
          md.appendMarkdown(`**Constant \`$${equ.name}\`** = \`${equ.rawValue}\``);
          if (equ.numericValue !== null) {
            const u16 = equ.numericValue & 0xFFFF;
            md.appendMarkdown(` *(hex \`0x${u16.toString(16).toUpperCase().padStart(4, '0')}\`)*`);
          }
          md.appendMarkdown(`\n\n*Defined at ${path.basename(equ.uri.fsPath)}:${equ.line + 1}*`);
          appendCleanDoc(md, equ.doc);
          return new vscode.Hover(md, hoverRange);
        }

        if (constName.includes('.')) {
          const [sName, fName] = constName.split('.');
          const st = index.findStruct(sName);
          if (st) {
            if (fName === 'size') {
              md.appendMarkdown(
                `**Struct Size \`$${st.name}.size\`** = \`${st.totalSize}\` words\n\n` +
                `*Defined at ${path.basename(st.uri.fsPath)}:${st.line + 1}*`
              );
              return new vscode.Hover(md, hoverRange);
            }
            const field = st.fields.get(fName);
            if (field) {
              md.appendMarkdown(
                `**Struct Field \`$${st.name}.${field.name}\`**\n\n` +
                `- **Offset:** \`+${field.offset}\` (\`[reg + $${st.name}.${field.name}]\`)\n` +
                `- **Field Size:** \`${field.size}\` word(s)\n` +
                `- **Total Struct Size:** \`${st.totalSize}\` words`
              );
              return new vscode.Hover(md, hoverRange);
            }
          }
        }

        if (MAGIC_CONSTANTS[constName]) {
          const m = MAGIC_CONSTANTS[constName];
          md.appendMarkdown(
            `**Magic Constant \`$${constName}\`**\n\n` +
            `- **Hex:** \`${m.hex}\`\n` +
            `- **Signed Decimal:** \`${m.dec}\`\n` +
            `- **Description:** ${m.desc}`
          );
          return new vscode.Hover(md, hoverRange);
        }
      }

      if (word.startsWith('.')) {
        const parent = lineInfo?.parentGlobal ? fileData.globalLabels.get(lineInfo.parentGlobal) : null;
        const scoped = parent?.scopedLabels.get(word);
        if (scoped) {
          md.appendMarkdown(`**Scoped Label** \`${scoped.fullName}\` *(line ${scoped.line + 1}, word ${scoped.wordOffset})*`);
          if (lineInfo && lineInfo.lineIdx !== scoped.line) {
            const delta = lineInfo.branchDelta !== null
              ? lineInfo.branchDelta
              : scoped.wordOffset - (lineInfo.wordOffset + Math.max(1, lineInfo.words));
            const rangeNote = delta >= -64 && delta <= 63
              ? 'within 7-bit `beq` range `[-64..63]`'
              : lineInfo.isRelaxed
                ? `⚠️ **outside 7-bit range \`[-64..63]\`** — auto-relaxed to **${lineInfo.words} words**`
                : '⚠️ **outside 7-bit range `[-64..63]`**';
            md.appendMarkdown(`\n\n- **Relative Branch Offset:** \`${delta >= 0 ? '+' : ''}${delta}\` words (${rangeNote})`);
          }
          appendCleanDoc(md, scoped.doc);
          return new vscode.Hover(md, hoverRange);
        }
      }

      const globalHit = index.findGlobalLabel(word);
      if (globalHit) {
        const kindLabel = globalHit.kind === 'data' ? 'Data Label' : 'Subroutine / Label';
        md.appendMarkdown(
          `**${kindLabel}** \`${globalHit.name}\` *(${path.basename(globalHit.uri.fsPath)}:${globalHit.line + 1})*`
        );
        if (lineInfo && lineInfo.branchDelta !== null && globalHit.uri.toString() === document.uri.toString()) {
          const delta = lineInfo.branchDelta;
          const rangeNote = delta >= -64 && delta <= 63
            ? 'within 7-bit range `[-64..63]`'
            : lineInfo.isRelaxed
              ? `⚠️ **outside 7-bit range \`[-64..63]\`** — auto-relaxed to **${lineInfo.words} words**`
              : '⚠️ **outside 7-bit range `[-64..63]`**';
          md.appendMarkdown(`\n\n- **Relative Branch Offset:** \`${delta >= 0 ? '+' : ''}${delta}\` words (${rangeNote})`);
        }
        if (globalHit.dataPreview) {
          md.appendMarkdown(`\n\n\`\`\`assembly\n${globalHit.dataPreview}\n\`\`\``);
        }
        appendCleanDoc(md, globalHit.doc || globalHit.inlineComment);
        return new vscode.Hover(md, hoverRange);
      }

      const numVal = parseNumericLiteral(word);
      if (numVal !== null) {
        const u16 = numVal & 0xFFFF;
        const s16 = u16 >= 0x8000 ? u16 - 0x10000 : u16;
        const hexStr = `0x${u16.toString(16).toUpperCase().padStart(4, '0')}`;
        const binStr = u16.toString(2).padStart(16, '0').replace(/(.{4})/g, '$1 ').trim();

        md.appendMarkdown(`**16-bit Value** \`${hexStr}\`\n\n`);
        if (numVal > 0xFFFF || numVal < -0x8000) {
          md.appendMarkdown(`- ⚠️ **Out of 16-bit range** (raw: \`${numVal}\`, truncated to 16 bits)\n`);
        }
        if (s16 === u16) {
          md.appendMarkdown(`- **Decimal:** \`${u16}\` *(same in signed & unsigned — bit 15 is \`0\`)*\n`);
        } else {
          md.appendMarkdown(`- **Signed (i16):** \`${s16}\` | **Unsigned (u16):** \`${u16}\`\n`);
        }
        md.appendMarkdown(`- **Binary:** \`${binStr}\``);
        if (u16 >= 32 && u16 <= 126) {
          md.appendMarkdown(`\n- **ASCII:** \`'${String.fromCharCode(u16)}'\``);
        }
        if (HARDWARE_KNOWN_ADDRS[u16]) {
          md.appendMarkdown(`\n\n**Hardware Mapping:** ${HARDWARE_KNOWN_ADDRS[u16]}`);
        }
        return new vscode.Hover(md, hoverRange);
      }

      return null;
    },
  };
}

module.exports = { createHoverProvider };