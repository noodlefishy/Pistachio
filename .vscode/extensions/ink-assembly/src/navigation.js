'use strict';

const vscode = require('vscode');
const { DIRECTIVES } = require('./specs');
const { getTokenAtPosition, getSignatureFromDoc } = require('./parser');

function resolveTargetSymbol(index, document, position) {
  const fileData = index.updateDocument(document);
  const lineText = document.lineAt(position.line).text;
  const tok = getTokenAtPosition(lineText, position.character);
  if (!tok) return null;

  const word = tok.text;

  if (word.startsWith('$')) {
    const name = word.slice(1);
    const eq = index.findEqu(name);
    if (eq) return { kind: 'equ', target: eq, word, tok };
    if (name.includes('.')) {
      const [sName, fName] = name.split('.');
      const st = index.findStruct(sName);
      if (st) {
        if (fName === 'size') return { kind: 'struct', target: st, word, tok };
        const field = st.fields.get(fName);
        if (field) return { kind: 'structField', target: field, struct: st, word, tok };
      }
    }
    return null;
  }

  if (word.startsWith('.')) {
    if (DIRECTIVES[word.toLowerCase()]) return null;
    const lineInfo = fileData?.lineInfos[position.line];
    const parent = lineInfo?.parentGlobal ? fileData.globalLabels.get(lineInfo.parentGlobal) : null;
    const scoped = parent?.scopedLabels.get(word);
    if (scoped) return { kind: 'scoped', target: scoped, parent, fileData, word, tok };
    return null;
  }

  const globalHit = index.findGlobalLabel(word);
  if (globalHit) return { kind: 'global', target: globalHit, word, tok };

  return null;
}

function createDefinitionProvider(index) {
  return {
    provideDefinition(document, position) {
      const resolved = resolveTargetSymbol(index, document, position);
      if (!resolved) return null;
      const t = resolved.target;
      return new vscode.Location(t.uri, new vscode.Range(t.line, t.startCol, t.line, t.endCol));
    },
  };
}

function createReferenceProvider(index) {
  return {
    provideReferences(document, position, context) {
      const resolved = resolveTargetSymbol(index, document, position);
      if (!resolved) return [];

      const locations = [];
      const addFromFile = (fileData, regex, lineFilter = null) => {
        for (const info of fileData.lineInfos) {
          if (!info || (lineFilter && !lineFilter(info))) continue;
          let m;
          regex.lastIndex = 0;
          while ((m = regex.exec(info.code)) !== null) {
            locations.push(
              new vscode.Location(fileData.uri, new vscode.Range(info.lineIdx, m.index, info.lineIdx, m.index + m[0].length))
            );
          }
        }
      };

      if (resolved.kind === 'scoped') {
        const esc = resolved.target.name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
        const re = new RegExp(`(?<![a-zA-Z0-9_$])${esc}(?![a-zA-Z0-9_])`, 'g');
        addFromFile(resolved.fileData, re, (info) => info.parentGlobal === resolved.parent.name);
      } else if (resolved.kind === 'global') {
        const esc = resolved.target.name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
        const re = new RegExp(`(?<![a-zA-Z0-9_.$])${esc}(?![a-zA-Z0-9_])`, 'g');
        for (const fileData of index.files.values()) addFromFile(fileData, re);
      } else if (resolved.kind === 'equ') {
        const esc = resolved.target.name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
        const re = new RegExp(`\\$${esc}(?![a-zA-Z0-9_])`, 'g');
        for (const fileData of index.files.values()) addFromFile(fileData, re);
        if (context.includeDeclaration) {
          const t = resolved.target;
          locations.push(new vscode.Location(t.uri, new vscode.Range(t.line, t.startCol, t.line, t.endCol)));
        }
      } else if (resolved.kind === 'structField') {
        const full = `\\$${resolved.struct.name}\\.${resolved.target.name}`.replace(/\./g, '\\.');
        const re = new RegExp(`${full}(?![a-zA-Z0-9_])`, 'g');
        for (const fileData of index.files.values()) addFromFile(fileData, re);
        if (context.includeDeclaration) {
          const t = resolved.target;
          locations.push(new vscode.Location(t.uri, new vscode.Range(t.line, t.startCol, t.line, t.endCol)));
        }
      }

      return locations;
    },
  };
}

function createRenameProvider(index) {
  return {
    prepareRename(document, position) {
      const resolved = resolveTargetSymbol(index, document, position);
      if (!resolved || resolved.kind === 'struct') {
        throw new Error('Cannot rename this symbol.');
      }
      return new vscode.Range(position.line, resolved.tok.start, position.line, resolved.tok.end);
    },
    provideRenameEdits(document, position, newName) {
      const resolved = resolveTargetSymbol(index, document, position);
      if (!resolved) return null;

      const edit = new vscode.WorkspaceEdit();
      const locs = createReferenceProvider(index).provideReferences(document, position, {
        includeDeclaration: true,
      });

      for (const loc of locs) {
        let replacement = newName;
        const docText = index.getFile(loc.uri)?.lineInfos[loc.range.start.line]?.code || '';
        const oldSlice = docText.slice(loc.range.start.character, loc.range.end.character);

        if (resolved.kind === 'scoped') {
          replacement = newName.startsWith('.') ? newName : `.${newName}`;
        } else if (resolved.kind === 'equ') {
          const clean = newName.startsWith('$') ? newName.slice(1) : newName;
          replacement = oldSlice.startsWith('$') ? `$${clean}` : clean;
        }
        edit.replace(loc.uri, loc.range, replacement);
      }

      return edit;
    },
  };
}

function createDocumentSymbolProvider(index) {
  return {
    provideDocumentSymbols(document) {
      const fileData = index.updateDocument(document);
      if (!fileData) return [];

      const symbols = [];

      for (const eq of fileData.equConstants.values()) {
        const range = new vscode.Range(eq.line, 0, eq.line, fileData.lineInfos[eq.line].rawLine.length);
        const selRange = new vscode.Range(eq.line, eq.startCol, eq.line, eq.endCol);
        symbols.push(
          new vscode.DocumentSymbol(`$${eq.name}`, eq.rawValue, vscode.SymbolKind.Constant, range, selRange)
        );
      }

      for (const st of fileData.structs.values()) {
        const endLineLen = fileData.lineInfos[st.endLine]?.rawLine.length || 0;
        const range = new vscode.Range(st.line, 0, st.endLine, endLineLen);
        const selRange = new vscode.Range(st.line, st.startCol, st.line, st.endCol);
        const stSym = new vscode.DocumentSymbol(st.name, `${st.totalSize} words`, vscode.SymbolKind.Struct, range, selRange);
        for (const f of st.fields.values()) {
          const fRange = new vscode.Range(f.line, f.startCol, f.line, f.endCol);
          stSym.children.push(
            new vscode.DocumentSymbol(f.name, `+${f.offset} (${f.size}w)`, vscode.SymbolKind.Field, fRange, fRange)
          );
        }
        symbols.push(stSym);
      }

      for (const gl of fileData.globalLabels.values()) {
        const endLineLen = fileData.lineInfos[gl.endLine]?.rawLine.length || 0;
        const range = new vscode.Range(gl.line, 0, gl.endLine, endLineLen);
        const selRange = new vscode.Range(gl.line, gl.startCol, gl.line, gl.endCol);
        const kind = gl.kind === 'data' ? vscode.SymbolKind.Variable : vscode.SymbolKind.Function;
        const glSym = new vscode.DocumentSymbol(gl.name, getSignatureFromDoc(gl.doc) || gl.dataPreview || '', kind, range, selRange);

        for (const sc of gl.scopedLabels.values()) {
          const scRange = new vscode.Range(sc.line, sc.startCol, sc.line, sc.endCol);
          glSym.children.push(
            new vscode.DocumentSymbol(sc.name, `line ${sc.line + 1}`, vscode.SymbolKind.Key, scRange, scRange)
          );
        }
        symbols.push(glSym);
      }

      return symbols;
    },
  };
}

module.exports = {
  createDefinitionProvider,
  createReferenceProvider,
  createRenameProvider,
  createDocumentSymbolProvider,
};