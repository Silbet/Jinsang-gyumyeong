import { validId } from './api.js'

export const LAUNDRY_CHANNELS = [
  { code: 'SPOKEN', label: '현장 말하기', hint: '카운터·전화에서 바로 입 밖으로 말하는 짧은 구어체' },
  { code: 'WRITTEN', label: '문자·리뷰 답글', hint: '카톡·배달앱 리뷰·게시판에 바로 붙여넣는 담백한 답글' },
]

export const LAUNDRY_SITUATIONS = [
  { code: 'GENERAL', label: '일반 응대' },
  { code: 'REFUND', label: '환불·교환' },
  { code: 'WAIT', label: '대기·지연' },
  { code: 'RUDE', label: '반말·고성' },
  { code: 'POLICY', label: '규정 거절' },
  { code: 'RULE', label: '수칙·촬영' },
  { code: 'CLOSING', label: '마감·운영' },
]

export const LAUNDRY_EXAMPLES = [
  { text: '아까부터 몇 번을 설명했는데요.', situation: 'GENERAL' },
  { text: '규정상 환불 절대 안 된다고요.', situation: 'REFUND' },
  { text: '다들 기다리는데 왜 혼자 난리세요?', situation: 'WAIT' },
  { text: '반말 좀 하지 마세요, 소리도 그만 지르시고요.', situation: 'RUDE' },
  { text: '영업 마감 끝났으니까 내일 오세요.', situation: 'CLOSING' },
  { text: '얼굴 찍지 마세요, 카메라 좀 끄세요.', situation: 'RULE' },
]

const errors = {
  INVALID_TONE_INPUT: '속마음을 2~300자로 입력하고 개인정보 확인 체크를 완료해 주세요.',
  INVALID_TONE_RESPONSE: 'AI 응답 형식을 확인하지 못했어요. 다시 시도해 주세요.',
  TONE_TIMEOUT: '응답 시간이 초과됐어요. 잠시 후 다시 시도해 주세요.',
  TONE_UNAVAILABLE: '말투 변환 서비스에 잠시 연결할 수 없어요. 잠시 후 다시 시도해 주세요.',
  AUTH_REQUIRED: '로그인 상태가 바뀌었어요. 다시 로그인해 주세요.',
  REQUEST_ORIGIN_REJECTED: '진상규명에 접속한 주소를 확인해 주세요.',
  RATE_LIMITED: '요청이 잠시 몰렸어요. 잠시 후 다시 시도해 주세요.',
  DAILY_LIMIT_REACHED: '오늘 이용 가능한 AI 횟수를 모두 사용했어요. 내일(UTC 기준) 다시 시도해 주세요.',
}

export const laundryMessage = error =>
  errors[error?.code] ?? '말투를 바꾸지 못했어요. 연결을 확인한 뒤 다시 시도해 주세요.'

export function engineBadge(engine) {
  return engine === 'AI' ? 'AI 현장 맞춤 변환' : '현장 실전 가이드 변환'
}

export function channelBadge(channel) {
  return channel === 'WRITTEN' ? '문자·리뷰 답글 버전' : '현장 말하기 버전'
}

export function laundryApi(memberId, signal, fetcher = fetch) {
  if (!validId(memberId)) throw new Error('Invalid member')
  return async (path, { method = 'POST', body, timeout = 35000 } = {}) => {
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
      const response = await fetcher('/api/v1/tone-laundry' + path, {
        method, body, headers, signal: controller.signal, cache: 'no-store', credentials: 'same-origin', redirect: 'error',
      })
      const data = await response.json().catch(() => null)
      if (!response.ok || !data) {
        throw Object.assign(new Error('Tone laundry request failed'), { status: response.status, code: data?.code })
      }
      return data
    } finally {
      clearTimeout(timer)
      signal.removeEventListener('abort', cancel)
    }
  }
}

export async function rewriteTone(api, { rawText, situation = 'GENERAL', channel = 'SPOKEN', confirmed }) {
  const trimmed = String(rawText ?? '').trim()
  if (!confirmed || trimmed.length < 2 || trimmed.length > 300
      || !LAUNDRY_SITUATIONS.some(s => s.code === situation)
      || !LAUNDRY_CHANNELS.some(c => c.code === channel)) {
    throw Object.assign(new Error('Invalid tone input'), { code: 'INVALID_TONE_INPUT' })
  }
  const data = await api('/rewrite', {
    method: 'POST',
    body: { rawText: trimmed, situation, channel, confirmed: true },
  })
  if (!data?.firm || !data?.gentle || !data?.deescalate || !data?.tip || !data?.engine) {
    throw Object.assign(new Error('Malformed tone response'), { code: 'INVALID_TONE_RESPONSE' })
  }
  return data
}
