'use strict';

const vscode = require('vscode');
const { CORE_INSTRUCTIONS, MACRO_INSTRUCTIONS, REGISTERS, REG_ALIASES } = require('./specs');

const RELAX_SPEC = {
  beq: { base: 1, relaxed: 5 },
  b:   { base: 1, relaxed: 3 },
  j:   { base: 1, relaxed: 3 },
  bne: { base: 2, relaxed: 4 },
};

function stripLineComments(line, state) {
  let out = '';
  let i = 0;
  let inString = false;
  let inChar = false;
  let lineComment = '';

  while (i < line.length) {
    const ch = line[i];
    const next = line[i + 1];

    if (state.inBlockComment) {
      if (ch === '*' && next === '/') {
        state.inBlockComment = false;
        out += '  ';
        i += 2;
      } else {
        out += ' ';
        i += 1;
      }
      continue;
    }

    if (inString) {
      out += ch;
      if (ch === '\\' && i + 1 < line.length) {
        out += next;
        i += 2;
        continue;
      }
      if (ch === '"') inString = false;
      i += 1;
      continue;
    }

    if (inChar) {
      out += ch;
      if (ch === '\\' && i + 1 < line.length) {
        out += next;
        i += 2;
        continue;
      }
      if (ch === "'") inChar = false;
      i += 1;
      continue;
    }

    if (ch === '"') {
      inString = true;
      out += ch;
      i += 1;
    } else if (ch === "'") {
      inChar = true;
      out += ch;
      i += 1;
    } else if (ch === '/' && next === '/') {
      lineComment = line.slice(i + 2).trim();
      break;
    } else if (ch === '/' && next === '*') {
      state.inBlockComment = true;
      out += '  ';
      i += 2;
    } else {
      out += ch;
      i += 1;
    }
  }

  return {
    code: out,
    commentText: lineComment,
    isBlankOrComment: out.trim().length === 0,
  };
}

function tokenizeCodeLine(code) {
  const tokens = [];
  let i = 0;
  while (i < code.length) {
    if (/\s/.test(code[i])) {
      i++;
      continue;
    }

    const start = i;
    const ch = code[i];

    if (ch === '"') {
      i++;
      while (i < code.length) {
        if (code[i] === '\\' && i + 1 < code.length) i += 2;
        else if (code[i] === '"') { i++; break; }
        else i++;
      }
      tokens.push({ type: 'string', text: code.slice(start, i), start, end: i });
      continue;
    }

    if (ch === "'") {
      i++;
      while (i < code.length) {
        if (code[i] === '\\' && i + 1 < code.length) i += 2;
        else if (code[i] === "'") { i++; break; }
        else i++;
      }
      tokens.push({ type: 'char', text: code.slice(start, i), start, end: i });
      continue;
    }

    if (ch === '(') {
      let depth = 1;
      i++;
      while (i < code.length && depth > 0) {
        if (code[i] === '(') depth++;
        else if (code[i] === ')') depth--;
        i++;
      }
      tokens.push({ type: 'expr', text: code.slice(start, i), start, end: i });
      continue;
    }

    if (ch === '[' || ch === ']' || ch === '{' || ch === '}' || ch === ',' || ch === '+') {
      tokens.push({ type: 'punct', text: ch, start, end: i + 1 });
      i++;
      continue;
    }

    while (i < code.length && !/[\s\[\]{}(),+]/.test(code[i])) i++;
    tokens.push({ type: 'word', text: code.slice(start, i), start, end: i });
  }
  return tokens;
}

function parseNumericLiteral(raw) {
  if (!raw) return null;
  let s = raw.trim();
  if (s.startsWith('#')) s = s.slice(1);
  if (/^-?0x[0-9a-f]+$/i.test(s)) {
    const neg = s.startsWith('-');
    const val = parseInt(neg ? s.slice(1) : s, 16);
    return neg ? -val : val;
  }
  if (/^-?[0-9]+$/.test(s)) {
    return parseInt(s, 10);
  }
  if (/^'(?:\\.|[^'\\])'$/.test(s)) {
    const inner = s.slice(1, -1);
    if (inner === '\\n') return 10;
    if (inner === '\\r') return 13;
    if (inner === '\\t') return 9;
    if (inner === '\\0') return 0;
    if (inner === '\\\\') return 92;
    if (inner === "\\'") return 39;
    return inner.charCodeAt(0);
  }
  return null;
}

function resolveRegister(text) {
  if (!text) return null;
  const low = text.toLowerCase();
  if (REGISTERS[low]) return low;
  if (REG_ALIASES[low]) return REG_ALIASES[low];
  return null;
}

function unescapeStringLength(tokenText) {
  const inner = tokenText.slice(1, -1);
  let len = 0;
  for (let i = 0; i < inner.length; i++) {
    if (inner[i] === '\\' && i + 1 < inner.length) i++;
    len++;
  }
  return len + 1;
}

function estimateInstructionWords(mnemonic, operandTokens, codeText) {
  const m = mnemonic.toLowerCase();
  if (CORE_INSTRUCTIONS[m]) return 1;
  switch (m) {
    case 'lli':
    case 'mov':
    case 'clr':
    case 'subi':
    case 'not':
    case 'b':
    case 'j':
    case 'ret':
    case 'syscall':
    case 'halt':
    case 'nop':
      return 1;
    case 'movi':
    case 'and':
    case 'bne':
    case 'push':
    case 'pop':
      return 2;
    case 'call':
      return 3;
    case 'sub': {
      const rA = resolveRegister(operandTokens[0]?.text);
      const rB = resolveRegister(operandTokens[1]?.text);
      const rC = resolveRegister(operandTokens[2]?.text);
      if (rA && rA === rB && rB === rC) return 1;
      if (rA && rA !== rB && rA !== rC) return 3;
      return 5;
    }
    case 'or': {
      const rA = resolveRegister(operandTokens[0]?.text);
      const rB = resolveRegister(operandTokens[1]?.text);
      const rC = resolveRegister(operandTokens[2]?.text);
      if (rA && rA !== rB && rA !== rC) return 2;
      return 4;
    }
    case 'blt':
    case 'bgt':
      return 18;
    case 'pushm':
    case 'popm':
      return operandTokens.filter((t) => resolveRegister(t.text) !== null).length * 2;
    case '.space': {
      const val = parseNumericLiteral(operandTokens[0]?.text);
      return val !== null && val > 0 ? val : 1;
    }
    case '.fill': {
      if (operandTokens[0]?.type === 'string') return unescapeStringLength(operandTokens[0].text);
      if (codeText.includes('{')) return Math.max(1, operandTokens.filter((t) => t.type !== 'punct').length);
      return 1;
    }
    default:
      return 0;
  }
}

function getTokenAtPosition(lineText, col) {
  let inString = false;
  let inChar = false;
  for (let i = 0; i < lineText.length && i < col; i++) {
    const c = lineText[i];
    if (inString) {
      if (c === '\\') { i++; continue; }
      if (c === '"') inString = false;
    } else if (inChar) {
      if (c === '\\') { i++; continue; }
      if (c === "'") inChar = false;
    } else {
      if (c === '"') inString = true;
      else if (c === "'") inChar = true;
      else if (c === '/' && lineText[i + 1] === '/') return null;
    }
  }
  if (inString || inChar) return null;

  const isTokenChar = (ch) => /[a-zA-Z0-9_.$#\-]/.test(ch);
  let start = col;
  let end = col;
  while (start > 0 && isTokenChar(lineText[start - 1])) start--;
  while (end < lineText.length && isTokenChar(lineText[end])) end++;

  if (start === end) return null;
  let raw = lineText.slice(start, end);
  if (raw.endsWith(':')) {
    raw = raw.slice(0, -1);
    end--;
  }

  if (raw.includes('-') && parseNumericLiteral(raw) === null) {
    const rel = col - start;
    const minusIdx = raw.indexOf('-');
    if (rel <= minusIdx) {
      raw = raw.slice(0, minusIdx);
      end = start + minusIdx;
    } else {
      raw = raw.slice(minusIdx + 1);
      start = start + minusIdx + 1;
    }
  }

  return raw ? { text: raw, start, end } : null;
}

function getSignatureFromDoc(docText) {
  if (!docText) return '';
  const firstLine = docText
    .split('\n')
    .map((l) => l.trim())
    .find((l) => l && !/^[-=]+$/.test(l));
  return firstLine ? firstLine.replace(/^Subroutine:\s*/i, '') : '';
}

function parseInkDocument(text, uri) {
  const lines = text.split(/\r?\n/);
  const commentState = { inBlockComment: false };

  const globalLabels = new Map();
  const equConstants = new Map();
  const structs = new Map();
  const lineInfos = new Array(lines.length);

  let currentGlobal = null;
  let currentStruct = null;
  let inFillBlock = false;
  let wordOffset = 0;

  const extractDocComment = (lineIdx) => {
    const collected = [];
    let j = lineIdx - 1;
    while (j >= 0) {
      const trimmed = lines[j].trim();
      if (trimmed.startsWith('//')) {
        collected.unshift(trimmed.replace(/^\/\/\s?/, ''));
        j--;
      } else {
        break;
      }
    }
    return collected.length > 0 ? collected.join('\n') : '';
  };

  for (let lineIdx = 0; lineIdx < lines.length; lineIdx++) {
    const rawLine = lines[lineIdx];
    const { code, commentText, isBlankOrComment } = stripLineComments(rawLine, commentState);
    const tokens = tokenizeCodeLine(code);

    const info = {
      lineIdx,
      rawLine,
      code,
      commentText,
      isBlankOrComment,
      tokens,
      parentGlobal: currentGlobal ? currentGlobal.name : null,
      wordOffset,
      inStruct: Boolean(currentStruct),
      inFillBlock,
      mnemonic: null,
      mnemonicToken: null,
      operandTokens: [],
      words: 0,
      isRelaxed: false,
      branchDelta: null,
      definedLabel: null,
    };

    if (tokens.length === 0) {
      lineInfos[lineIdx] = info;
      continue;
    }

    if (currentStruct) {
      for (let t = 0; t < tokens.length; t++) {
        const tok = tokens[t];
        if (tok.text === '}') {
          currentStruct.totalSize = currentStruct.offset;
          currentStruct.endLine = lineIdx;
          currentStruct = null;
          break;
        }
        if (tok.type === 'word' && tok.text.endsWith(':')) {
          const fieldName = tok.text.slice(0, -1);
          let fieldSize = 1;
          if (t + 1 < tokens.length) {
            const parsed = parseNumericLiteral(tokens[t + 1].text);
            if (parsed !== null && parsed > 0) fieldSize = parsed;
          }
          currentStruct.fields.set(fieldName, {
            name: fieldName,
            structName: currentStruct.name,
            offset: currentStruct.offset,
            size: fieldSize,
            line: lineIdx,
            startCol: tok.start,
            endCol: tok.start + fieldName.length,
            uri,
          });
          currentStruct.offset += fieldSize;
        }
      }
      lineInfos[lineIdx] = info;
      continue;
    }

    if (inFillBlock) {
      let lineWords = 0;
      for (const tok of tokens) {
        if (tok.text === '}') inFillBlock = false;
        else if (tok.type !== 'punct') lineWords++;
      }
      info.words = lineWords;
      wordOffset += lineWords;
      lineInfos[lineIdx] = info;
      continue;
    }

    let idx = 0;
    const first = tokens[0];
    if (first.type === 'word' && first.text.endsWith(':') && first.text.length > 1) {
      const labelName = first.text.slice(0, -1);
      if (labelName.startsWith('.')) {
        const scopedInfo = {
          name: labelName,
          fullName: currentGlobal ? `${currentGlobal.name}${labelName}` : labelName,
          parentGlobal: currentGlobal ? currentGlobal.name : null,
          uri,
          line: lineIdx,
          startCol: first.start,
          endCol: first.start + labelName.length,
          wordOffset,
          doc: extractDocComment(lineIdx) || commentText,
        };
        if (currentGlobal && !currentGlobal.scopedLabels.has(labelName)) {
          currentGlobal.scopedLabels.set(labelName, scopedInfo);
        }
        info.definedLabel = scopedInfo;
      } else {
        const globalInfo = {
          name: labelName,
          uri,
          line: lineIdx,
          startCol: first.start,
          endCol: first.start + labelName.length,
          wordOffset,
          doc: extractDocComment(lineIdx),
          inlineComment: commentText,
          kind: 'unknown',
          dataPreview: null,
          scopedLabels: new Map(),
          endLine: lineIdx,
          hasRet: false,
        };
        if (currentGlobal) currentGlobal.endLine = lineIdx - 1;
        if (!globalLabels.has(labelName)) globalLabels.set(labelName, globalInfo);
        currentGlobal = globalInfo;
        info.parentGlobal = labelName;
        info.definedLabel = globalInfo;
      }
      idx = 1;
    }

    if (idx < tokens.length) {
      const mTok = tokens[idx];
      const mLow = mTok.text.toLowerCase();
      info.mnemonic = mLow;
      info.mnemonicToken = mTok;
      info.operandTokens = tokens.slice(idx + 1);

      if (mLow === '.equ' && info.operandTokens.length >= 2) {
        const eqName = info.operandTokens[0].text;
        const eqValRaw = info.operandTokens.slice(1).map((t) => t.text).join(' ');
        equConstants.set(eqName, {
          name: eqName,
          rawValue: eqValRaw,
          numericValue: parseNumericLiteral(info.operandTokens[1].text),
          uri,
          line: lineIdx,
          startCol: info.operandTokens[0].start,
          endCol: info.operandTokens[0].end,
          doc: commentText || extractDocComment(lineIdx),
        });
      } else if (mLow === '.struct' && info.operandTokens.length >= 1) {
        const sName = info.operandTokens[0].text;
        const sObj = {
          name: sName,
          uri,
          line: lineIdx,
          endLine: lineIdx,
          startCol: info.operandTokens[0].start,
          endCol: info.operandTokens[0].end,
          offset: 0,
          totalSize: 0,
          fields: new Map(),
          doc: extractDocComment(lineIdx) || commentText,
        };
        structs.set(sName, sObj);

        const braceIdx = info.operandTokens.findIndex((t) => t.text === '{');
        if (braceIdx !== -1) {
          let closedHere = false;
          for (let t = braceIdx + 1; t < info.operandTokens.length; t++) {
            const tok = info.operandTokens[t];
            if (tok.text === '}') {
              sObj.totalSize = sObj.offset;
              sObj.endLine = lineIdx;
              closedHere = true;
              break;
            }
            if (tok.type === 'word' && tok.text.endsWith(':')) {
              const fName = tok.text.slice(0, -1);
              let fSize = 1;
              const nextParsed = parseNumericLiteral(info.operandTokens[t + 1]?.text);
              if (nextParsed !== null && nextParsed > 0) fSize = nextParsed;
              sObj.fields.set(fName, {
                name: fName,
                structName: sName,
                offset: sObj.offset,
                size: fSize,
                line: lineIdx,
                startCol: tok.start,
                endCol: tok.start + fName.length,
                uri,
              });
              sObj.offset += fSize;
            }
          }
          if (!closedHere) currentStruct = sObj;
        } else {
          currentStruct = sObj;
        }
      } else if (mLow === '.fill') {
        if (currentGlobal && currentGlobal.kind === 'unknown') {
          currentGlobal.kind = 'data';
          currentGlobal.dataPreview = code.slice(mTok.start).trim();
        }
        if (code.includes('{') && !code.includes('}')) {
          inFillBlock = true;
          info.words = info.operandTokens.filter((t) => t.type !== 'punct').length;
        } else {
          info.words = estimateInstructionWords(mLow, info.operandTokens, code);
        }
      } else if (mLow === '.space') {
        if (currentGlobal && currentGlobal.kind === 'unknown') {
          currentGlobal.kind = 'data';
          currentGlobal.dataPreview = code.slice(mTok.start).trim();
        }
        info.words = estimateInstructionWords(mLow, info.operandTokens, code);
      } else {
        if (currentGlobal && currentGlobal.kind === 'unknown') currentGlobal.kind = 'subroutine';
        if (mLow === 'ret' && currentGlobal) currentGlobal.hasRet = true;
        info.words = estimateInstructionWords(mLow, info.operandTokens, code);
      }

      wordOffset += info.words;
    }

    if (currentGlobal) currentGlobal.endLine = lineIdx;
    lineInfos[lineIdx] = info;
  }

  // Iterative Pass 1: Branch Relaxation (updates wordOffset & label positions when branches expand)
  for (let pass = 0; pass < 16; pass++) {
    let offset = 0;
    for (const info of lineInfos) {
      if (!info) continue;
      info.wordOffset = offset;
      if (info.definedLabel) {
        info.definedLabel.wordOffset = offset;
      }
      offset += info.words;
    }
    wordOffset = offset;

    let changed = false;
    for (const info of lineInfos) {
      if (!info || info.inStruct || info.inFillBlock || !info.mnemonic) continue;
      const rSpec = RELAX_SPEC[info.mnemonic];
      if (!rSpec) continue;

      const cleanOps = info.operandTokens.filter((t) => t.type !== 'punct');
      const spec = CORE_INSTRUCTIONS[info.mnemonic] || MACRO_INSTRUCTIONS[info.mnemonic];
      const targetTok = spec?.branchTargetArg !== undefined ? cleanOps[spec.branchTargetArg] : null;
      if (!targetTok || targetTok.type !== 'word') continue;

      let targetInfo = null;
      if (targetTok.text.startsWith('.')) {
        const parent = info.parentGlobal ? globalLabels.get(info.parentGlobal) : null;
        targetInfo = parent?.scopedLabels.get(targetTok.text) || null;
      } else {
        targetInfo = globalLabels.get(targetTok.text) || null;
      }
      if (!targetInfo) continue;

      const delta = targetInfo.wordOffset - (info.wordOffset + rSpec.base);
      info.branchDelta = delta;

      if (!info.isRelaxed && (delta < -64 || delta > 63)) {
        info.isRelaxed = true;
        info.words = rSpec.relaxed;
        changed = true;
      }
    }

    if (!changed) break;
  }

  return { uri, globalLabels, equConstants, structs, lineInfos, totalWords: wordOffset };
}

class InkWorkspaceIndex {
  constructor() {
    this.files = new Map();
  }

  updateDocument(doc) {
    if (doc.languageId !== 'ink') return null;
    const parsed = parseInkDocument(doc.getText(), doc.uri);
    this.files.set(doc.uri.toString(), parsed);
    return parsed;
  }

  removeUri(uri) {
    this.files.delete(uri.toString());
  }

  async indexWorkspace() {
    const uris = await vscode.workspace.findFiles('**/*.lx', '**/{node_modules,.git,build,out}/**');
    await Promise.all(
      uris.map(async (uri) => {
        try {
          const openDoc = vscode.workspace.textDocuments.find((d) => d.uri.toString() === uri.toString());
          if (openDoc) {
            this.updateDocument(openDoc);
            return;
          }
          const bytes = await vscode.workspace.fs.readFile(uri);
          this.files.set(uri.toString(), parseInkDocument(Buffer.from(bytes).toString('utf8'), uri));
        } catch {
          // Ignore unreadable files
        }
      })
    );
  }

  getFile(uri) {
    return this.files.get(uri.toString()) || null;
  }

  getAllGlobalLabels() {
    const out = [];
    for (const file of this.files.values()) out.push(...file.globalLabels.values());
    return out;
  }

  findGlobalLabel(name) {
    for (const file of this.files.values()) {
      const hit = file.globalLabels.get(name);
      if (hit) return hit;
    }
    return null;
  }

  getAllEqus() {
    const out = [];
    for (const file of this.files.values()) out.push(...file.equConstants.values());
    return out;
  }

  findEqu(name) {
    for (const file of this.files.values()) {
      const hit = file.equConstants.get(name);
      if (hit) return hit;
    }
    return null;
  }

  getAllStructs() {
    const out = [];
    for (const file of this.files.values()) out.push(...file.structs.values());
    return out;
  }

  findStruct(name) {
    for (const file of this.files.values()) {
      const hit = file.structs.get(name);
      if (hit) return hit;
    }
    return null;
  }
}

module.exports = {
  stripLineComments,
  tokenizeCodeLine,
  parseNumericLiteral,
  resolveRegister,
  getTokenAtPosition,
  getSignatureFromDoc,
  parseInkDocument,
  InkWorkspaceIndex,
};