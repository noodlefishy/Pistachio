'use strict';

const vscode = require('vscode');
const { parseInkDocument, InkWorkspaceIndex } = require('./src/parser');
const { createCompletionProvider } = require('./src/completion');
const { createHoverProvider } = require('./src/hover');
const {
  createDefinitionProvider,
  createReferenceProvider,
  createRenameProvider,
  createDocumentSymbolProvider,
} = require('./src/navigation');
const { analyzeDocument, createCodeActionProvider } = require('./src/diagnostics');

function activate(context) {
  const index = new InkWorkspaceIndex();
  const diagnostics = vscode.languages.createDiagnosticCollection('ink');
  context.subscriptions.push(diagnostics);

  index.indexWorkspace().then(() => {
    for (const doc of vscode.workspace.textDocuments) {
      if (doc.languageId === 'ink') {
        const fileData = index.updateDocument(doc);
        if (fileData) analyzeDocument(doc, fileData, diagnostics);
      }
    }
  });

  const timers = new Map();
  const scheduleAnalyze = (doc) => {
    if (doc.languageId !== 'ink') return;
    const key = doc.uri.toString();
    if (timers.has(key)) clearTimeout(timers.get(key));
    timers.set(
      key,
      setTimeout(() => {
        timers.delete(key);
        const fileData = index.updateDocument(doc);
        if (fileData) analyzeDocument(doc, fileData, diagnostics);
      }, 150)
    );
  };

  context.subscriptions.push(
    vscode.workspace.onDidOpenTextDocument((doc) => {
      if (doc.languageId === 'ink') {
        const fileData = index.updateDocument(doc);
        if (fileData) analyzeDocument(doc, fileData, diagnostics);
      }
    }),
    vscode.workspace.onDidChangeTextDocument((e) => scheduleAnalyze(e.document)),
    vscode.workspace.onDidSaveTextDocument((doc) => scheduleAnalyze(doc)),
    vscode.workspace.onDidCloseTextDocument((doc) => diagnostics.delete(doc.uri))
  );

  const watcher = vscode.workspace.createFileSystemWatcher('**/*.lx');
  watcher.onDidDelete((uri) => index.removeUri(uri));
  watcher.onDidCreate(async (uri) => {
    try {
      const bytes = await vscode.workspace.fs.readFile(uri);
      index.files.set(uri.toString(), parseInkDocument(Buffer.from(bytes).toString('utf8'), uri));
    } catch {
      // Ignore unreadable files
    }
  });
  context.subscriptions.push(watcher);

  const anyInk = { language: 'ink' };
  const fileInk = { language: 'ink', scheme: 'file' };

  context.subscriptions.push(
    vscode.languages.registerCompletionItemProvider(
      anyInk,
      createCompletionProvider(index),
      '.', '$', ' ', '\t', '{'
    ),
    vscode.languages.registerHoverProvider(anyInk, createHoverProvider(index)),
    vscode.languages.registerDefinitionProvider(anyInk, createDefinitionProvider(index)),
    vscode.languages.registerReferenceProvider(anyInk, createReferenceProvider(index)),
    vscode.languages.registerRenameProvider(anyInk, createRenameProvider(index)),
    vscode.languages.registerDocumentSymbolProvider(anyInk, createDocumentSymbolProvider(index)),
    vscode.languages.registerCodeActionsProvider(fileInk, createCodeActionProvider(), {
      providedCodeActionKinds: [vscode.CodeActionKind.QuickFix],
    })
  );
}

function deactivate() {}

module.exports = { activate, deactivate };