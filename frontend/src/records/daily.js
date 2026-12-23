import { validId } from './api.js'

export const VERDICT_CHOICES = [
  { code: 'CUSTOMER', label: '고객 진상', hint: '고객 쪽의 부당한 언행이 더 커 보여요' },
  { code: 'EMPLOYEE', label: '직원 진상', hint: '직원 쪽의 부적절한 응대가 더 커 보여요' },
  { code: 'BOTH', label: '막상막하', hint: '양쪽 모두 선을 넘은 부분이 있어요' },
  { code: 'NEITHER', label: '진상 없음', hint: '오해나 정상 범위의 응대로 보여요' },
]

const errors = {
  INVALID_CASE_DATE: '최근 7일 이내의 사건만 열어볼 수 있어요.',
  INVALID_CASE_REQUEST: '사건 정보가 바뀌었어요. 화면을 다시 불러와 주세요.',
  INVALID_VERDICT: '선택한 판정 값을 확인해 주세요.',
  STAGE_1_REQUIRED: '먼저 1차 판정을 선택한 뒤 추가 상황 재판정에 참여할 수 있어요.',
  ALREADY_VOTED: '이미 이 단계의 판정을 선택했어요.',
  AUTH_REQUIRED: '로그인 상태가 바뀌었어요. 다시 로그인해 주세요.',
  REQUEST_ORIGIN_REJECTED: '진상규명에 접속한 주소를 확인해 주세요.',
  RATE_LIMITED: '요청이 잠시 몰렸어요. 잠시 후 다시 시도해 주세요.',
}

export const dailyMessage = error =>
  errors[error?.code] ?? '사건을 불러오지 못했어요. 잠시 후 다시 시도해 주세요.'

export function speakerLabel(speaker) {
  return speaker === 'EMPLOYEE' ? '직원' : '고객'
}

const VERDICT_TONES = {
  CUSTOMER: 'customer',
  EMPLOYEE: 'employee',
  BOTH: 'both',
  NEITHER: 'neither',
}

export function verdictTone(code) {
  return typeof code === 'string' && Object.hasOwn(VERDICT_TONES, code) ? VERDICT_TONES[code] : ''
}

export function verdictClass(prefix, code) {
  const tone = verdictTone(code)
  return tone ? `${prefix}-${tone}` : ''
}

export function initialActiveStep(caseView) {
  return caseView?.myStage2Verdict && caseView?.extraContext ? 2 : 1
}

export function canOpenStep2(caseView) {
  return Boolean(caseView?.myStage1Verdict && caseView?.extraContext)
}

export function voteDeltaLabel(stage1Tally, stage2Tally, code) {
  const p1 = stage1Tally?.percents?.[code] ?? 0
  const p2 = stage2Tally?.percents?.[code] ?? 0
  const diff = p2 - p1
  if (diff === 0) return '변동 없음'
  return diff > 0 ? `+${diff}%p` : `${diff}%p`
}

export function buildTallyRows(tally, myVerdict = '', prevTally = null) {
  const percents = tally?.percents ?? {}
  const counts = tally?.counts ?? {}
  return VERDICT_CHOICES.map((choice, order) => {
    const percent = percents[choice.code] ?? 0
    const count = counts[choice.code] ?? 0
    const prevPercent = prevTally?.percents?.[choice.code] ?? 0
    const diff = prevTally ? percent - prevPercent : null
    return {
      code: choice.code,
      label: choice.label,
      percent,
      count,
      isMine: myVerdict === choice.code,
      diff,
      deltaText: prevTally ? voteDeltaLabel(prevTally, tally, choice.code) : '',
      order,
    }
  }).sort((a, b) => (b.percent - a.percent) || (a.order - b.order))
}

export function formatCaseDate(isoDate, todayDate = '') {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(isoDate || ''))
  if (!match) return ''
  const month = Number(match[2])
  const day = Number(match[3])
  const base = `${month}월 ${day}일`
  if (todayDate && isoDate === todayDate) return `오늘 · ${base}`
  if (todayDate) {
    const t = new Date(`${todayDate}T00:00:00Z`)
    const d = new Date(`${isoDate}T00:00:00Z`)
    const diff = Math.round((t.getTime() - d.getTime()) / 86400000)
    if (diff === 1) return `어제 · ${base}`
  }
  return base
}

export function shortDatePill(isoDate, todayDate = '') {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(isoDate || ''))
  if (!match) return ''
  if (todayDate && isoDate === todayDate) return '오늘'
  if (todayDate) {
    const t = new Date(`${todayDate}T00:00:00Z`)
    const d = new Date(`${isoDate}T00:00:00Z`)
    if (Math.round((t.getTime() - d.getTime()) / 86400000) === 1) return '어제'
  }
  return `${Number(match[2])}.${Number(match[3])}`
}

export function dailyApi(memberId, signal, fetcher = fetch) {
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
      const response = await fetcher('/api/v1/daily-cases' + path, {
        method, body, headers, signal: controller.signal, cache: 'no-store', credentials: 'same-origin', redirect: 'error',
      })
      const data = await response.json().catch(() => null)
      if (!response.ok || !data) {
        throw Object.assign(new Error('Daily case request failed'), { status: response.status, code: data?.code })
      }
      return data
    } finally {
      clearTimeout(timer)
      signal.removeEventListener('abort', cancel)
    }
  }
}

function validateCaseView(data) {
  if (!data?.caseDate || !data?.caseCode || !data?.title) {
    throw new Error('Malformed daily case response')
  }
  return data
}

export async function fetchDailyCase(api, date = '') {
  const query = date ? '?date=' + encodeURIComponent(date) : ''
  return validateCaseView(await api('/today' + query))
}

export async function submitDailyVote(api, { caseDate, caseCode, stage, verdict }) {
  if (!caseDate || !caseCode || ![1, 2].includes(stage) || !VERDICT_CHOICES.some(c => c.code === verdict)) {
    throw Object.assign(new Error('Invalid vote payload'), { code: 'INVALID_CASE_REQUEST' })
  }
  const data = await api('/today/votes', {
    method: 'POST',
    body: { caseDate, caseCode, stage, verdict },
  })
  return validateCaseView(data)
}
