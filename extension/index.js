/**
 * Mindustry 的 Coopanion World：把游戏内 Mindustry Bridge 模组的本机 HTTP JSON 接口
 * 翻成桌宠工具。World 只做 HTTP 客户端，不加载 DLL、不碰游戏内存。
 */
import { readdir, readFile } from 'node:fs/promises'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'

const WORLD_ID = 'mindustry'
const ENV_PROMPT_FILE = fileURLToPath(new URL('./ENV_PROMPT.md', import.meta.url))
const TOOL_PREFIX = 'md_'
const SERVICE = 'mindustry-bridge'
const PORT_FIRST = 8095
const PORT_LAST = 8104
const PUSH_TYPES = new Set(['wave', 'game_over', 'world_load', 'state', 'core_low', 'player_dead'])
const ACT_KEYS = ['x', 'y', 'tx', 'ty', 'block', 'rotation', 'instant', 'on', 'target', 'map', 'mode', 'id', 'name']

function endpointDir() {
  const base = process.env.LOCALAPPDATA || join(homedir(), 'AppData', 'Local')
  return join(base, 'MindustryBridge', 'endpoints')
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

async function httpBinary(base, path, options = {}) {
  const timeoutMs = options.timeoutMs ?? 20000
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)
  try {
    const response = await fetch(base + path, {
      method: 'GET',
      headers: { accept: 'image/png' },
      signal: controller.signal,
    })
    if (!response.ok) {
      const text = await response.text()
      return { ok: false, status: response.status, bytes: null, contentType: response.headers.get('content-type') ?? '', error: text }
    }
    const bytes = new Uint8Array(await response.arrayBuffer())
    return { ok: true, status: response.status, bytes, contentType: response.headers.get('content-type') ?? '', error: '' }
  } catch (error) {
    return { ok: false, status: 0, bytes: null, contentType: '', error: error?.message ?? String(error) }
  } finally {
    clearTimeout(timer)
  }
}

async function httpJson(base, path, options = {}) {
  const timeoutMs = options.timeoutMs ?? 5000
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)
  try {
    const response = await fetch(base + path, {
      method: options.method ?? 'GET',
      headers: { 'content-type': 'application/json', accept: 'application/json' },
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      signal: controller.signal,
    })
    const text = await response.text()
    let json = null
    try {
      json = text ? JSON.parse(text) : null
    } catch {
      json = null
    }
    return { ok: response.ok, status: response.status, json, text }
  } catch (error) {
    return { ok: false, status: 0, json: null, text: '', error: error?.message ?? String(error) }
  } finally {
    clearTimeout(timer)
  }
}

/** 端点文件 + 8095–8104 端口扫描，找出活着的 Mindustry Bridge。 */
async function discoverWindows(config) {
  const found = []
  const seen = new Set()
  let entries = []
  try {
    entries = await readdir(endpointDir())
  } catch {
    entries = []
  }
  for (const name of entries) {
    if (!name.endsWith('.json')) continue
    try {
      const meta = JSON.parse(await readFile(join(endpointDir(), name), 'utf8'))
      if (!meta?.port) continue
      const port = Number(meta.port)
      if (seen.has(port)) continue
      seen.add(port)
      found.push({ port, fileRole: meta.role, pid: meta.pid, startedAt: meta.startedAt })
    } catch {
      // 半截文件或坏 JSON，靠端口扫描兜底。
    }
  }
  for (let port = PORT_FIRST; port <= PORT_LAST; port += 1) {
    if (!seen.has(port)) found.push({ port, fileRole: undefined })
  }

  const timeoutMs = Math.min(Number(config.timeoutMs) || 5000, 1500)
  const checks = found.map(async (candidate) => {
    const base = `http://127.0.0.1:${candidate.port}`
    const health = await httpJson(base, '/health', { timeoutMs })
    if (!health.ok || !health.json || health.json.service !== SERVICE) return null
    return {
      base,
      port: candidate.port,
      role: health.json.role ?? candidate.fileRole ?? 'unknown',
      pid: health.json.pid ?? candidate.pid,
      startedAt: candidate.startedAt ?? '',
      health: health.json,
    }
  })
  // Old game instances can leave endpoint files whose bridges still hold ports but no
  // longer answer /health. Check candidates in parallel so those timeouts do not delay
  // discovery of the one responsive current instance.
  const alive = (await Promise.all(checks)).filter(Boolean)
  return alive
}

function pickWindow(windows, preferred) {
  if (!windows.length) return null
  if (preferred) {
    const trimmed = String(preferred).trim().replace(/\/+$/, '')
    const exact = windows.find((w) => w.base === trimmed)
    if (exact) return exact
  }
  const rank = { singleplayer: 0, host: 1, client: 2, server: 3, unknown: 4 }
  return [...windows].sort((a, b) => {
    const byRole = (rank[a.role] ?? 9) - (rank[b.role] ?? 9)
    if (byRole !== 0) return byRole
    return String(b.startedAt).localeCompare(String(a.startedAt))
  })[0]
}

function clampInt(value, fallback, min, max) {
  const n = Number(value)
  if (!Number.isFinite(n)) return fallback
  return Math.max(min, Math.min(max, Math.round(n)))
}

function describeEvent(event) {
  const data = event?.data ?? {}
  const type = String(event?.type ?? '')
  switch (type) {
    case 'wave': {
      const core = data.coreMaxHealth > 0
        ? `核心 ${Math.round(data.coreHealth ?? 0)}/${Math.round(data.coreMaxHealth)}（${Math.round((data.coreFraction ?? 0) * 100)}%）`
        : '没有核心数据'
      return `第 ${data.wave ?? '?'} 波开始了，${core}。用 md_view 看局面，决定布防/移动/补建筑。`
    }
    case 'game_over':
      return `本局结束：${data.winner ?? 'unknown'} 获胜${data.won ? '（你这边赢了）' : ''}。要开新局先 md_maps 看地图，并先问过主人。`
    case 'world_load':
      return `地图已加载：${data.map ?? '?'}（${data.width ?? '?'}×${data.height ?? '?'} 格）。用 md_view 看局面。`
    case 'state':
      return `游戏状态变为 ${data.to ?? '?'}。`
    case 'core_low':
      return `核心血量只剩 ${Math.round(data.health ?? 0)}/${Math.round(data.maxHealth ?? 0)}（${Math.round((data.fraction ?? 0) * 100)}%），低于 30%。用 md_view 看敌人和防线。`
    case 'player_dead':
      return '你的玩家单位死了，正在等重生。'
    case 'move_arrived':
      return `已经移动到目标附近（${Math.round(data.x ?? 0)}, ${Math.round(data.y ?? 0)}）。`
    case 'target_lost':
      return `射击目标 ${data.targetId ?? '?'} 已丢失（死亡、换队或消失）。`
    default:
      return type ? `事件 ${type}` : null
  }
}

function hostEventType(type) {
  if (type === 'core_low' || type === 'player_dead') return 'mindustry.attention'
  if (type === 'world_load') return 'mindustry.world'
  return `mindustry.${type}`
}

function compactState(raw, full = false, detailed = false) {
  if (!raw || typeof raw !== 'object') return raw
  const state = { ...raw }
  const limit = full ? Number.MAX_SAFE_INTEGER : 24
  for (const key of ['units', 'enemies', 'buildings']) {
    if (!Array.isArray(state[key])) continue
    const listLimit = key === 'buildings' && detailed && !full ? 64 : limit
    state[key] = state[key].slice(0, listLimit)
  }
  if (Array.isArray(state.cores)) state.cores = state.cores.slice(0, full ? Number.MAX_SAFE_INTEGER : 8)
  if (!full) {
    state.note = detailed
      ? 'units/enemies 最多 24；detailed 模式 buildings 最多 64（其他列表截断）；需要完整列表用 full=true'
      : '列表已截断（units/enemies/buildings 最多 24 条）；需要完整列表用 md_view full=true'
  }
  return state
}

function create(ctx) {
  const cfg = () => ctx.cfg
  let host = null
  let timer = null
  let inflight = false
  let waiting = 0
  let lastSeq = 0
  let lastBase = ''
  let lastOkAt = 0
  let lastHealth = null
  let lastState = null

  const errorOf = (error) => (error?.message ?? String(error))

  async function resolveBase(force = false) {
    const configured = String(cfg().baseUrl ?? '').trim().replace(/\/+$/, '')
    if (configured) {
      lastBase = configured
      return configured
    }
    const now = Date.now()
    if (!force && lastBase && now - lastOkAt < 5000) return lastBase
    const windows = await discoverWindows(cfg())
    const picked = pickWindow(windows)
    lastBase = picked?.base ?? ''
    lastOkAt = picked ? Date.now() : 0
    return lastBase
  }

  async function request(path, options = {}) {
    const base = await resolveBase()
    if (!base) {
      throw new Error('没有找到运行中的 Mindustry 桥接：确认游戏已启动，并在 Mods 里启用了 Mindustry Bridge')
    }
    const timeoutMs = Number(options.timeoutMs) || Number(cfg().timeoutMs) || 5000
    const result = await httpJson(base, path, { ...options, timeoutMs })
    if (result.status === 0) {
      const aborted = /abort|timeout/i.test(String(result.error ?? ''))
      if (!aborted) {
        lastBase = ''
        lastOkAt = 0
      }
      const failure = new Error(aborted ? `请求超时：${base}${path}` : `连不上 ${base}${path}：${result.error ?? 'unknown'}`)
      failure.status = 0
      failure.payload = {
        error: {
          code: aborted ? 'timeout' : 'unreachable',
          message: failure.message,
          retryable: true,
          details: { may_have_executed: path === '/act' && aborted },
        },
      }
      throw failure
    }
    if (!result.ok) {
      const message = result.json?.error ? `HTTP ${result.status}: ${result.json.error}` : `HTTP ${result.status}`
      const failure = new Error(message)
      failure.status = result.status
      failure.payload = result.json
      throw failure
    }
    lastOkAt = Date.now()
    return result.json
  }

  async function fetchBinary(path) {
    const base = await resolveBase()
    if (!base) {
      throw new Error('没有找到运行中的 Mindustry 桥接：确认游戏已启动，并在 Mods 里启用了 Mindustry Bridge')
    }
    const timeoutMs = Math.max(Number(cfg().timeoutMs) || 5000, 20000)
    const result = await httpBinary(base, path, { timeoutMs })
    if (result.status === 0) {
      const aborted = /abort|timeout/i.test(String(result.error ?? ''))
      if (!aborted) {
        lastBase = ''
        lastOkAt = 0
      }
      throw new Error(aborted ? `请求超时：${base}${path}` : `连不上 ${base}${path}：${result.error ?? 'unknown'}`)
    }
    if (!result.ok) {
      throw new Error(`HTTP ${result.status}: ${result.error || 'map request failed'}`)
    }
    lastOkAt = Date.now()
    return result
  }

  async function fetchHealth(force = false) {
    const base = await resolveBase(force)
    if (!base) {
      lastHealth = null
      return null
    }
    const result = await httpJson(base, '/health', { timeoutMs: Math.min(Number(cfg().timeoutMs) || 5000, 3000) })
    if (!result.ok || !result.json || result.json.service !== SERVICE) {
      lastHealth = null
      if (result.status !== 0 || !/abort|timeout/i.test(String(result.error ?? ''))) {
        lastBase = ''
        lastOkAt = 0
      }
      return null
    }
    lastHealth = result.json
    lastOkAt = Date.now()
    const seq = Number(lastHealth.last_seq)
    if (Number.isFinite(seq) && seq >= 0) {
      lastSeq = seq < lastSeq - 5 ? seq : Math.max(lastSeq, seq)
    }
    return lastHealth
  }

  async function fetchState(detailed = false) {
    const state = await request(`/state${detailed ? '?detailed=1' : ''}`)
    lastState = state
    return state
  }

  function startPolling() {
    if (timer) clearInterval(timer)
    const seconds = clampInt(cfg().pollSeconds, 2, 1, 30)
    timer = setInterval(() => { void pollEvents() }, seconds * 1000)
    timer.unref?.()
    void pollEvents()
  }

  async function pollEvents() {
    if (!host || inflight || waiting > 0) return
    inflight = true
    try {
      const base = await resolveBase()
      if (!base) return
      const result = await httpJson(base, `/events?since=${lastSeq}`, {
        timeoutMs: Math.min(Number(cfg().timeoutMs) || 5000, 4000),
      })
      if (!result.ok || !result.json) return
      const events = Array.isArray(result.json.events) ? result.json.events : []
      const reported = Number(result.json.last_seq ?? 0)
      if (reported < lastSeq - 5) {
        // 游戏重启过：事件序号归零，按新进程重置游标。
        lastSeq = reported
        return
      }
      lastSeq = Math.max(lastSeq, reported)
      lastOkAt = Date.now()
      for (const event of events) {
        const type = String(event.type ?? '')
        if (!PUSH_TYPES.has(type)) continue
        const text = describeEvent(event)
        if (!text) continue
        await host.pushEvent({
          type: hostEventType(type),
          text: `[Mindustry] ${text}`,
          source: WORLD_ID,
          origin: 'internal',
          senderKey: 'mindustry:events',
          meta: { seq: event.seq, event: type, ...(event.data ?? {}) },
        }, { trigger: 'flush' })
      }
    } catch {
      // 游戏没开、重启了、端口换了：下一轮再试。
    } finally {
      inflight = false
    }
  }

  async function bridgeState() {
    const health = await fetchHealth(true).catch(() => null)
    let state = null
    try {
      state = await fetchState()
    } catch {
      state = null
    }
    return {
      connected: Boolean(lastBase),
      base: lastBase || null,
      health,
      state: state ? compactState(state, false) : null,
    }
  }

  async function waitForChange(args) {
    const seconds = clampInt(args.seconds, 8, 1, 20)
    const until = String(args.until ?? 'any')
    const deadline = Date.now() + seconds * 1000
    // 等背景轮询这一轮结束，避免它抢先把事件取走。
    while (inflight) await sleep(50)
    waiting += 1
    try {
      let cursor = lastSeq
      while (Date.now() < deadline) {
        await sleep(400)
        const base = await resolveBase()
        if (!base) continue
        const result = await httpJson(base, `/events?since=${cursor}`, {
          timeoutMs: Math.min(Number(cfg().timeoutMs) || 5000, 4000),
        })
        if (!result.ok || !result.json) continue
        const events = Array.isArray(result.json.events) ? result.json.events : []
        const reported = Number(result.json.last_seq ?? cursor)
        if (reported < cursor - 5) {
          cursor = reported
          continue
        }
        if (!events.length) continue
        cursor = Math.max(cursor, reported)
        const matching = until === 'any' ? events : events.filter((event) => String(event.type) === until)
        if (until !== 'any' && !matching.length) continue
        lastSeq = cursor
        const state = await fetchState().catch(() => null)
        return {
          waited: true,
          events: events.map((event) => ({
            seq: event.seq,
            type: event.type,
            text: describeEvent(event),
            data: event.data,
          })),
          state: state ? compactState(state, false) : null,
        }
      }
      const state = await fetchState().catch(() => null)
      return {
        waited: false,
        timeout: seconds,
        until,
        state: state ? compactState(state, false) : null,
      }
    } finally {
      waiting -= 1
    }
  }

  /** 保证回执永远是合法 JSON；超长时丢列表、丢资源明细，最后只留局面摘要。 */
  function fit(payload) {
    const state = payload?.state
    const configuredLimit = Math.max(2000, Number(cfg().maxChars) || 12000)
    const detailed = state?.detailed === true || (Array.isArray(state?.buildings) && state.buildings.some((b) => b && (b.status !== undefined || b.items !== undefined || b.power !== undefined || b.missing !== undefined)))
    // detailed is explicitly opt-in; allow it to grow to tens of KB, but do not silently
    // throw away the building list when it is over the normal compact-state budget.
    const limit = detailed ? Math.max(configuredLimit, 48000) : configuredLimit
    if (Array.isArray(payload?.tiles) && payload.tiles.length > 256) {
      payload = { ...payload, tiles: payload.tiles.slice(0, 256), tilesTruncated: true, note: '地块太多，只回前 256 个；缩小 r 再看' }
    }
    let text = JSON.stringify(payload)
    if (text.length <= limit) return text

    if (state && typeof state === 'object') {
      if (Array.isArray(state.units)) state.units = []
      if (Array.isArray(state.enemies)) state.enemies = []
      if (!detailed) {
        if (Array.isArray(state.buildings)) state.buildings = []
        if (state.core && state.core.items) state.core.items = {}
        if (state.resources) state.resources = {}
      }
      text = JSON.stringify(payload)
      if (text.length <= limit) return text

      if (detailed) {
        if (state.core && state.core.items) state.core.items = {}
        if (state.resources) state.resources = {}
        text = JSON.stringify(payload)
        if (text.length <= limit) return text

        if (Array.isArray(state.buildings) && state.buildings.length > 0) {
          const total = state.buildings.length
          for (const n of [48, 32, 24, 16, 8, 4, 2, 1]) {
            if (state.buildings.length <= n) continue
            state.buildings = state.buildings.slice(0, n)
            state.buildingsTruncated = true
            state.note = `detailed 回执超过 ${limit} 字符：只保留前 ${n}/${total} 栋建筑详情；可提高 worlds.mindustry.maxChars 或缩小观察范围`
            text = JSON.stringify(payload)
            if (text.length <= limit) return text
          }
        }
      }
    }

    const head = { ...payload }
    delete head.state
    const summary = {
      ...head,
      truncated: true,
      note: `回执超过 ${limit} 字符，state 已压成摘要；需要完整局面请 md_view full=true`,
      game: state?.game ?? null,
      player: state?.player ?? null,
      core: state?.core ? {
        x: state.core.x,
        y: state.core.y,
        health: state.core.health,
        maxHealth: state.core.maxHealth,
        tx: state.core.tx,
        ty: state.core.ty,
      } : null,
    }
    return JSON.stringify(summary)
  }

  const noArgs = { type: 'object', properties: {}, additionalProperties: false }

  const tools = [
    {
      name: `${TOOL_PREFIX}view`,
      description: '读当前 Mindustry 局面：波次、核心血量、资源、玩家单位、己方单位、敌人、附近建筑、未完成建造计划 buildPlans（含暂停和半成品）、科技 research（可研究/已解锁）以及 oreSummary（各种矿最近一片的范围/距离）。默认截断单位/敌人/建筑列表；要完整列表传 full=true。detailed=true 时附近每个建筑额外带 items/liquids/power/运行状态/缺料，体积会变大。',
      parameters: {
        type: 'object',
        properties: {
          full: { type: 'boolean', description: '返回完整的单位/敌人/建筑列表' },
          detailed: { type: 'boolean', description: '返回附近建筑的内容物（items/liquids）、电网/电量、enabled/working/status/efficiency/progress/缺料/炮台开火与弹药' },
        },
        additionalProperties: false,
      },
      tags: ['read', 'snapshot'],
      barrierAfter: true,
      handler: async (args) => {
        const raw = await fetchState(args.detailed === true)
        return fit({ state: compactState(raw, args.full === true, args.detailed === true) })
      },
    },
    {
      name: `${TOOL_PREFIX}act`,
      description: '执行一个 Mindustry 动作：move（x,y 或 tx,ty）、stop、shoot（target 或 x,y；on=false 停火）、mine（tx,ty）、place（block,tx,ty,rotation,instant）、break（tx,ty,instant）、pause_build（可选 id 或 tx,ty；省略则暂停全部建造计划）、resume_build（id 或 tx,ty）、cancel_build（id 或 tx,ty；移除计划，若有半成品一并移除且不退料）、research（name 研究科技树节点）、pause、resume、wave、new_game（map,mode）。返回动作结果和最新局面。',
      parameters: {
        type: 'object',
        properties: {
          action: {
            type: 'string',
            enum: ['move', 'stop', 'shoot', 'mine', 'place', 'break', 'pause_build', 'resume_build', 'cancel_build', 'research', 'pause', 'resume', 'wave', 'new_game'],
            description: '动作名',
          },
          x: { type: 'number', description: '世界坐标 x（move / shoot）' },
          y: { type: 'number', description: '世界坐标 y（move / shoot）' },
          tx: { type: 'integer', description: '地块 x（move/shoot 可用；mine/place/break 必填；pause_build/resume_build 可选）' },
          ty: { type: 'integer', description: '地块 y（move/shoot 可用；mine/place/break 必填；pause_build/resume_build 可选）' },
          block: { type: 'string', description: 'place 的方块 id，如 duo、copper-wall、router' },
          rotation: { type: 'integer', minimum: 0, maximum: 3, description: 'place 的旋转（0–3）' },
          instant: { type: 'boolean', description: 'place/break 是否瞬间完成（沙盒/测试用）' },
          on: { type: 'boolean', description: 'shoot 是否开火；false 只停火' },
          target: { type: 'integer', description: 'shoot 的敌方单位 id' },
          id: { type: 'string', description: '建造计划的 id（state.buildPlans[].id，格式 build-<tx>-<ty>）；pause_build/resume_build 可用，优先于 tx/ty' },
          name: { type: 'string', description: 'research 的方块/科技 id（state.research.researchable[].name 或 buildable id）' },
          map: { type: 'string', description: 'new_game 的地图名（先 md_maps）' },
          mode: { type: 'string', enum: ['survival', 'sandbox', 'attack'], description: 'new_game 的模式，默认 survival' },
        },
        required: ['action'],
        additionalProperties: false,
      },
      tags: ['act', 'snapshot'],
      barrierAfter: true,
      handler: async (args) => {
        const body = { action: args.action }
        for (const key of ACT_KEYS) {
          if (args[key] !== undefined) body[key] = args[key]
        }
        const result = await request('/act', {
          method: 'POST',
          body,
          timeoutMs: Math.max(Number(cfg().timeoutMs) || 5000, 15000),
        })
        const out = { ...result }
        if (result.state) lastState = result.state
        if (out.state) out.state = compactState(out.state, false)
        return fit(out)
      },
    },
    {
      name: `${TOOL_PREFIX}wait`,
      description: '等下一个游戏事件，最多 20 秒。until 可指定 wave / game_over / world_load / core_low / player_dead / state / move_arrived / target_lost，或 any（默认）。',
      parameters: {
        type: 'object',
        properties: {
          seconds: { type: 'integer', minimum: 1, maximum: 20, description: '最多等几秒，默认 8' },
          until: { type: 'string', description: '等哪种事件；默认 any' },
        },
        additionalProperties: false,
      },
      tags: ['read', 'snapshot'],
      barrierAfter: true,
      handler: async (args) => fit(await waitForChange(args)),
    },
    {
      name: `${TOOL_PREFIX}tiles`,
      description: '读地图局部：以 cx,cy 为中心、半径 r 的方形地块（方块、地面、矿物/覆盖、队伍、建筑血量）。r 1–16，默认 8。',
      parameters: {
        type: 'object',
        properties: {
          cx: { type: 'integer', description: '中心地块 x；省略用玩家所在格' },
          cy: { type: 'integer', description: '中心地块 y；省略用玩家所在格' },
          r: { type: 'integer', minimum: 1, maximum: 16, description: '半径，默认 8' },
        },
        additionalProperties: false,
      },
      tags: ['read'],
      barrierAfter: true,
      handler: async (args) => {
        const params = new URLSearchParams()
        if (args.cx !== undefined) params.set('cx', String(args.cx))
        if (args.cy !== undefined) params.set('cy', String(args.cy))
        if (args.r !== undefined) params.set('r', String(args.r))
        const query = params.toString()
        return fit(await request(`/tiles${query ? `?${query}` : ''}`))
      },
    },
    {
      name: `${TOOL_PREFIX}block`,
      description: '查询一个方块/建筑的内容定义（类似游戏内详情面板）：名称、介绍 description/details、成本 requirements、尺寸/血量、耗电/发电 power（use/usePerSecond、production/productionPerSecond、电池 capacity）、配方 recipe（inputs/outputs/craftTime/fuelDuration）、燃料 fuels、弹药 ammo/turret、射程 range/rangeTiles、钻头 drill、维修 repair。name 用方块 id（如 mender、laser-drill、combustion-generator）；或用 tx,ty 查当前格/建筑。默认返回单个方块详情，不会像 md_view 那样带整个局面。',
      parameters: {
        type: 'object',
        properties: {
          name: { type: 'string', description: '方块 id，例如 mender、laser-drill、combustion-generator' },
          tx: { type: 'integer', description: '地块 x；查当前格/建筑，需要同时给 ty' },
          ty: { type: 'integer', description: '地块 y；查当前格/建筑，需要同时给 tx' },
        },
        additionalProperties: false,
      },
      tags: ['read'],
      barrierAfter: true,
      handler: async (args) => {
        const params = new URLSearchParams()
        if (args.name !== undefined) params.set('name', String(args.name))
        if (args.tx !== undefined) params.set('tx', String(args.tx))
        if (args.ty !== undefined) params.set('ty', String(args.ty))
        if (!params.toString()) throw new Error('md_block 需要 name，或同时给 tx,ty')
        return fit(await request(`/block?${params.toString()}`))
      },
    },
    {
      name: `${TOOL_PREFIX}map`,
      description: '把当前地图渲染成 PNG 缩略图并作为图片返回。默认全图、4 像素/格；可传 r（以玩家/核心或 cx,cy 为中心的半径，地块坐标）、scale（1–8 像素/格）和 cx,cy。图内有坐标刻度与颜色图例：核心金、玩家白/青、敌人红、建筑按队伍色、铜橙、铅紫、煤浅灰、砂浅黄、钛青、废料黄绿、钍粉、施工黄框。',
      parameters: {
        type: 'object',
        properties: {
          cx: { type: 'integer', description: '缩略图中心地块 x；省略用玩家/核心' },
          cy: { type: 'integer', description: '缩略图中心地块 y；省略用玩家/核心' },
          r: { type: 'integer', minimum: 1, maximum: 512, description: '半径（地块）；省略为整张地图' },
          scale: { type: 'integer', minimum: 1, maximum: 8, description: '每格像素数，默认 4' },
        },
        additionalProperties: false,
      },
      tags: ['read', 'snapshot'],
      barrierAfter: true,
      handler: async (args) => {
        const params = new URLSearchParams()
        if (args.cx !== undefined) params.set('cx', String(args.cx))
        if (args.cy !== undefined) params.set('cy', String(args.cy))
        if (args.r !== undefined) params.set('r', String(args.r))
        if (args.scale !== undefined) params.set('scale', String(args.scale))
        const query = params.toString()
        const result = await fetchBinary(`/map.png${query ? `?${query}` : ''}`)
        const text = `Mindustry 地图 PNG（${result.bytes.length} 字节${query ? `，${query}` : '，全图默认 scale=4'}）。图中含坐标刻度与图例：金=核心，白/青=玩家单位，红=敌人，队伍色=建筑/单位，铜橙/铅紫/煤浅灰/砂浅黄/钛青/废料黄绿/钍粉=矿石，黄框=施工中，灰=墙体。精确矿点范围看 md_view 的 state.oreSummary。`
        return {
          text,
          blobs: [{
            bytes: result.bytes,
            mime: 'image/png',
            name: `mindustry-map-${Date.now()}.png`,
            fallbackText: text,
          }],
        }
      },
    },
    {
      name: `${TOOL_PREFIX}maps`,
      description: '列出可用于开新局的地图及可用模式。',
      parameters: noArgs,
      tags: ['read'],
      barrierAfter: true,
      handler: async () => fit(await request('/maps')),
    },
    {
      name: `${TOOL_PREFIX}diag`,
      description: '连接诊断：发现哪些本地桥接端口、/health、当前配置。',
      parameters: noArgs,
      tags: ['read'],
      barrierAfter: false,
      handler: async () => {
        const windows = await discoverWindows(cfg())
        const health = await fetchHealth(true)
        return fit({
          build: '1.0.0',
          connected: Boolean(lastBase),
          base: lastBase || null,
          health,
          windows,
          config: {
            baseUrl: cfg().baseUrl,
            pollSeconds: cfg().pollSeconds,
            watch: cfg().watch,
            timeoutMs: cfg().timeoutMs,
            maxChars: cfg().maxChars,
          },
        })
      },
    },
  ]

  return {
    id: WORLD_ID,

    envPromptVars() {
      let state = '未连接（确认 Mindustry 已启动并启用 Mindustry Bridge 模组）'
      if (lastHealth) {
        state = `已连接（${lastHealth.gameState ?? '?'}，第 ${lastHealth.wave ?? '?'} 波，${lastHealth.map || '无地图'}）`
      }
      return {
        'mindustry.state': state,
        'mindustry.base': lastBase || '未连接',
      }
    },

    tools() {
      return tools
    },

    webUi(language = 'zh') {
      const zh = language !== 'en'
      const connected = Boolean(lastBase) && Date.now() - lastOkAt < 15000
      const state = lastState
      const core = state?.core
      const gameState = lastHealth?.gameState ?? state?.game?.state ?? '?'
      return {
        label: zh ? 'Mindustry（桥接）' : 'Mindustry bridge',
        lamps: [
          {
            label: zh ? '桥接连接' : 'Bridge link',
            state: connected ? 'online' : 'error',
            hint: connected
              ? lastBase
              : (zh ? '没找到 Mindustry Bridge：确认游戏已启动并启用了模组' : 'No bridge: start Mindustry with the bridge mod enabled'),
          },
          {
            label: zh ? '游戏' : 'Game',
            state: gameState === 'playing' ? 'online' : gameState === 'paused' ? 'loading' : 'offline',
            hint: state?.game?.map ?? lastHealth?.map ?? (zh ? '不知道当前地图' : 'unknown map'),
          },
          {
            label: zh ? '核心' : 'Core',
            state: core ? ((core.maxHealth > 0 && core.health / core.maxHealth < 0.3) ? 'error' : 'online') : 'offline',
            hint: core ? `${Math.round(core.health)}/${Math.round(core.maxHealth)}` : (zh ? '没有核心数据' : 'no core data'),
          },
        ],
        badges: [
          { label: zh ? '波次' : 'Wave', value: state?.game?.wave ?? lastHealth?.wave ?? '?', tone: 'plain' },
          { label: zh ? '敌人' : 'Enemies', value: state?.enemyCount ?? lastHealth?.enemies ?? '?', tone: 'plain' },
          { label: zh ? '核心' : 'Core', value: core ? `${Math.round(core.health)}/${Math.round(core.maxHealth)}` : '?', tone: core && core.maxHealth > 0 && core.health / core.maxHealth < 0.3 ? 'on' : 'plain' },
        ],
        panels: [{
          id: 'bridge',
          title: zh ? '桥接' : 'Bridge',
          description: zh ? '连接状态、当前局面和桥接诊断。' : 'Connection state, current game and diagnostics.',
          getMethods: ['state'],
        }],
        invoke: async (panel, method, args) => {
          if (panel !== 'bridge') throw new Error(`unknown panel: ${panel}`)
          if (method === 'state' || method === 'refresh') {
            if (method === 'refresh') {
              lastBase = ''
              lastOkAt = 0
              lastHealth = null
              await fetchHealth(true).catch(() => null)
            }
            return bridgeState()
          }
          throw new Error(`unknown method: ${method}`)
        },
        config: [{
          id: `world:${WORLD_ID}`,
          owner: `world:${WORLD_ID}`,
          schema: {
            type: 'object',
            title: zh ? 'Mindustry（桥接）' : 'Mindustry bridge',
            description: zh ? '桥接地址、轮询间隔和回执上限。' : 'Bridge address, polling interval and response limit.',
            properties: {
              [`worlds.${WORLD_ID}.baseUrl`]: {
                type: 'string',
                title: zh ? '指定桥接地址（留空自动发现）' : 'Base URL (empty = auto)',
                description: zh ? '例如 http://127.0.0.1:8095；留空时读端点文件并扫描 8095–8104。' : 'e.g. http://127.0.0.1:8095; empty = endpoint files and ports 8095–8104.',
              },
              [`worlds.${WORLD_ID}.pollSeconds`]: {
                type: 'integer',
                title: zh ? '事件轮询间隔（秒）' : 'Poll seconds',
                minimum: 1,
                maximum: 30,
                description: zh ? '默认 2。' : 'Default 2.',
              },
              [`worlds.${WORLD_ID}.watch`]: {
                type: 'boolean',
                title: zh ? '主动推送事件' : 'Proactive events',
                description: zh ? '开时把波次/结束/核心告急等事件推给桌宠。' : 'Push wave / game over / low core events to the pet.',
              },
              [`worlds.${WORLD_ID}.timeoutMs`]: {
                type: 'integer',
                title: zh ? 'HTTP 超时（毫秒）' : 'HTTP timeout (ms)',
                minimum: 1000,
                maximum: 15000,
                description: zh ? '默认 5000。' : 'Default 5000.',
              },
              [`worlds.${WORLD_ID}.maxChars`]: {
                type: 'integer',
                title: zh ? '单次回执上限（字符）' : 'Max chars',
                minimum: 2000,
                maximum: 30000,
                description: zh ? '默认 12000。' : 'Default 12000.',
              },
            },
          },
        }],
        promptDocs: [{
          key: `worlds.${WORLD_ID}.envPrompt`,
          title: zh ? 'Mindustry 环境提示词' : 'Mindustry environment prompt',
          description: zh ? '告诉模型怎么用这些工具，并附 Mindustry 160.8 开局玩法指南。' : 'How to use the tools plus a Mindustry 160.8 opening guide.',
          path: ENV_PROMPT_FILE,
          role: 'envPrompt',
          vars: [
            { name: 'mindustry.state', description: zh ? '桥接连接和当前游戏状态' : 'bridge connection and game state' },
            { name: 'mindustry.base', description: zh ? 'World 连接的桥接地址' : 'bridge base URL' },
          ],
        }],
      }
    },

    async start(worldHost) {
      host = worldHost
      lastSeq = 0
      lastBase = ''
      lastOkAt = 0
      lastHealth = null
      lastState = null
      try {
        await fetchHealth(true)
        await fetchState()
      } catch {
        // 游戏没起来也能先挂载；工具调用时会再试。
      }
      if (cfg().watch !== false) startPolling()
    },

    async stop() {
      if (timer) clearInterval(timer)
      timer = null
      host = null
    },
  }
}

function defaults() {
  return {
    enabled: false,
    baseUrl: '',
    pollSeconds: 2,
    watch: true,
    timeoutMs: 5000,
    maxChars: 12000,
  }
}

export default {
  id: WORLD_ID,
  label: 'Mindustry（桥接）',
  defaults,
  create,
}
