import { validId } from './api.js'

const errors = {
  INVALID_WORLDCUP_REQUEST: '월드컵 대진표나 주간 시즌 정보를 확인해 주세요.',
  ALREADY_COMPLETED: '이번 주 시즌 결과는 이미 저장됐어요. 같은 시즌은 연습 모드로 다시 즐길 수 있어요.',
  AUTH_REQUIRED: '로그인 상태가 바뀌었어요. 다시 로그인해 주세요.',
  REQUEST_ORIGIN_REJECTED: '진상규명에 접속한 주소를 확인해 주세요.',
  RATE_LIMITED: '요청이 잠시 몰렸어요. 잠시 후 다시 시도해 주세요.',
}

export const worldcupMessage = error =>
  errors[error?.code] ?? '주간 진상 월드컵을 불러오지 못했어요. 잠시 후 다시 시도해 주세요.'

export function roundLabel(roundSize) {
  if (roundSize === 2) return '결승전'
  return `${roundSize}강`
}

export function shuffleContenders(contenders, rng = Math.random) {
  const copy = [...contenders]
  for (let i = copy.length - 1; i > 0; i--) {
    const j = Math.floor(rng() * (i + 1))
    ;[copy[i], copy[j]] = [copy[j], copy[i]]
  }
  return copy
}

export function createTournament(contenders, rng = Math.random) {
  if (!Array.isArray(contenders) || contenders.length !== 16) {
    throw new Error('Tournament requires exactly 16 contenders')
  }
  const pool = shuffleContenders(contenders, rng)
  return {
    roundSize: 16,
    roundPool: pool,
    nextPool: [],
    matchIndex: 0,
    matches: [],
    winner: null,
    runnerUp: null,
  }
}

export function currentPair(state) {
  if (!state || state.winner) return null
  const left = state.roundPool[state.matchIndex * 2]
  const right = state.roundPool[state.matchIndex * 2 + 1]
  if (!left || !right) return null
  return { left, right }
}

export function pickMatchWinner(state, side) {
  const pair = currentPair(state)
  if (!pair || (side !== 'left' && side !== 'right')) {
    throw new Error('No active match')
  }
  const winner = side === 'left' ? pair.left : pair.right
  const loser = side === 'left' ? pair.right : pair.left
  const matches = [...state.matches, {
    roundSize: state.roundSize,
    winnerCode: winner.code,
    loserCode: loser.code,
  }]
  const nextPool = [...state.nextPool, winner]
  const totalInRound = state.roundSize / 2
  const nextMatchIndex = state.matchIndex + 1

  if (nextMatchIndex < totalInRound) {
    return {
      ...state,
      nextPool,
      matchIndex: nextMatchIndex,
      matches,
    }
  }
  if (state.roundSize === 2) {
    return {
      ...state,
      nextPool,
      matchIndex: nextMatchIndex,
      matches,
      winner,
      runnerUp: loser,
    }
  }
  return {
    roundSize: state.roundSize / 2,
    roundPool: nextPool,
    nextPool: [],
    matchIndex: 0,
    matches,
    winner: null,
    runnerUp: null,
  }
}

function validateWorldcupView(data) {
  if (!data || !data.seasonWeek || !data.seasonCode || !Array.isArray(data.contenders)
      || data.contenders.length !== 16 || !data.stats || !Array.isArray(data.stats.ranking)) {
    throw new Error('Malformed worldcup response')
  }
  return data
}

export function worldcupApi(memberId, signal, fetcher = fetch) {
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
      const response = await fetcher('/api/v1/worldcup' + path, {
        method, body, headers, signal: controller.signal, cache: 'no-store', credentials: 'same-origin', redirect: 'error',
      })
      const data = await response.json().catch(() => null)
      if (!response.ok || !data) {
        throw Object.assign(new Error('Worldcup request failed'), { status: response.status, code: data?.code })
      }
      return data
    } finally {
      clearTimeout(timer)
      signal.removeEventListener('abort', cancel)
    }
  }
}

export async function fetchWorldcup(api, week = '') {
  const qs = week ? `?week=${encodeURIComponent(week)}` : ''
  return validateWorldcupView(await api('/current' + qs))
}

export async function completeWorldcup(api, { seasonWeek, seasonCode, winnerCode, runnerUpCode, matches }) {
  if (!seasonWeek || !seasonCode || !winnerCode || !runnerUpCode
      || !Array.isArray(matches) || matches.length !== 15) {
    throw Object.assign(new Error('Invalid worldcup submission'), { code: 'INVALID_WORLDCUP_REQUEST' })
  }
  return validateWorldcupView(await api('/current/complete', {
    method: 'POST',
    body: { seasonWeek, seasonCode, winnerCode, runnerUpCode, matches },
  }))
}
