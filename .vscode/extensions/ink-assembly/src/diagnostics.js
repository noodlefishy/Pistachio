'use strict';

const vscode = require('vscode');
const { CORE_INSTRUCTIONS, MACRO_INSTRUCTIONS } = require('./specs');
const { parseNumericLiteral, resolveRegister } = require('./parser');

const KNOWN_CODES = new Set([
  'nocomma',
  'hashspace',
  'duplicatelabel',
  'directivehash',
  'explicitbrackets',
  'writer0',
  'directspmutation',
  'stackcomparehazard',
  'invalidsyscall',
  'haltsyscall',
  'imm7range',
  'imm10range',
  'redundant',
  'unresolvedlocalLabel'.toLowerCase(),
  'beqoUtofrange'.toLowerCase(),
  'lostlinkregister',
  'calleesavedclobber',
  'stackimbalance',
  'popmorder',
  'lifoorder',
]);

function parseDirectiveRules(tailText) {
  if (!tailText) return null; // null => all rules
  const beforeDash = tailText.split(/\s+--?\s+/)[0];
  const tokens = beforeDash.trim().split(/[\s,]+/).filter(Boolean);
  const matched = new Set();
  for (const tok of tokens) {
    const clean = tok.replace(/^ink\./i, '').toLowerCase();
    if (KNOWN_CODES.has(clean)) matched.add(clean);
  }
  return matched.size > 0 ? matched : null;
}

function buildSuppressionChecker(lineInfos) {
  const lineRules = new Map();     // lineIdx -> null (all) | Set<string>
  const disabledAll = { active: false };
  const disabledRules = new Set(); // active file/block-disabled rules
  const lineDisabledSnapshot = new Array(lineInfos.length);

  const addLineRule = (lineIdx, rules) => {
    if (!lineRules.has(lineIdx)) {
      lineRules.set(lineIdx, rules === null ? null : new Set(rules));
      return;
    }
    const existing = lineRules.get(lineIdx);
    if (existing === null || rules === null) {
      lineRules.set(lineIdx, null);
    } else {
      for (const r of rules) existing.add(r);
    }
  };

  const directiveRe = /(?:^|\s)@?ink-(ignore-next-line|disable-next-line|ignore|disable|enable)(?:\s*:\s*|\s+)?([^\n]*)/i;

  for (let i = 0; i < lineInfos.length; i++) {
    const info = lineInfos[i];
    if (info && info.commentText) {
      const m = directiveRe.exec(info.commentText);
      if (m) {
        const kind = m[1].toLowerCase();
        const rules = parseDirectiveRules(m[2]);

        if (kind === 'ignore') {
          addLineRule(i, rules);
        } else if (kind === 'ignore-next-line' || kind === 'disable-next-line') {
          addLineRule(i + 1, rules);
        } else if (kind === 'disable') {
          if (rules === null) disabledAll.active = true;
          else for (const r of rules) disabledRules.add(r);
        } else if (kind === 'enable') {
          if (rules === null) {
            disabledAll.active = false;
            disabledRules.clear();
          } else {
            for (const r of rules) disabledRules.delete(r);
          }
        }
      }
    }

    lineDisabledSnapshot[i] = {
      all: disabledAll.active,
      rules: new Set(disabledRules),
    };
  }

  return function isSuppressed(lineIdx, code) {
    const shortCode = (code || '').replace(/^ink\./i, '').toLowerCase();
    const block = lineDisabledSnapshot[lineIdx];
    if (block && (block.all || (shortCode && block.rules.has(shortCode)))) {
      return true;
    }
    if (lineRules.has(lineIdx)) {
      const rules = lineRules.get(lineIdx);
      if (rules === null) return true;
      if (shortCode && rules.has(shortCode)) return true;
    }
    return false;
  };
}

function analyzeDocument(document, fileData, collection) {
  const cfg = vscode.workspace.getConfiguration('ink');
  if (!cfg.get('diagnostics.enable', true)) {
    collection.delete(document.uri);
    return;
  }
  const styleHints = cfg.get('diagnostics.styleHints', true);
  const isSuppressed = buildSuppressionChecker(fileData.lineInfos);
  const diagnostics = [];

  const addDiag = (line, startCol, endCol, message, severity, code) => {
    if (isSuppressed(line, code)) return;
    const range = new vscode.Range(line, Math.max(0, startCol), line, Math.max(startCol + 1, endCol));
    const diag = new vscode.Diagnostic(range, message, severity);
    diag.source = 'ink';
    if (code) diag.code = code;
    diagnostics.push(diag);
  };

  const seenGlobals = new Set();

  for (const info of fileData.lineInfos) {
    if (!info || info.isBlankOrComment) continue;

    if (styleHints) {
      for (const tok of info.tokens) {
        if (tok.type === 'punct' && tok.text === ',') {
          addDiag(
            info.lineIdx,
            tok.start,
            tok.end,
            'Commas are prohibited in Ink Assembly. Separate operands with single spaces.',
            vscode.DiagnosticSeverity.Warning,
            'ink.noComma'
          );
        }
      }

      const hashSpace = /#\s+[0-9-]/.exec(info.code);
      if (hashSpace) {
        addDiag(
          info.lineIdx,
          hashSpace.index,
          hashSpace.index + hashSpace[0].length,
          'Do not put whitespace between `#` and the numeric value.',
          vscode.DiagnosticSeverity.Hint,
          'ink.hashSpace'
        );
      }
    }

    if (info.inStruct || info.inFillBlock) continue;

    if (info.definedLabel && !info.definedLabel.name.startsWith('.')) {
      const name = info.definedLabel.name;
      if (seenGlobals.has(name)) {
        addDiag(
          info.lineIdx,
          info.definedLabel.startCol,
          info.definedLabel.endCol,
          `Duplicate global label '${name}'.`,
          vscode.DiagnosticSeverity.Error,
          'ink.duplicateLabel'
        );
      }
      seenGlobals.add(name);
    }

    const m = info.mnemonic;
    if (!m) continue;
    const ops = info.operandTokens;
    const spec = CORE_INSTRUCTIONS[m] || MACRO_INSTRUCTIONS[m];

    if (m === '.space' || m === '.fill' || m === '.equ') {
      for (const tok of ops) {
        if (tok.type === 'word' && tok.text.startsWith('#')) {
          addDiag(
            info.lineIdx,
            tok.start,
            tok.end,
            `Directives (${m}) must never prefix arguments with '#'.`,
            vscode.DiagnosticSeverity.Error,
            'ink.directiveHash'
          );
        }
      }
      continue;
    }

    if (!spec) continue;

    if (styleHints && spec.memBrackets && !info.code.includes('[')) {
      addDiag(
        info.lineIdx,
        info.mnemonicToken.start,
        info.rawLine.length,
        `Use explicit bracket syntax: \`${m} rA [rB + #offset]\`.`,
        vscode.DiagnosticSeverity.Hint,
        'ink.explicitBrackets'
      );
    }

    const cleanOps = ops.filter((t) => t.type !== 'punct');

    if (spec.writesFirst && cleanOps[0]) {
      const reg0 = resolveRegister(cleanOps[0].text);
      if (reg0 === 'r0' && m !== 'jalr' && m !== 'pop') {
        addDiag(
          info.lineIdx,
          cleanOps[0].start,
          cleanOps[0].end,
          'Writing to `r0` (Zero Register) is ignored by hardware.',
          vscode.DiagnosticSeverity.Warning,
          'ink.writeR0'
        );
      }
    }

    if (spec.writesFirst && cleanOps[0] && m !== 'movi' && m !== 'pop') {
      if (resolveRegister(cleanOps[0].text) === 'r6') {
        addDiag(
          info.lineIdx,
          cleanOps[0].start,
          cleanOps[0].end,
          'Direct mutation of `r6` (`sp`). Prefer `push`, `pop`, `pushm`, `popm`, or `movi`.',
          vscode.DiagnosticSeverity.Information,
          'ink.directSpMutation'
        );
      }
    }

    if (spec.usesStackScratch) {
      for (const tok of cleanOps.slice(0, 2)) {
        if (resolveRegister(tok.text) === 'r6') {
          addDiag(
            info.lineIdx,
            tok.start,
            tok.end,
            `\`${m}\` uses \`r6\` (\`sp\`) internally for stack scratch — passing \`r6\` as an operand causes corruption!`,
            vscode.DiagnosticSeverity.Warning,
            'ink.stackCompareHazard'
          );
        }
      }
    }

    if (spec.imm7Arg !== undefined && cleanOps[spec.imm7Arg]) {
      const tok = cleanOps[spec.imm7Arg];
      const val = parseNumericLiteral(tok.text);
      if (val !== null) {
        if (m === 'syscall') {
          if (val <= 0 || val > 63) {
            addDiag(info.lineIdx, tok.start, tok.end, `\`syscall\` trap immediate must be in 1..63 (got ${val}).`, vscode.DiagnosticSeverity.Error, 'ink.invalidSyscall');
          } else if (val === 1) {
            addDiag(info.lineIdx, tok.start, tok.end, '`syscall #1` triggers Trap 1 (`vPanic` / halt). Did you mean `syscall #2`?', vscode.DiagnosticSeverity.Warning, 'ink.haltSyscall');
          }
        } else if (val < -64 || val > 63) {
          addDiag(info.lineIdx, tok.start, tok.end, `7-bit signed immediate (${val}) is out of range [-64..63] for \`${m}\`.`, vscode.DiagnosticSeverity.Error, 'ink.imm7Range');
        }
      }
    }

    if (spec.imm7SubArg !== undefined && cleanOps[spec.imm7SubArg]) {
      const tok = cleanOps[spec.imm7SubArg];
      const val = parseNumericLiteral(tok.text);
      if (val !== null && (-val < -64 || -val > 63)) {
        addDiag(info.lineIdx, tok.start, tok.end, `Negated immediate (${-val}) is out of 7-bit range [-64..63] for \`subi\`.`, vscode.DiagnosticSeverity.Error, 'ink.imm7Range');
      }
    }

    if (spec.imm10Arg !== undefined && cleanOps[spec.imm10Arg]) {
      const tok = cleanOps[spec.imm10Arg];
      const val = parseNumericLiteral(tok.text);
      if (val !== null && (val < 0 || val > 1023)) {
        addDiag(info.lineIdx, tok.start, tok.end, `10-bit unsigned immediate (${val}) is out of range [0..1023] for \`lui\`.`, vscode.DiagnosticSeverity.Error, 'ink.imm10Range');
      }
    }

    if (m === 'mov' && cleanOps.length >= 2) {
      const rA = resolveRegister(cleanOps[0].text);
      const rB = resolveRegister(cleanOps[1].text);
      if (rA && rA === rB) {
        addDiag(info.lineIdx, info.mnemonicToken.start, cleanOps[1].end, `Redundant \`mov ${rA} ${rB}\`.`, vscode.DiagnosticSeverity.Hint, 'ink.redundant');
      }
    }
    if ((m === 'addi' || m === 'subi') && cleanOps.length >= 3) {
      const rA = resolveRegister(cleanOps[0].text);
      const rB = resolveRegister(cleanOps[1].text);
      if (rA && rA === rB && parseNumericLiteral(cleanOps[2].text) === 0) {
        addDiag(info.lineIdx, info.mnemonicToken.start, cleanOps[2].end, `Redundant \`${m} ${rA} ${rB} #0\`.`, vscode.DiagnosticSeverity.Hint, 'ink.redundant');
      }
    }

    const targetArgIdx = spec.branchTargetArg ?? spec.labelArg;
    if (targetArgIdx !== undefined && cleanOps[targetArgIdx]) {
      const tTok = cleanOps[targetArgIdx];
      if (tTok.type === 'word' && tTok.text.startsWith('.')) {
        const parent = info.parentGlobal ? fileData.globalLabels.get(info.parentGlobal) : null;
        const scoped = parent?.scopedLabels.get(tTok.text);
        if (!scoped) {
          addDiag(
            info.lineIdx,
            tTok.start,
            tTok.end,
            `Unresolved local label '${tTok.text}' in scope '${info.parentGlobal || '<top-level>'}'.`,
            vscode.DiagnosticSeverity.Error,
            'ink.unresolvedLocalLabel'
          );
        } else if (spec.isRelativeHardwareBranch) {
          const delta = info.branchDelta !== null
            ? info.branchDelta
            : scoped.wordOffset - (info.wordOffset + 1);
          if (delta < -64 || delta > 63) {
            addDiag(
              info.lineIdx,
              tTok.start,
              tTok.end,
              `Hardware \`beq\` target '${tTok.text}' is ${delta} words away (outside [-64..63]; auto-relaxes to ${info.words} words).`,
              vscode.DiagnosticSeverity.Error,
              'ink.beqOutOfRange'
            );
          }
        }
      }
    }
  }

  for (const gl of fileData.globalLabels.values()) {
    if (!gl.hasRet || gl.kind === 'data') continue;

    let usesCall = false;
    const pushedRegs = new Set();
    const clobberedCalleeRegs = new Map();
    const pushOps = [];
    const popOps = [];
    let retCount = 0;

    for (let l = gl.line; l <= gl.endLine; l++) {
      const info = fileData.lineInfos[l];
      if (!info || !info.mnemonic) continue;
      const m = info.mnemonic;
      const cleanOps = info.operandTokens.filter((t) => t.type !== 'punct');

      if (m === 'ret') retCount++;
      if (m === 'call') usesCall = true;

      if (m === 'push' && cleanOps[0]) {
        const r = resolveRegister(cleanOps[0].text);
        if (r) {
          pushedRegs.add(r);
          pushOps.push({ kind: 'single', regs: [r], info });
        }
      } else if (m === 'pop' && cleanOps[0]) {
        const r = resolveRegister(cleanOps[0].text);
        if (r) popOps.push({ kind: 'single', regs: [r], info });
      } else if (m === 'pushm') {
        const regs = cleanOps.map((t) => resolveRegister(t.text)).filter(Boolean);
        regs.forEach((r) => pushedRegs.add(r));
        if (regs.length) pushOps.push({ kind: 'multi', regs, info });
      } else if (m === 'popm') {
        const regs = cleanOps.map((t) => resolveRegister(t.text)).filter(Boolean);
        if (regs.length) popOps.push({ kind: 'multi', regs, info });
      } else {
        const spec = CORE_INSTRUCTIONS[m] || MACRO_INSTRUCTIONS[m];
        if (spec?.writesFirst && cleanOps[0]) {
          const r = resolveRegister(cleanOps[0].text);
          if ((r === 'r4' || r === 'r5') && !clobberedCalleeRegs.has(r)) {
            clobberedCalleeRegs.set(r, { info, tok: cleanOps[0] });
          }
        }
      }
    }

    if (usesCall && !pushedRegs.has('r7')) {
      addDiag(
        gl.line,
        gl.startCol,
        gl.endCol,
        `Subroutine '${gl.name}' uses \`call\` without saving Link Register \`r7\` (\`push r7\` or \`pushm { r7 ... }\`).`,
        vscode.DiagnosticSeverity.Warning,
        'ink.lostLinkRegister'
      );
    }

    for (const [reg, loc] of clobberedCalleeRegs.entries()) {
      if (!pushedRegs.has(reg)) {
        addDiag(
          loc.info.lineIdx,
          loc.tok.start,
          loc.tok.end,
          `Callee-saved register \`${reg}\` is mutated in '${gl.name}' without being saved on the stack.`,
          vscode.DiagnosticSeverity.Warning,
          'ink.calleeSavedClobber'
        );
      }
    }

    if (retCount === 1) {
      const totalPushed = pushOps.reduce((acc, p) => acc + p.regs.length, 0);
      const totalPopped = popOps.reduce((acc, p) => acc + p.regs.length, 0);
      if (totalPushed !== totalPopped) {
        addDiag(
          gl.line,
          gl.startCol,
          gl.endCol,
          `Stack imbalance in '${gl.name}': ${totalPushed} register push(es) vs ${totalPopped} pop(s).`,
          vscode.DiagnosticSeverity.Warning,
          'ink.stackImbalance'
        );
      } else if (pushOps.length === 1 && popOps.length === 1 && pushOps[0].kind === 'multi' && popOps[0].kind === 'multi') {
        const pRegs = pushOps[0].regs;
        const qRegs = popOps[0].regs;
        if (pRegs.length > 1 && pRegs.join(',') === [...qRegs].reverse().join(',') && pRegs.join(',') !== qRegs.join(',')) {
          addDiag(
            popOps[0].info.lineIdx,
            popOps[0].info.mnemonicToken.start,
            popOps[0].info.rawLine.length,
            `\`popm\` automatically reverses the pop order! Pass the SAME register order as \`pushm { ${pRegs.join(' ')} }\`.`,
            vscode.DiagnosticSeverity.Warning,
            'ink.popmOrder'
          );
        }
      } else if (pushOps.length === popOps.length && pushOps.every((p) => p.kind === 'single') && popOps.every((p) => p.kind === 'single')) {
        const pSeq = pushOps.map((p) => p.regs[0]);
        const qSeq = popOps.map((p) => p.regs[0]);
        if (pSeq.length > 1 && pSeq.join(',') === qSeq.join(',') && pSeq.join(',') !== [...qSeq].reverse().join(',')) {
          addDiag(
            popOps[0].info.lineIdx,
            popOps[0].info.mnemonicToken.start,
            popOps[0].info.rawLine.length,
            `LIFO violation: \`pop\` order matches \`push\` order instead of reversing it (expected \`${[...pSeq].reverse().join(', ')}\`).`,
            vscode.DiagnosticSeverity.Warning,
            'ink.lifoOrder'
          );
        }
      }
    }
  }

  collection.set(document.uri, diagnostics);
}

function createCodeActionProvider() {
  return {
    provideCodeActions(document, _range, context) {
      const actions = [];
      for (const diag of context.diagnostics) {
        if (diag.code === 'ink.noComma') {
          const fix = new vscode.CodeAction('Remove comma', vscode.CodeActionKind.QuickFix);
          fix.diagnostics = [diag];
          fix.isPreferred = true;
          fix.edit = new vscode.WorkspaceEdit();
          fix.edit.delete(document.uri, diag.range);
          actions.push(fix);
        } else if (diag.code === 'ink.directiveHash') {
          const text = document.getText(diag.range);
          if (text.startsWith('#')) {
            const fix = new vscode.CodeAction("Remove '#' prefix", vscode.CodeActionKind.QuickFix);
            fix.diagnostics = [diag];
            fix.isPreferred = true;
            fix.edit = new vscode.WorkspaceEdit();
            fix.edit.replace(document.uri, diag.range, text.slice(1));
            actions.push(fix);
          }
        }

        if (diag.source === 'ink' && typeof diag.code === 'string') {
          const shortCode = diag.code.replace(/^ink\./, '');
          const line = document.lineAt(diag.range.start.line);

          const ignoreLine = new vscode.CodeAction(
            `Ignore '${shortCode}' on this line`,
            vscode.CodeActionKind.QuickFix
          );
          ignoreLine.diagnostics = [diag];
          ignoreLine.edit = new vscode.WorkspaceEdit();
          const hasComment = /\/\//.test(line.text.replace(/"(?:\\.|[^"\\])*"/g, ''));
          const suffix = hasComment ? ` | ink-ignore ${shortCode}` : ` // ink-ignore ${shortCode}`;
          ignoreLine.edit.insert(document.uri, line.range.end, suffix);
          actions.push(ignoreLine);

          const ignoreFile = new vscode.CodeAction(
            `Ignore '${shortCode}' in entire file`,
            vscode.CodeActionKind.QuickFix
          );
          ignoreFile.diagnostics = [diag];
          ignoreFile.edit = new vscode.WorkspaceEdit();
          ignoreFile.edit.insert(document.uri, new vscode.Position(0, 0), `// ink-disable ${shortCode}\n`);
          actions.push(ignoreFile);
        }
      }
      return actions;
    },
  };
}

module.exports = { analyzeDocument, createCodeActionProvider };