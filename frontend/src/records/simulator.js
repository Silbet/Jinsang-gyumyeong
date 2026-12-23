import { validId } from './api.js'
import { nicknameArt } from './nicknames.js'

export const WORKPLACE_FILTERS = [
  { code: 'ALL', label: '전체 직종' },
  { code: 'CAFE', label: '카페' },
  { code: 'CONVENIENCE', label: '편의점' },
  { code: 'RESTAURANT', label: '음식점' },
  { code: 'CALL_CENTER', label: '콜센터' },
  { code: 'RETAIL', label: '의류·매장' },
  { code: 'HOSPITAL', label: '병원·약국' },
  { code: 'SALON', label: '미용·뷰티' },
  { code: 'HOTEL', label: '호텔·숙박' },
]

export const DIFFICULTY_FILTERS = [
  { code: 'ALL', label: '전체 난이도' },
  { code: 'EASY', label: '입문' },
  { code: 'NORMAL', label: '보통' },
  { code: 'HARD', label: '도전' },
]

const DIFFICULTY_META = {
  EASY: { label: '입문', hint: '2~3턴 공방 · 기준과 예의 연습' },
  NORMAL: { label: '보통', hint: '3~4턴 공방 · 2회 이상 재압박' },
  HARD: { label: '도전', hint: '4~6턴 강성 압박 · 실수 시 급격앙' },
}

const MOOD_META = {
  CALMED: { label: '누그러짐', tone: 'calm' },
  PERSISTENT: { label: '계속 압박', tone: 'warn' },
  ESCALATED: { label: '격앙됨', tone: 'danger' },
  RESOLVED: { label: '상황 정리', tone: 'calm' },
}

const OUTCOME_META = {
  RESOLVED: { label: '상황 진정 성공', tone: 'calm' },
  HELD_BOUNDARY: { label: '기준 수호 완료', tone: 'warn' },
  ESCALATED: { label: '갈등 심화 · 재도전 추천', tone: 'danger' },
}

const errors = {
  INVALID_SIMULATOR_INPUT: '응대 문구를 2~300자로 입력하고 가상 연습 확인을 체크해 주세요.',
  INVALID_SIMULATOR_RESPONSE: '시뮬레이터 응답 형식을 확인하지 못했어요. 다시 시도해 주세요.',
  SIMULATOR_TIMEOUT: '응답 시간이 초과됐어요. 잠시 후 다시 시도해 주세요.',
  SIMULATOR_UNAVAILABLE: '시뮬레이터 연결이 잠시 원활하지 않아요. 다시 시도해 주세요.',
  AUTH_REQUIRED: '로그인 상태가 바뀌었어요. 다시 로그인해 주세요.',
  REQUEST_ORIGIN_REJECTED: '진상규명에 접속한 주소를 확인해 주세요.',
  RATE_LIMITED: '요청이 잠시 몰렸어요. 잠시 후 다시 시도해 주세요.',
  DAILY_LIMIT_REACHED: '오늘 이용 가능한 AI 횟수를 모두 사용했어요. 내일(UTC 기준) 다시 시도해 주세요.',
}

export const simulatorMessage = error =>
  errors[error?.code] ?? '시뮬레이터를 처리하지 못했어요. 잠시 후 다시 시도해 주세요.'

export function engineLabel(engine) {
  return engine === 'AI_LIGHT' ? '경량 AI 손님 역할극' : '내장 시뮬레이터 엔진'
}

export function moodBadge(mood) {
  return MOOD_META[mood] ?? MOOD_META.PERSISTENT
}

export function outcomeBadge(outcome) {
  return OUTCOME_META[outcome] ?? OUTCOME_META.HELD_BOUNDARY
}

export function customerProfile(scenario) {
  const isSafety = Boolean(scenario?.safetyScenario)
  const art = isSafety ? null : nicknameArt(scenario?.personaCode)
  const name = (scenario?.personaName && String(scenario.personaName).trim())
    || art?.name
    || '가상 손님'
  return {
    code: scenario?.personaCode ?? '',
    name,
    art,
    isSafety,
  }
}

export function difficultyMeta(code) {
  return DIFFICULTY_META[code] ?? DIFFICULTY_META.NORMAL
}

export function tensionTone(value) {
  if (value <= 30) return 'calm'
  if (value >= 75) return 'danger'
  return 'warn'
}

export function filterScenarios(scenarios, workplace = 'ALL', difficulty = 'ALL') {
  if (!Array.isArray(scenarios)) return []
  return scenarios.filter(s => {
    if (workplace !== 'ALL' && s.workplace !== workplace) return false
    if (difficulty !== 'ALL' && s.difficulty !== difficulty) return false
    return true
  })
}

export function buildDisplayMessages(messages, pendingReply = '') {
  const base = Array.isArray(messages) ? messages : []
  const clean = String(pendingReply ?? '').trim()
  if (!clean) return base
  return [...base, { speaker: 'EMPLOYEE', text: clean, pending: true }]
}

export function simulatorApi(memberId, signal, fetcher = fetch) {
  if (!validId(memberId)) throw new Error('Invalid member')
  return async (path, { method = 'GET', body, timeout = 35000 } = {}) => {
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
      const response = await fetcher('/api/v1/simulator' + path, {
        method, body, headers, signal: controller.signal, cache: 'no-store', credentials: 'same-origin', redirect: 'error',
      })
      const data = await response.json().catch(() => null)
      if (!response.ok || !data) {
        throw Object.assign(new Error('Simulator request failed'), { status: response.status, code: data?.code })
      }
      return data
    } finally {
      clearTimeout(timer)
      signal.removeEventListener('abort', cancel)
    }
  }
}

export async function fetchScenarios(api) {
  const data = await api('/scenarios')
  if (!data || !Array.isArray(data.scenarios) || !data.scenarios.length) {
    throw new Error('Malformed simulator catalog')
  }
  return data
}

export async function sendSimulatorTurn(
  api,
  { scenarioCode, history, userMessage, currentTension, confirmed, customInput = false },
) {
  const trimmed = String(userMessage ?? '').trim()
  if (!confirmed || !scenarioCode || trimmed.length < 2 || trimmed.length > 300) {
    throw Object.assign(new Error('Invalid simulator turn'), { code: 'INVALID_SIMULATOR_INPUT' })
  }
  const data = await api('/turn', {
    method: 'POST',
    body: {
      scenarioCode,
      history,
      userMessage: trimmed,
      currentTension,
      confirmed: true,
      customInput: Boolean(customInput),
    },
  })
  if (!data?.customerReply || typeof data?.nextTension !== 'number' || !Array.isArray(data?.suggestedReplies)) {
    throw Object.assign(new Error('Malformed simulator turn response'), { code: 'INVALID_SIMULATOR_RESPONSE' })
  }
  return data
}

export async function evaluateSimulator(api, { scenarioCode, history, finalTension, confirmed }) {
  if (!confirmed || !scenarioCode || !Array.isArray(history) || !history.some(h => h.speaker === 'EMPLOYEE')) {
    throw Object.assign(new Error('Invalid evaluation request'), { code: 'INVALID_SIMULATOR_INPUT' })
  }
  const data = await api('/evaluate', {
    method: 'POST',
    body: { scenarioCode, history, finalTension, confirmed: true },
  })
  if (typeof data?.score !== 'number' || !data?.grade || !data?.summary || !Array.isArray(data?.improvements)) {
    throw Object.assign(new Error('Malformed simulator eval response'), { code: 'INVALID_SIMULATOR_RESPONSE' })
  }
  return data
}
