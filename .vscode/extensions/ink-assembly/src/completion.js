'use strict';

const vscode = require('vscode');
const path = require('path');
const {
  CORE_INSTRUCTIONS,
  MACRO_INSTRUCTIONS,
  DIRECTIVES,
  REGISTERS,
  REG_ALIASES,
  MAGIC_CONSTANTS,
} = require('./specs');
const { getSignatureFromDoc } = require('./parser');

const INSTRUCTION_SNIPPETS = {
  // Core
  add:  'add ${1:r1} ${2:r2} ${3:r3}',
  addi: 'addi ${1:r1} ${2:r2} #${3:0}',
  nand: 'nand ${1:r1} ${2:r2} ${3:r3}',
  lui:  'lui ${1:r1} #${2:0}',
  lw:   'lw ${1:r1} [${2:r2} + #${3:0}]',
  sw:   'sw ${1:r1} [${2:r2} + #${3:0}]',
  beq:  'beq ${1:r1} ${2:r2} .${3:target}',
  jalr: 'jalr ${1:r0} ${2:r7} #${3:0}',
  // Macros
  movi:    'movi ${1:r1} ${2:value}',
  lli:     'lli ${1:r1} #${2:0}',
  mov:     'mov ${1:r1} ${2:r2}',
  clr:     'clr ${1:r1}',
  subi:    'subi ${1:r1} ${2:r2} #${3:1}',
  sub:     'sub ${1:r1} ${2:r2} ${3:r3}',
  not:     'not ${1:r1} ${2:r2}',
  and:     'and ${1:r1} ${2:r2} ${3:r3}',
  or:      'or ${1:r1} ${2:r2} ${3:r3}',
  b:       'b .${1:target}',
  j:       'j .${1:target}',
  bne:     'bne ${1:r1} ${2:r2} .${3:target}',
  blt:     'blt ${1:r1} ${2:r2} .${3:target}',
  bgt:     'bgt ${1:r1} ${2:r2} .${3:target}',
  push:    'push ${1:r1}',
  pop:     'pop ${1:r1}',
  pushm:   'pushm { ${1:r7 r4 r5} }',
  popm:    'popm { ${1:r7 r4 r5} }',
  call:    'call ${1:subroutine}',
  syscall: 'syscall #${1:2}',
};

const DIRECTIVE_SNIPPETS = {
  '.equ': '.equ ${1:NAME} ${2:0x0000}',
  '.struct': '.struct ${1:Name} {\n\t${2:field}: ${3:1}\n}',
  '.fill': '.fill ${1:value}',
  '.space': '.space ${1:size}',
};

function createCompletionProvider(index) {
  return {
    provideCompletionItems(document, position) {
      const fileData = index.updateDocument(document);
      const lineInfo = fileData?.lineInfos[position.line];
      const linePrefix = document.lineAt(position.line).text.slice(0, position.character);

      if (/\/\/.*$/.test(linePrefix.replace(/"(?:\\.|[^"\\])*"/g, ''))) {
        return [];
      }

      const items = [];
      const parentGlobal = lineInfo?.parentGlobal
        ? fileData.globalLabels.get(lineInfo.parentGlobal)
        : null;

      // 1. Constants after '$'
      const dollarMatch = linePrefix.match(/\$([a-zA-Z0-9_.]*)$/);
      if (dollarMatch) {
        const replaceRange = new vscode.Range(
          position.line,
          position.character - dollarMatch[0].length,
          position.line,
          position.character
        );

        for (const eq of index.getAllEqus()) {
          const item = new vscode.CompletionItem(`$${eq.name}`, vscode.CompletionItemKind.Constant);
          item.detail = `.equ ${eq.name} = ${eq.rawValue}`;
          item.documentation = eq.doc || `Defined in ${path.basename(eq.uri.fsPath)}:${eq.line + 1}`;
          item.range = replaceRange;
          item.sortText = `0_${eq.name}`;
          items.push(item);
        }

        for (const st of index.getAllStructs()) {
          const sizeItem = new vscode.CompletionItem(`$${st.name}.size`, vscode.CompletionItemKind.Struct);
          sizeItem.detail = `Struct total size = ${st.totalSize} words`;
          sizeItem.documentation = st.doc || `Struct ${st.name}`;
          sizeItem.range = replaceRange;
          sizeItem.sortText = `1_${st.name}.size`;
          items.push(sizeItem);

          for (const field of st.fields.values()) {
            const fItem = new vscode.CompletionItem(
              `$${st.name}.${field.name}`,
              vscode.CompletionItemKind.Field
            );
            fItem.detail = `Offset +${field.offset} (${field.size} word${field.size > 1 ? 's' : ''})`;
            fItem.documentation = `Field \`${field.name}\` of struct \`${st.name}\``;
            fItem.range = replaceRange;
            fItem.sortText = `1_${st.name}.${String(field.offset).padStart(4, '0')}`;
            items.push(fItem);
          }
        }

        for (const [name, magic] of Object.entries(MAGIC_CONSTANTS)) {
          const item = new vscode.CompletionItem(`$${name}`, vscode.CompletionItemKind.EnumMember);
          item.detail = `${magic.hex} (${magic.dec})`;
          item.documentation = magic.desc;
          item.range = replaceRange;
          item.sortText = `2_${name}`;
          items.push(item);
        }

        return items;
      }

      // 2. Dot-prefixed tokens (scoped labels first in operand position; directives only at line start)
      const dotMatch = linePrefix.match(/(?:^|\s|\()\.([a-zA-Z0-9_]*)$/);
      if (dotMatch) {
        const dotStart = position.character - dotMatch[1].length - 1;
        const replaceRange = new vscode.Range(position.line, dotStart, position.line, position.character);
        const atLineStart = /^\s*\.[a-zA-Z0-9_]*$/.test(linePrefix);

        if (parentGlobal) {
          let first = true;
          for (const scoped of parentGlobal.scopedLabels.values()) {
            const item = new vscode.CompletionItem(scoped.name, vscode.CompletionItemKind.Method);
            item.detail = `Scoped label in ${parentGlobal.name} (line ${scoped.line + 1})`;
            if (scoped.doc) item.documentation = new vscode.MarkdownString(scoped.doc);
            item.range = replaceRange;
            item.sortText = `${atLineStart ? '1' : '000'}_${scoped.name}`;
            if (!atLineStart && first) {
              item.preselect = true;
              first = false;
            }
            items.push(item);
          }
        }

        if (atLineStart) {
          for (const [dir, info] of Object.entries(DIRECTIVES)) {
            const item = new vscode.CompletionItem(dir, vscode.CompletionItemKind.Keyword);
            item.detail = info.syntax;
            item.documentation = new vscode.MarkdownString(info.desc);
            if (DIRECTIVE_SNIPPETS[dir]) {
              item.insertText = new vscode.SnippetString(DIRECTIVE_SNIPPETS[dir]);
            }
            item.range = replaceRange;
            item.sortText = `0_${dir}`;
            items.push(item);
          }
        }

        return items;
      }

      // 3. Mnemonic position
      const trimmedPrefix = linePrefix.trimStart();
      const withoutLeadingLabel = trimmedPrefix.replace(/^\.?[a-zA-Z_][a-zA-Z0-9_]*:\s*/, '');
      const parts = withoutLeadingLabel.split(/\s+/);
      const isMnemonicPosition = parts.length <= 1 && !linePrefix.endsWith(' ') && !linePrefix.endsWith('\t');

      if (isMnemonicPosition) {
        for (const [name, info] of Object.entries(CORE_INSTRUCTIONS)) {
          const item = new vscode.CompletionItem(name, vscode.CompletionItemKind.Keyword);
          item.detail = `[Core, ${info.size}] ${info.syntax}`;
          item.documentation = new vscode.MarkdownString(info.desc);
          if (INSTRUCTION_SNIPPETS[name]) {
            item.insertText = new vscode.SnippetString(INSTRUCTION_SNIPPETS[name]);
          }
          item.sortText = `0_${name}`;
          items.push(item);
        }
        for (const [name, info] of Object.entries(MACRO_INSTRUCTIONS)) {
          const item = new vscode.CompletionItem(name, vscode.CompletionItemKind.Snippet);
          item.detail = `[Macro, ${info.size}] ${info.syntax}`;
          item.documentation = new vscode.MarkdownString(
            `${info.desc}\n\n**Expansion:**\n\`\`\`assembly\n${info.expansion}\n\`\`\``
          );
          if (INSTRUCTION_SNIPPETS[name]) {
            item.insertText = new vscode.SnippetString(INSTRUCTION_SNIPPETS[name]);
          }
          item.sortText = `1_${name}`;
          items.push(item);
        }
        for (const [dir, info] of Object.entries(DIRECTIVES)) {
          const item = new vscode.CompletionItem(dir, vscode.CompletionItemKind.Keyword);
          item.detail = `[Directive] ${info.syntax}`;
          item.documentation = new vscode.MarkdownString(info.desc);
          if (DIRECTIVE_SNIPPETS[dir]) {
            item.insertText = new vscode.SnippetString(DIRECTIVE_SNIPPETS[dir]);
          }
          item.sortText = `2_${dir}`;
          items.push(item);
        }
        return items;
      }

      // 4. Operand position -> Labels & Registers
      const currentMnemonic = parts[0]?.toLowerCase() || '';
      const expectsLabel = ['call', 'b', 'j', 'beq', 'bne', 'blt', 'bgt', 'movi', '.fill'].includes(currentMnemonic)
        || linePrefix.includes('(');

      if (parentGlobal) {
        for (const scoped of parentGlobal.scopedLabels.values()) {
          const item = new vscode.CompletionItem(scoped.name, vscode.CompletionItemKind.Method);
          item.detail = `Local label (${parentGlobal.name}, line ${scoped.line + 1})`;
          if (scoped.doc) item.documentation = new vscode.MarkdownString(scoped.doc);
          item.sortText = expectsLabel ? `00_${scoped.name}` : `20_${scoped.name}`;
          items.push(item);
        }
      }

      const currentUriStr = document.uri.toString();
      for (const lbl of index.getAllGlobalLabels()) {
        const isLocalFile = lbl.uri.toString() === currentUriStr;
        const kind = lbl.kind === 'data'
          ? vscode.CompletionItemKind.Variable
          : vscode.CompletionItemKind.Function;
        const item = new vscode.CompletionItem(lbl.name, kind);
        const sig = getSignatureFromDoc(lbl.doc);
        const fileLabel = isLocalFile ? 'this file' : path.basename(lbl.uri.fsPath);
        item.detail = sig
          ? `${sig} (${fileLabel})`
          : `${lbl.kind === 'data' ? lbl.dataPreview || 'Data' : 'Label'} (${fileLabel}:${lbl.line + 1})`;
        if (lbl.doc) item.documentation = new vscode.MarkdownString(`\`\`\`text\n${lbl.doc}\n\`\`\``);
        item.sortText = expectsLabel
          ? (isLocalFile ? `01_${lbl.name}` : `02_${lbl.name}`)
          : (isLocalFile ? `21_${lbl.name}` : `22_${lbl.name}`);
        items.push(item);
      }

      for (const [reg, info] of Object.entries(REGISTERS)) {
        const item = new vscode.CompletionItem(reg, vscode.CompletionItemKind.Variable);
        item.detail = `${reg} (${info.abi}) — ${info.preservation}`;
        item.documentation = new vscode.MarkdownString(info.role);
        item.sortText = expectsLabel ? `30_${reg}` : `05_${reg}`;
        items.push(item);
      }

      for (const [alias, canonical] of Object.entries(REG_ALIASES)) {
        const info = REGISTERS[canonical];
        const item = new vscode.CompletionItem(alias, vscode.CompletionItemKind.Variable);
        item.insertText = canonical;
        item.detail = `Alias for ${canonical} — ${info.role}`;
        item.sortText = `31_${alias}`;
        items.push(item);
      }

      return items;
    },
  };
}

module.exports = { createCompletionProvider };