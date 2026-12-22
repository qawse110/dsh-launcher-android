import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath, pathToFileURL } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = (p) => fs.readFileSync(path.join(root, p), 'utf8');
const clientSource = read('lib/client.js');

class FakeElement {
  constructor(tag) { this.tagName = tag.toUpperCase(); this.children = []; this.parentNode = null; this.attributes = new Map(); this.textContent = ''; this._id = ''; }
  set id(value) { this._id = value; }
  get id() { return this._id; }
  setAttribute(name, value) { this.attributes.set(name, String(value)); if (name === 'id') this._id = String(value); }
  getAttribute(name) { return this.attributes.has(name) ? this.attributes.get(name) : null; }
  appendChild(child) { if (child.parentNode) child.parentNode.removeChild(child); this.children.push(child); child.parentNode = this; return child; }
  removeChild(child) { const i = this.children.indexOf(child); assert.notEqual(i, -1, 'removing an attached child'); this.children.splice(i, 1); child.parentNode = null; return child; }
}
function makeDocument() {
  const head = new FakeElement('head');
  return { head, documentElement: head, createElement: (tag) => new FakeElement(tag), getElementById: (id) => head.children.find((c) => c.id === id) || null };
}
function loadClient(document) {
  let definition;
  const sandbox = { window: { __ModuleLoader__: { load(d) { definition = d; } } } };
  if (document) sandbox.document = document;
  vm.runInNewContext(clientSource, sandbox, { filename: 'lib/client.js' });
  assert.ok(definition, 'client registers with the DSH module loader');
  const mod = definition.factory(() => { throw new Error('patch must not require any host module'); });
  return { definition, mod, sandbox };
}
function mount(mod) {
  let effectCalls = 0; let label; let teardown;
  mod.apply({ effect(fn, why) { effectCalls++; label = why; teardown = fn(); } });
  assert.equal(effectCalls, 1);
  return { label, dispose: teardown };
}

test('manifest declares a private bundle with a platform web client and no injected services', () => {
  const pkg = JSON.parse(read('package.json'));
  assert.equal(pkg.name, '@dsh-external/dsh-advisor-mobile-patch');
  assert.equal(pkg.version, '0.1.0');
  assert.equal(pkg.type, 'module');
  assert.equal(pkg.exports['./client'], './lib/client.js');
  assert.equal(pkg.dsh.bundle.patch, './cordis.patch.yml');
  assert.equal(pkg.dsh.client.platform, 'web');
  assert.deepEqual(pkg.dsh.client.inject, []);
  assert.equal(pkg.dependencies, undefined);
  for (const rel of ['lib/index.js', 'lib/client.js', 'cordis.patch.yml', 'README.md', 'LICENSE']) assert.ok(fs.existsSync(path.join(root, rel)), rel);
  const patch = read('cordis.patch.yml');
  assert.match(patch, /- id: dsh-advisor-mobile-patch/);
  assert.match(patch, /name: '@dsh-external\/dsh-advisor-mobile-patch'/);
});

test('server entry is inert and has no imports or side effects', async () => {
  const mod = await import(pathToFileURL(path.join(root, 'lib/index.js')).href);
  assert.equal(mod.name, 'dsh-advisor-mobile-patch');
  assert.deepEqual(mod.inject, []);
  assert.equal(mod.apply(), undefined);
  assert.doesNotMatch(read('lib/index.js'), /\bimport\b|\brequire\b|\bprocess\b|\bfetch\b/);
});

test('client exports the loader contract without touching a DOM at load time', () => {
  const { definition, mod } = loadClient();
  assert.equal(definition.id, '@dsh-external/dsh-advisor-mobile-patch');
  assert.equal(mod.name, 'dsh-advisor-mobile-patch-client');
  assert.deepEqual(Array.from(mod.inject), []);
  assert.equal(typeof mod.apply, 'function');
  assert.equal(mod.STYLE_ID, 'dsh-advisor-mobile-patch');
  assert.equal(mod.apply({}), undefined, 'no document means a safe no-op');
});

test('ctx.effect mounts exactly one scoped style and its disposer removes it', () => {
  const doc = makeDocument();
  const { mod } = loadClient(doc);
  const { label, dispose } = mount(mod);
  assert.match(label, /^dsh-advisor-mobile-patch: /);
  assert.equal(doc.head.children.length, 1);
  const style = doc.getElementById('dsh-advisor-mobile-patch');
  assert.equal(style.tagName, 'STYLE');
  assert.equal(style.getAttribute('data-dsh-advisor-mobile-patch'), '0.1.0');
  assert.equal(style.textContent, mod.ADVISOR_MOBILE_CSS);
  dispose(); assert.equal(doc.head.children.length, 0);
  dispose(); assert.equal(doc.head.children.length, 0, 'dispose is idempotent');
});

test('hot reload replaces the previous style and an old disposer cannot remove the new one', () => {
  const doc = makeDocument();
  const first = loadClient(doc); const m1 = mount(first.mod);
  const oldStyle = doc.getElementById('dsh-advisor-mobile-patch');
  const second = loadClient(doc); const m2 = mount(second.mod);
  const newStyle = doc.getElementById('dsh-advisor-mobile-patch');
  assert.notEqual(newStyle, oldStyle);
  assert.equal(oldStyle.parentNode, null);
  assert.equal(doc.head.children.length, 1);
  m1.dispose(); assert.equal(doc.getElementById('dsh-advisor-mobile-patch'), newStyle, 'new instance survives old cleanup');
  m2.dispose(); assert.equal(doc.head.children.length, 0);
});

test('one mobile-only media block holds the measured layout and touch rules', () => {
  const { mod } = loadClient();
  const css = mod.ADVISOR_MOBILE_CSS;
  const clean = css.replace(/\/\*[\s\S]*?\*\//g, '').trim();
  assert.equal((clean.match(/@media/g) || []).length, 1);
  assert.ok(clean.startsWith('@media (max-width: 620px) {'));
  assert.ok(clean.endsWith('}'));
  const body = clean.slice('@media (max-width: 620px) {'.length, -1);
  assert.equal((body.match(/{/g) || []).length, (body.match(/}/g) || []).length);
  const rules = [...body.matchAll(/([^{}]+)\{([^{}]+)\}/g)];
  assert.equal(rules.length, 14);
  for (const [, rawSelector, decl] of rules) {
    for (const selector of rawSelector.split(',').map((s) => s.trim()).filter(Boolean)) assert.ok(selector.startsWith('.dsh-ma-root '), selector);
    assert.doesNotMatch(decl, /url\s*\(|@import|expression\s*\(/i);
  }
  const rule = (selector) => rules.find(([, s]) => s.trim().replace(/\s+/g, ' ') === selector);
  const must = [
    ['.dsh-ma-root .dsh-ma-row', ['flex-wrap: wrap !important', 'align-items: flex-start !important']],
    ['.dsh-ma-root .dsh-ma-row > .dsh-ma-row-copy', ['flex: 1 1 200px !important', 'min-width: 0 !important']],
    ['.dsh-ma-root .dsh-ma-row > .dsh-ma-mode-control', ['flex: 1 1 100% !important', 'width: auto !important', 'max-width: 100% !important']],
    ['.dsh-ma-root .dsh-ma-row > .dsh-ma-mode-control > .dsh-ma-select-wrap', ['width: 100% !important', 'min-width: 0 !important']],
    ['.dsh-ma-root .dsh-ma-row .dsh-ma-select', ['width: 100% !important', 'min-width: 0 !important', 'height: 44px !important']],
    ['.dsh-ma-root .dsh-ma-btn', ['min-height: 44px !important', 'height: auto !important']],
    ['.dsh-ma-root .dsh-ma-switch', ['width: 52px !important', 'height: 32px !important']],
    ['.dsh-ma-root .dsh-ma-switch::after', ['left: 4px !important', 'top: 4px !important', 'width: 24px !important', 'height: 24px !important']],
    ['.dsh-ma-root .dsh-ma-switch[aria-checked="true"]::after', ['transform: translateX(20px) !important']],
    ['.dsh-ma-root .dsh-ma-prompt-toolbar > .dsh-ma-select-wrap', ['width: 100% !important', 'min-width: 0 !important']],
    ['.dsh-ma-root .dsh-ma-prompt-toolbar .dsh-ma-select', ['width: 100% !important', 'height: 44px !important']],
    ['.dsh-ma-root .dsh-ma-prompt-name', ['flex: 1 1 100% !important', 'width: 100% !important', 'height: 44px !important']],
  ];
  for (const [selector, needles] of must) {
    const found = rule(selector); assert.ok(found, 'missing rule: ' + selector);
    for (const needle of needles) assert.ok(found[2].includes(needle), selector + ' lacks ' + needle);
  }
});

test('client stays presentation-only and needs no host module, network, storage or secrets', () => {
  for (const forbidden of [/\bfetch\s*\(/, /XMLHttpRequest/, /WebSocket/, /localStorage/, /sessionStorage/, /document\.cookie/, /https?:\/\//, /Authorization/, /API[_ -]?[Kk]ey/, /\beval\s*\(/, /innerHTML/]) {
    assert.doesNotMatch(clientSource, forbidden);
  }
  assert.match(clientSource, /createElement\("style"\)/);
  assert.match(clientSource, /removeChild\(style\)/);
});
