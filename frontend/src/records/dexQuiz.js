import { NICKNAME_CATALOG, nicknames } from './nicknames.js'
import { DEX_QUIZ_BANK } from './dexQuizBank.js'

const BANK_BY_CODE = new Map(DEX_QUIZ_BANK.map(item => [item.code, item]))

export const ALL_DEX_ENTRIES = DEX_QUIZ_BANK.map(item => {
  const sprite = NICKNAME_CATALOG['v2:' + item.code]
  return {
    ...item,
    sheet: sprite.sheet,
    box: sprite.box,
  }
})

export const TOTAL_DEX_COUNT = ALL_DEX_ENTRIES.length

export function dexStorageKey(memberId) {
  return `jg:dex:v2:${memberId}`
}

export function normalizeCode(raw) {
  if (typeof raw !== 'string') return ''
  const trimmed = raw.trim()
  const code = trimmed.startsWith('v2:') ? trimmed.slice(3) : trimmed
  return BANK_BY_CODE.has(code) ? code : ''
}

export function loadCollected(memberId, storage = globalThis.localStorage) {
  const result = new Set()
  if (memberId == null || !storage) return result
  try {
    const raw = storage.getItem(dexStorageKey(memberId))
    if (!raw) return result
    const parsed = JSON.parse(raw)
    if (!Array.isArray(parsed)) return result
    for (const item of parsed) {
      const code = normalizeCode(item)
      if (code) result.add(code)
    }
  } catch {
    // 저장소 접근 불가·손상 시 빈 도감으로 시작
  }
  return result
}

export function saveCollected(memberId, collected, storage = globalThis.localStorage) {
  if (memberId == null || !storage) return
  try {
    const valid = [...collected].map(normalizeCode).filter(Boolean)
    storage.setItem(dexStorageKey(memberId), JSON.stringify(valid))
  } catch {
    // 저장소 쓰기 불가 환경은 무시
  }
}

export function unlockNickname(memberId, rawCode, storage = globalThis.localStorage) {
  const collected = loadCollected(memberId, storage)
  const code = normalizeCode(rawCode)
  if (!code) return { collected, added: false }
  const added = !collected.has(code)
  if (added) {
    collected.add(code)
    saveCollected(memberId, collected, storage)
  }
  return { collected, added }
}

export function unlockFromDetail(memberId, detail, storage = globalThis.localStorage) {
  if (!detail) return loadCollected(memberId, storage)
  const badges = nicknames(detail)
  const collected = loadCollected(memberId, storage)
  let changed = false
  for (const badge of badges.values()) {
    const code = normalizeCode(badge.code)
    if (code && !collected.has(code)) {
      collected.add(code)
      changed = true
    }
  }
  if (changed) saveCollected(memberId, collected, storage)
  return collected
}

export function mergeServerDexItems(serverItems) {
  if (!Array.isArray(serverItems) || !serverItems.length) return ALL_DEX_ENTRIES
  const merged = serverItems
    .filter(item => Object.hasOwn(NICKNAME_CATALOG, 'v2:' + item.code))
    .map(item => {
      const sprite = NICKNAME_CATALOG['v2:' + item.code]
      const fallback = BANK_BY_CODE.get(item.code)
      return {
        code: item.code,
        categoryCode: item.categoryCode ?? fallback?.categoryCode ?? '',
        category: item.category ?? fallback?.category ?? '',
        name: item.name ?? fallback?.name ?? item.code,
        tagline: item.tagline ?? fallback?.tagline ?? '',
        question: item.quizQuestion ?? fallback?.question ?? '',
        options: Array.isArray(item.quizOptions) && item.quizOptions.length
          ? item.quizOptions
          : (fallback?.options ?? []),
        correctIndex: fallback?.correctIndex ?? null,
        explanation: item.quizExplanation ?? fallback?.explanation ?? '',
        sheet: sprite.sheet,
        box: sprite.box,
      }
    })
    .filter(item => item.question && item.options.length > 0)
  return merged.length ? merged : ALL_DEX_ENTRIES
}

export function pickNextQuiz(entries, collected, excludeCode = '', rng = Math.random) {
  const list = Array.isArray(entries) && entries.length ? entries : ALL_DEX_ENTRIES
  const uncollected = list.filter(entry => !collected.has(entry.code))
  const pool = uncollected.length > 0 ? uncollected : list
  const candidates = pool.length > 1 && excludeCode
    ? pool.filter(entry => entry.code !== excludeCode)
    : pool
  const index = Math.min(candidates.length - 1, Math.max(0, Math.floor(rng() * candidates.length)))
  const chosen = candidates[index]
  return {
    ...chosen,
    isNewTarget: !collected.has(chosen.code),
  }
}

export async function loadServerDex(memberId, signal, fetcher = fetch) {
  const response = await fetcher('/api/v1/behavior-dex', {
    method: 'GET',
    headers: { 'X-Jinsang-Member': String(memberId), Accept: 'application/json' },
    signal,
    cache: 'no-store',
    credentials: 'same-origin',
    redirect: 'error',
  })
  if (!response.ok) return null
  const data = await response.json().catch(() => null)
  if (!data || !Array.isArray(data.items)) return null
  const entries = mergeServerDexItems(data.items)
  const allowed = new Set(entries.map(item => item.code))
  const collected = new Set(
    data.items.filter(item => item.unlocked && allowed.has(item.code)).map(item => item.code),
  )
  return { entries, collected }
}

export async function submitServerDexQuiz(memberId, code, selectedIndex, signal, fetcher = fetch) {
  const response = await fetcher(`/api/v1/behavior-dex/${encodeURIComponent(code)}/quiz`, {
    method: 'POST',
    headers: {
      'X-Jinsang-Member': String(memberId),
      'X-Jinsang-Request': '1',
      'Content-Type': 'application/json',
      Accept: 'application/json',
    },
    body: JSON.stringify({ selectedIndex }),
    signal,
    cache: 'no-store',
    credentials: 'same-origin',
    redirect: 'error',
  })
  if (!response.ok) return null
  const data = await response.json().catch(() => null)
  if (!data || typeof data.correct !== 'boolean') return null
  return data
}
