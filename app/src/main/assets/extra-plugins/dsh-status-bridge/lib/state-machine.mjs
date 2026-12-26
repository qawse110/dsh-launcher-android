// Pure state machine for dsh-status-bridge. No HTTP or Cordis dependencies.
// Keeps lastText strictly for AI body text so Android TTS never reads tool progress.

const LAST_TEXT_CAP = 2000
const cap = (s) => String(s ?? '').slice(0, LAST_TEXT_CAP)
const PTC_TOOL_NAMES = new Set(['run_code', 'cua_run_code'])
const SECRET_KEY_RE = /pass(word)?|token|secret|api[_-]?key|credential|private[_-]?key|cookie/i

export function ensureProgressFields(state) {
  if (typeof state.phase !== 'string') state.phase = 'model'
  if (typeof state.activityText !== 'string') state.activityText = ''
  if (state.activityDetail === undefined) state.activityDetail = null
  if (state.toolName === undefined) state.toolName = null
  if (state.subToolName === undefined) state.subToolName = null
  if (typeof state.ptcSubCalls !== 'number') state.ptcSubCalls = 0
  if (typeof state.ptcErrors !== 'number') state.ptcErrors = 0
  if (state.stepIndex === undefined) state.stepIndex = null
  if (state.turnIndex === undefined) state.turnIndex = null
  if (typeof state.phaseStartedAt !== 'number') state.phaseStartedAt = 0
  if (typeof state.progressUpdatedAt !== 'number') state.progressUpdatedAt = 0
  if (typeof state.actionId !== 'number') state.actionId = 0
  if (typeof state.actionKind !== 'string' && state.actionKind !== null) state.actionKind = null
  if (typeof state.approvalPending !== 'boolean') state.approvalPending = false
  if (state._topCallIds === undefined) state._topCallIds = []
  if (state._activePtcCallId === undefined) state._activePtcCallId = null
}

export function shortToolLabel(name) {
  const map = {
    read: '读取文件',
    write: '写入文件',
    edit: '修改文件',
    apply_patch: '应用补丁',
    bash: '运行命令',
    fl_bash: '运行命令',
    grep: '搜索内容',
    glob: '查找文件',
    web_search: '网页搜索',
    web_fetch: '读取网页',
    read_page: '读取网页',
    run_code: '运行代码程序',
    cua_run_code: '桌面运行代码',
    subagent: '子代理协作',
    subagent_fork: '子代理协作',
    send_message: '发送协作消息',
  }
  if (map[name]) return map[name]
  const s = String(name || '').replace(/^[a-z]+__/, '')
  return s.length > 16 ? s.slice(0, 16) : s
}

export function summarizeArguments(args, maxLen = 26) {
  if (args == null) return ''
  let obj = args
  if (typeof args === 'string') {
    const t = args.trim()
    if (!t) return ''
    if (t.startsWith('{') || t.startsWith('[')) {
      try { obj = JSON.parse(t) } catch { return cleanDetail(t, maxLen) }
    } else return cleanDetail(t, maxLen)
  }
  if (typeof obj !== 'object') return cleanDetail(String(obj), maxLen)
  // Keys in priority order; never include sensitive keys or code blobs.
  const priority = ['description', 'label', 'title', 'query', 'command', 'cmd', 'file_path', 'path', 'pattern', 'url', 'keyword', 'bv', 'agent']
  for (const k of priority) {
    const v = obj[k]
    if (typeof v === 'string' && v.trim() && !SECRET_KEY_RE.test(k)) return cleanDetail(v, maxLen)
  }
  return ''
}

function cleanDetail(raw, maxLen) {
  return String(raw ?? '').replace(/\s+/g, ' ').trim().slice(0, maxLen)
}

function textFromMessage(message) {
  if (!message || !message.content) return ''
  if (typeof message.content === 'string') return message.content
  if (Array.isArray(message.content)) {
    return message.content.filter((b) => b && b.type === 'text').map((b) => b.text || '').join('')
  }
  return ''
}

function bumpAction(state, kind, now) {
  state.actionId = (state.actionId || 0) + 1
  state.actionKind = kind
}

function setPhase(state, phase, activityText, now, bump = false) {
  const changed = state.phase !== phase
  state.phase = phase
  state.activityText = activityText
  state.phaseStartedAt = changed ? now : (state.phaseStartedAt || now)
  state.progressUpdatedAt = now
  if (bump || changed) bumpAction(state, phase, now)
}

function trackTurnStep(state, data) {
  if (data && typeof data.turn === 'number') state.turnIndex = data.turn
  if (data && typeof data.step === 'number') state.stepIndex = data.step
}

export function createInitialState() {
  const state = {
    status: 'idle',
    sessionId: null,
    lastText: '',
    lastEvent: null,
    updatedAt: 0,
  }
  ensureProgressFields(state)
  return state
}

export function applySessionEvent(state, session, event, streamBufObj) {
  ensureProgressFields(state)
  streamBufObj = streamBufObj || { buf: '' }
  const now = typeof state._nowFn === 'function' ? state._nowFn() : Date.now()
  const sid = (session && typeof session === 'object' ? (session.id ?? session.header?.id) : session) ?? null
  const type = event?.type
  const data = event?.data || {}
  if (!type) return state

  // Multi-session guard: do not let background sessions overwrite an active tracked turn.
  if (sid !== state.sessionId) {
    const canTakeOver = state.status !== 'running' && (type === 'turn/start' || type === 'user/message')
    if (!canTakeOver) return state
    state.sessionId = sid
  }

  state.updatedAt = now
  state.lastEvent = type

  switch (type) {
    case 'turn/start':
      state.status = 'running'
      state.lastText = ''
      streamBufObj.buf = ''
      state.ptcSubCalls = 0
      state.ptcErrors = 0
      state._topCallIds = []
      state._activePtcCallId = null
      state.approvalPending = false
      state.toolName = null
      state.subToolName = null
      state.activityDetail = ''
      trackTurnStep(state, data)
      setPhase(state, 'model', '模型思考中', now, true)
      break

    case 'user/message':
      state.status = 'running'
      if (state.phase !== 'ptc') {
        state.phase = 'model'
        state.activityText = state.toolName ? '收到补充指令' : '收到消息，处理中'
        state.progressUpdatedAt = now
      }
      break

    case 'step/start':
      state.status = 'running'
      trackTurnStep(state, data)
      if (state.phase !== 'approval' && state.phase !== 'compact') {
        setPhase(state, 'model', '模型思考中', now, false)
      }
      break

    case 'assistant/chunk': {
      const chunk = data?.chunk
      if (chunk?.type === 'text-delta' && typeof chunk.text === 'string') {
        streamBufObj.buf += chunk.text
        state.lastText = cap(streamBufObj.buf)
      } else if (chunk?.type === 'block' && chunk.block?.type === 'text' && typeof chunk.block.text === 'string') {
        streamBufObj.buf += chunk.block.text
        state.lastText = cap(streamBufObj.buf)
      } else {
        break
      }
      // A real model text token arrived: we are back in model phase unless awaiting approval.
      if (state.status === 'running' && state.phase !== 'approval' && state.phase !== 'compact') {
        setPhase(state, 'model', '正在输出回复', now, false)
      }
      break
    }

    case 'assistant/message': {
      state.status = 'running'
      const text = textFromMessage(data?.message)
      if (text) state.lastText = cap(text)
      streamBufObj.buf = ''
      if (state.phase !== 'approval' && state.phase !== 'compact') {
        setPhase(state, 'model', '模型思考中', now, false)
      }
      break
    }

    case 'tool/call': {
      if (state.status !== 'running') state.status = 'running'
      const name = String(data?.name || 'tool')
      const id = data?.callId != null ? String(data.callId) : ''
      if (id && !state._topCallIds.includes(id)) {
        state._topCallIds.push(id)
        if (state._topCallIds.length > 32) state._topCallIds.shift()
      }
      const isPtc = PTC_TOOL_NAMES.has(name)
      state.toolName = name
      state.activityDetail = summarizeArguments(data?.arguments)
      state.ptcErrors = 0
      if (isPtc) {
        state._activePtcCallId = id || null
        state.ptcSubCalls = 0
        state.subToolName = null
        setPhase(state, 'ptc', '运行 PTC 代码程序', now, true)
      } else {
        state.subToolName = null
        setPhase(state, 'tool', '调用 ' + shortToolLabel(name), now, true)
      }
      break
    }

    case 'tool/ptc-dispatch-start': {
      state.status = 'running'
      if (state.phase !== 'ptc' || !state.phaseStartedAt) state.phaseStartedAt = now
      state.phase = 'ptc'
      state.ptcSubCalls = (state.ptcSubCalls || 0) + 1
      state.subToolName = String(data?.name || 'tool')
      state.activityDetail = summarizeArguments(data?.arguments)
      const extra = state.ptcErrors > 0 ? '（含 ' + state.ptcErrors + ' 失败）' : ''
      state.activityText = 'PTC 调用 ' + shortToolLabel(state.subToolName) + ' · 第 ' + state.ptcSubCalls + ' 次' + extra
      state.progressUpdatedAt = now
      // Intentionally do NOT bump actionId: child steps update text/count without firing TTS.
      break
    }

    case 'tool/ptc-dispatch': {
      state.status = 'running'
      state.phase = 'ptc'
      if (data?.isError) state.ptcErrors = (state.ptcErrors || 0) + 1
      state.progressUpdatedAt = now
      break
    }

    case 'tool/result': {
      state.status = 'running'
      const callId = data?.message?.source?.callId ?? data?.message?.toolCallId ?? data?.message?.content?.[0]?.toolCallId ?? null
      if (callId && state._activePtcCallId && String(callId) === String(state._activePtcCallId)) {
        state._activePtcCallId = null
      }
      if (callId && state._topCallIds.includes(String(callId))) {
        state._topCallIds = state._topCallIds.filter((c) => c !== String(callId))
      }
      // Once a top-level call finishes (and we are not still inside a PTC program), hand back to model.
      if (!state.approvalPending && state.phase !== 'compact') {
        const stillInPtc = state.phase === 'ptc' && state._activePtcCallId != null
        if (!stillInPtc) {
          state.subToolName = null
          setPhase(state, 'model', '整理结果并思考下一步', now, false)
        }
      }
      break
    }

    case 'approval/asked': {
      state.status = 'running'
      state.approvalPending = true
      setPhase(state, 'approval', '等待审批：' + shortToolLabel(String(data?.toolName || 'tool')), now, true)
      break
    }

    case 'approval/decided': {
      state.approvalPending = false
      if (state.phase === 'approval') {
        const nextPhase = state._activePtcCallId ? 'ptc' : (state.toolName ? 'tool' : 'model')
        setPhase(state, nextPhase, nextPhase === 'ptc' ? '继续运行 PTC 代码程序' : '继续执行任务', now, false)
      }
      break
    }

    case 'compaction/start':
      setPhase(state, 'compact', '上下文压缩中', now, true)
      break

    case 'compaction/end':
      if (state.phase === 'compact') {
        setPhase(state, 'model', '继续生成回复', now, false)
      }
      break

    case 'llm/retry': {
      const n = Number(data?.retry) || 1
      setPhase(state, 'retry', '模型请求重试（第 ' + n + ' 次）', now, false)
      break
    }

    case 'turn/end': {
      const kind = data?.reason?.kind
      if (kind === 'error') {
        state.status = 'failed'
        const msg = data?.reason?.error?.message
        if (msg) state.lastText = cap('出错：' + msg)
      } else {
        state.status = 'finished'
      }
      state.phase = 'model'
      state.phaseStartedAt = 0
      state.ptcSubCalls = 0
      state._topCallIds = []
      state._activePtcCallId = null
      state.approvalPending = false
      state.subToolName = null
      state.activityDetail = ''
      state.actionKind = null
      state.progressUpdatedAt = now
      break
    }

    default:
      break
  }
  return state
}
