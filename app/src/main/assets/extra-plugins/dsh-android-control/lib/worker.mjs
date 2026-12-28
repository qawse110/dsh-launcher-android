import vm from 'node:vm'
import util from 'node:util'
import { parentPort, workerData } from 'node:worker_threads'

const rpcs = new Map(); let nextRpc = 1
function rpc(method, args, timeoutMs) {
  const id = nextRpc++
  return new Promise((resolve, reject) => { rpcs.set(id, { resolve, reject }); parentPort.postMessage({ type: 'rpc', id, method, args: args || {}, timeoutMs }) })
}
parentPort.on('message', (msg) => {
  if (msg?.type === 'rpc-result') { const p = rpcs.get(msg.id); rpcs.delete(msg.id); if (!p) return; if (msg.ok) p.resolve(msg.result); else p.reject(Object.assign(new Error(msg.error?.message || '原生操作失败'), { code: msg.error?.code || 'CONTROL_ERROR' })) }
  else if (msg?.type === 'run') run(msg).catch(() => {})
})
const point = (p, name) => {
  if (Array.isArray(p) && p.length === 2) return { x: Number(p[0]), y: Number(p[1]) }
  if (p && typeof p === 'object' && Number.isFinite(Number(p.x)) && Number.isFinite(Number(p.y))) return { x: Number(p.x), y: Number(p.y) }
  throw Object.assign(new Error(name + ' requires [x,y] or {x,y}'), { code: 'INVALID_ARGUMENT' })
}
function makeWindow(ownerPackage) {
  const win = {
    appId: ownerPackage,
    async getAccessibilityTree(options = {}) { return await rpc('getState', options) },
    async getState(options = {}) { return await rpc('getState', options) },
    async getScreenshot() { const r = await rpc('screenshot', {}); return { kind: 'screenshot', ...r } },
    async click(target, options = {}) {
      if (typeof target === 'string') return await rpc('click', { id: target })
      const p = point(target, 'click'); return await rpc('click', { x: p.x, y: p.y, holdMs: options.holdMs })
    },
    async longClick(target, options = {}) {
      const { durationMs, ...rest } = options
      if (typeof target === 'string') return await rpc('longClick', { id: target, durationMs: durationMs || rest.ms || 800 })
      const p = point(target, 'longClick'); return await rpc('longClick', { x: p.x, y: p.y, durationMs: durationMs || rest.ms || 800 })
    },
    async swipe(from, to, options = {}) { const a = point(from, 'swipe.from'), b = point(to, 'swipe.to'); return await rpc('swipe', { x1: a.x, y1: a.y, x2: b.x, y2: b.y, durationMs: options.durationMs || options.ms || 300 }) },
    async drag(from, to, options = {}) { return await win.swipe(from, to, { durationMs: options.durationMs || 500 }) },
    async scroll(direction, options = {}) {
      const caps = await rpc('getCapabilities', {}); const w = caps.screen.width, h = caps.screen.height; const d = String(direction || 'down').toLowerCase(); const frac = Math.min(0.8, Math.max(0.1, Number(options.fraction ?? options.amount ?? 0.45))); const ms = options.durationMs || 350
      if (d === 'down' || d === 'up') { const x = w / 2; const hi = h * (0.72); const lo = h * (0.72 - frac * 0.8); if (d === 'down') return await win.swipe([x, hi], [x, Math.max(h * 0.12, lo)], { durationMs: ms }); return await win.swipe([x, lo], [x, hi], { durationMs: ms }) }
      if (d === 'left' || d === 'right') { const y = h / 2; const hi = w * 0.8; const lo = w * (0.8 - frac * 0.6); if (d === 'left') return await win.swipe([hi, y], [Math.max(w * 0.12, lo), y], { durationMs: ms }); return await win.swipe([lo, y], [hi, y], { durationMs: ms }) }
      throw Object.assign(new Error('scroll direction must be up/down/left/right'), { code: 'INVALID_ARGUMENT' })
    },
    async typeText(text, options = {}) { return await rpc('typeText', { text: String(text), ...(options.id ? { id: options.id } : {}) }) },
    async pressKey(key) { return await rpc('pressKey', { key: String(key) }) },
  }
  return win
}
function makeApp(info) {
  const win = makeWindow(info.packageName)
  return {
    ...info,
    async getWindows() { return [win] },
    async getWindow() { return win },
    async launch() { return await rpc('launchApp', { packageName: info.packageName }) },
    async forceStop() { return await rpc('forceStop', { packageName: info.packageName }) },
    getAccessibilityTree: win.getAccessibilityTree, getState: win.getState, getScreenshot: win.getScreenshot,
    click: win.click, longClick: win.longClick, swipe: win.swipe, drag: win.drag, scroll: win.scroll, typeText: win.typeText, pressKey: win.pressKey,
  }
}
const phone = Object.freeze({
  async getCapabilities() { return await rpc('getCapabilities', {}) },
  async listApps() { return await rpc('listApps', {}) },
  async getApp(selector) { if (!selector) throw Object.assign(new Error('getApp requires package name or app label'), { code: 'INVALID_ARGUMENT' }); return makeApp(await rpc('getApp', { selector: String(selector) })) },
  async launchApp(selector) { const app = await phone.getApp(selector); return await app.launch() },
  async getState(options = {}) { return await rpc('getState', options) },
  async getAccessibilityTree(options = {}) { return await rpc('getState', options) },
  async getScreenshot() { const r = await rpc('screenshot', {}); return { kind: 'screenshot', ...r } },
  async click(target, options = {}) { return await makeWindow('current').click(target, options) },
  async longClick(target, options = {}) { return await makeWindow('current').longClick(target, options) },
  async swipe(from, to, options = {}) { return await makeWindow('current').swipe(from, to, options) },
  async drag(from, to, options = {}) { return await makeWindow('current').drag(from, to, options) },
  async scroll(direction, options = {}) { return await makeWindow('current').scroll(direction, options) },
  async typeText(text, options = {}) { return await makeWindow('current').typeText(text, options) },
  async pressKey(key) { return await rpc('pressKey', { key: String(key) }) },
  async shell(command, options = {}) { if (typeof command !== 'string' || !command.trim()) throw Object.assign(new Error('shell requires a non-empty command string'), { code: 'INVALID_ARGUMENT' }); return await rpc('shell', { command, backend: options.backend || 'auto' }, 150000) },
})
const persisted = Object.create(null)
const sandbox = Object.create(null)
const context = vm.createContext(sandbox)
function transform(code, names) {
  return code.replace(/(^|[;\n])([ \t]*)(const|let|var)\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*=/gm, (_m, prefix, ws, _kind, name) => { names.add(name); return prefix + ws + name + ' =' })
}
async function run(msg) {
  const lines = []
  const safeInspect = (...vals) => {
    for (const v of vals) {
      if (v && v.kind === 'screenshot' && v.path) lines.push('[screenshot saved: ' + v.path + ' (' + v.mime + ', backend ' + (v.backend || 'unknown') + ') — call read_image on this path in a separate tool step to view pixels]')
      else lines.push(util.inspect(v, { depth: 6, colors: false, breakLength: 110, maxArrayLength: 160, maxStringLength: 500 }))
    }
  }
  const safeConsole = Object.freeze({ log: (...a) => { lines.push(a.map((x) => typeof x === 'string' ? x : util.inspect(x, { depth: 4, colors: false })).join(' ')) }, info: (...a) => safeConsole.log(...a), warn: (...a) => safeConsole.log(...a), error: (...a) => safeConsole.log(...a) })
  const sleep = (ms) => new Promise((r) => setTimeout(r, Math.min(Math.max(0, Number(ms) || 0), 5000)))
  try {
    const names = new Set(Object.keys(persisted))
    const transformed = transform(String(msg.code || ''), names)
    const decls = [...names].map((n) => 'let ' + n + ' = __state[' + JSON.stringify(n) + '];').join('\n')
    const stores = [...names].map((n) => '__state[' + JSON.stringify(n) + '] = ' + n + ';').join('\n')
    const source = '(async function(phone, inspect, console, sleep, __state) {\n' + decls + '\ntry { return await (async () => {\n' + transformed + '\n})() } finally {\n' + stores + '\n}\n})'
    const factory = new vm.Script(source, { filename: 'phone_run_code.js' }).runInContext(context)
    let value
    try { value = await factory(phone, safeInspect, safeConsole, sleep, persisted) } catch (e) { throw Object.assign(new Error(String(e?.message || e)), { code: 'SCRIPT_ERROR' }) }
    if (value !== undefined) lines.push('=> ' + util.inspect(value, { depth: 5, colors: false, maxArrayLength: 100, maxStringLength: 400 }))
    parentPort.postMessage({ type: 'result', id: msg.id, text: lines.length ? lines.join('\n') : '(no output; use inspect(...) to show values)' })
  } catch (e) {
    const prefix = e?.code ? '[' + e.code + '] ' : ''
    parentPort.postMessage({ type: 'error', id: msg.id, code: e?.code || 'SCRIPT_ERROR', message: lines.length ? lines.join('\n') + '\n' + prefix + String(e?.message || e) : prefix + String(e?.message || e) })
  }
}
