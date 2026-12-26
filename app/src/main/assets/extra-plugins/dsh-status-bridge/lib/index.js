/**
 * dsh-status-bridge — dsh runtime → Android launcher 桥接插件。
 *
 * 监听宿主 session/event，把 dsh 运行状态（idle/running/finished）、最近
 * AI 正文片段以及 PTC/工具/审批/压缩/重试阶段的结构化进度通过本地 HTTP
 * 暴露给 Android 悬浮窗/通知服务。
 *
 * 默认端口 3190，可用环境变量 DSH_STATUS_BRIDGE_PORT 覆盖。
 */
import { createServer } from 'node:http'
import { applySessionEvent, ensureProgressFields } from './state-machine.mjs'

export const name = 'dsh-status-bridge'

const PORT = Number(process.env.DSH_STATUS_BRIDGE_PORT || 3190)

let server = null
// 状态放 globalThis 单例：HTTP 处理器与事件订阅可能分属新旧两次热重载的模块实例，
// 若各自持有私有 state，会出现「新实例收事件、旧实例服务 HTTP」导致 /status 冻结。
// 共享同一对象后，任一实例的 applySessionEvent 写入都能被服务端读到。
const state = globalThis.__dshStatusBridgeState ?? (globalThis.__dshStatusBridgeState = {
  status: 'idle',
  sessionId: null,
  lastText: '',
  lastEvent: null,
  updatedAt: 0,
})
ensureProgressFields(state)
// 流式正文累积缓冲同样挂在 globalThis 上，避免热重载切换实例时把当前段正文清空；
// lastText 只放 AI 正文，不放工具/进度文案，Android 端 TTS 只朗读正文不被刷屏。
const streamBufObj = globalThis.__dshStatusBridgeBuf ?? (globalThis.__dshStatusBridgeBuf = { buf: '' })

function sendJson(res, payload, statusCode = 200) {
  const body = JSON.stringify(payload)
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    'Access-Control-Allow-Origin': '*',
  })
  res.end(body)
}

// 单飞合成服务：监听失败（如重启瞬间的端口竞争）按 3s 退避重试至多 60s，
// 并由守卫定时器周期性自愈。成功后经 globalThis 跨热重载复用。
function ensureServer(attempt = 0) {
  const g = globalThis
  if (g.__dshStatusBridgeServer?.listening) {
    try { g.__dshStatusBridgeServer.close() } catch (_) {}
    g.__dshStatusBridgeServer = null
  }
  const s = createServer((req, res) => {
    const url = (req.url || '/').split('?')[0]
    if (url === '/' || url === '/status') {
      // _topCallIds 是内部去重辅助，不随接口外发。
      const out = { ...state }
      delete out._topCallIds
      delete out._activePtcCallId
      delete out._nowFn
      sendJson(res, out)
    } else if (url === '/health') {
      sendJson(res, { ok: true, port: PORT })
    } else {
      sendJson(res, { error: 'not found' }, 404)
    }
  })
  s.on('error', (err) => {
    console.error('[dsh-status-bridge] server error', err?.code || err?.message || err)
    if (g.__dshStatusBridgeServer === s) g.__dshStatusBridgeServer = null
    if (attempt < 20) setTimeout(() => ensureServer(attempt + 1), 3000)
  })
  s.listen(PORT, '127.0.0.1', () => {
    g.__dshStatusBridgeServer = s
    console.log('[dsh-status-bridge] listening on http://127.0.0.1:' + PORT)
  })
  server = s
}

// 守卫：任何原因导致的掉线都会在 ≤15s 内被重新拉起
setInterval(() => {
  const g = globalThis
  if (!g.__dshStatusBridgeServer?.listening) {
    console.warn('[dsh-status-bridge] guard: server down, restarting')
    ensureServer(0)
  }
}, 15000).unref?.()

export function apply(ctx) {
  const onEvent = (session, event) => {
    try {
      applySessionEvent(state, session, event, streamBufObj)
    } catch (e) {
      console.error('[dsh-status-bridge] updateState error', e?.message || e)
    }
  }
  ctx.on('session/event', onEvent)
  ensureServer()
  return {
    dispose() {
      // server 常驻进程生命周期内可用；热重载时经 globalThis 单例由新实例接管，
      // 本实例只解绑事件订阅，不关端口。
    },
  }
}
