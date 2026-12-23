import { validId } from './api.js'

export const DEX_CATEGORIES = [
  { code: 'ALL', label: '전체 42종' },
  { code: 'A', label: '보상·특혜 압박' },
  { code: 'B', label: '폭언·모욕' },
  { code: 'C', label: '반복 요구·운영 방해' },
  { code: 'D', label: '수칙 위반·타인 방해' },
  { code: 'E', label: '강요·사생활·권한 경계' },
  { code: 'F', label: '안전 경보 · 심각 위험' },
]

const SEVERITY_META = {
  CAUTION: { label: '주의', tone: 'warn' },
  CAUTION_TO_SEVERE: { label: '주의 → 심각', tone: 'escalate' },
  SEVERE: { label: '심각 · 안전 경보', tone: 'danger' },
}

const errors = {
  INVALID_DEX_REQUEST: '도감 항목이나 선택한 답을 확인해 주세요.',
  AUTH_REQUIRED: '로그인 상태가 바뀌었어요. 다시 로그인해 주세요.',
  REQUEST_ORIGIN_REJECTED: '진상규명에 접속한 주소를 확인해 주세요.',
  RATE_LIMITED: '요청이 잠시 몰렸어요. 잠시 후 다시 시도해 주세요.',
}

export const dexMessage = error =>
  errors[error?.code] ?? '도감 정보를 불러오지 못했어요. 잠시 후 다시 시도해 주세요.'

export function severityBadge(level) {
  return SEVERITY_META[level] ?? SEVERITY_META.CAUTION
}

export function dexShapeClass(categoryCode, safetyAlert = false) {
  if (safetyAlert || categoryCode === 'F') return 'shape-shield'
  return {
    A: 'shape-squircle',
    B: 'shape-circle',
    C: 'shape-leaf',
    D: 'shape-sharp',
    E: 'shape-badge',
  }[categoryCode] ?? 'shape-squircle'
}

export function filterDexItems(items, category = 'ALL', status = 'ALL') {
  if (!Array.isArray(items)) return []
  return items.filter(item => {
    if (category !== 'ALL' && item.categoryCode !== category) return false
    if (status === 'UNLOCKED' && !item.unlocked) return false
    if (status === 'LOCKED' && item.unlocked) return false
    return true
  })
}

function validateDexView(data) {
  if (!data || typeof data.totalCount !== 'number' || typeof data.unlockedCount !== 'number'
      || !Array.isArray(data.items) || !Array.isArray(data.categories)) {
    throw new Error('Malformed dex response')
  }
  return data
}

export function dexApi(memberId, signal, fetcher = fetch) {
  if (!validId(memberId)) throw new Error('Invalid member')
  return async (path, { method = 'GET', body, timeout = 20000 } = {}) => {
    const headers = { 'X-Jinsang-Member': String(memberId), Accept: 'application/json' }
    if (method !== 'GET') headers['X-Jinsang-Request'] = '1'
    if (body !== undefined) {
      headers['Content-Type'] = 'application/json'
      body = JSON.stringify(body)
    }
    const controller = new AbortController()
    const cancel = () => controller.abort()
    signal.throwIfAborted()
    signal.addEventListener('abort', cancel, { once: true })
    const timer = setTimeout(cancel, timeout)
    try {
      const response = await fetcher('/api/v1/behavior-dex' + path, {
        method, body, headers, signal: controller.signal, cache: 'no-store', credentials: 'same-origin', redirect: 'error',
      })
      const data = await response.json().catch(() => null)
      if (!response.ok || !data) {
        throw Object.assign(new Error('Behavior dex request failed'), { status: response.status, code: data?.code })
      }
      return data
    } finally {
      clearTimeout(timer)
      signal.removeEventListener('abort', cancel)
    }
  }
}

export async function fetchBehaviorDex(api) {
  return validateDexView(await api(''))
}

export async function submitDexQuiz(api, code, selectedIndex) {
  if (!/^[A-F]0[1-8]$/.test(String(code ?? '')) || !Number.isInteger(selectedIndex) || selectedIndex < 0 || selectedIndex > 2) {
    throw Object.assign(new Error('Invalid quiz submission'), { code: 'INVALID_DEX_REQUEST' })
  }
  const data = await api(`/${encodeURIComponent(code)}/quiz`, {
    method: 'POST',
    body: { selectedIndex },
  })
  if (typeof data?.correct !== 'boolean' || typeof data?.unlocked !== 'boolean') {
    throw new Error('Malformed quiz response')
  }
  if (data.dex) validateDexView(data.dex)
  return data
}
