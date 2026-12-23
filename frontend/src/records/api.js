const errors = {
  RECORD_RESULT_UNAVAILABLE: '분석 결과를 아직 볼 수 없어요. 기록 상태를 다시 확인해 주세요.',
  AUDIO_NOT_FOUND: '보관 중인 원본 녹음이 없어요.',
  TRANSCRIPT_NOT_FOUND: '대본을 찾을 수 없어요. 기록을 다시 열어 주세요.',
  INVALID_RECORD_STATE: '기록 상태가 바뀌었어요. 기록을 다시 열어 주세요.',
  INVALID_UTTERANCE: '발언 내용과 길이를 확인해 주세요.',
  INVALID_SPEAKER: '각 발언의 화자를 확인해 주세요.',
  INVALID_ROLE_MAPPING: '나(직원) 화자를 다시 지정해 주세요.',
  EMPTY_TRANSCRIPT: '대본에 발언을 입력해 주세요.',
  INVALID_MASK_MODE: '가림 상태를 확인한 뒤 다시 저장해 주세요.',
  INVALID_UPLOAD: '녹음 파일과 녹음 시각을 확인해 주세요.',
  INVALID_REQUEST: '입력한 내용을 확인한 뒤 다시 시도해 주세요.',
  AUTH_REQUIRED: '로그인 상태가 바뀌었어요. 다시 로그인해 주세요.',
  INVALID_RECORDED_AT: '휴대폰의 날짜와 시간을 확인해 주세요.',
  AUDIO_TOO_LONG: '10분 이내의 녹음 파일을 선택해 주세요.',
  AUDIO_CHECK_TIMEOUT: '녹음 파일 확인 시간이 초과됐어요. 잠시 후 다시 시도해 주세요.',
  AUDIO_CHECK_UNAVAILABLE: '파일을 확인하지 못했어요. 잠시 후 다시 시도해 주세요.',
  UNSUPPORTED_AUDIO: '지원하지 않는 녹음 형식이에요. 다른 브라우저에서 시도해 주세요.',
  AUDIO_TOO_LARGE: '25MB를 넘었어요. 기기에 저장한 뒤 조금 짧게 녹음해 주세요.',
  UPLOAD_RETIRED: '이미 전체 삭제한 녹음이에요. 다시 전송할 수 없어요.',
  INVALID_SOURCE_TURN: '기준 발언이 바뀌었어요. 내 기록에서 최신 대본을 열어 주세요.',
  SUPPLEMENT_UNCHANGED: '발언, 화자 또는 상황 설명을 수정해 주세요. 보완 횟수는 그대로예요.',
  UPLOAD_CONFLICT: '이미 전송된 녹음과 내용이 달라요. 내 기록을 확인해 주세요.',
  STT_IN_PROGRESS: '이미 음성을 변환하고 있어요. 잠시 후 상태를 확인해 주세요.',
  STT_NOT_CONFIGURED: '원본을 저장했어요. 서버에 AssemblyAI 키를 설정한 뒤 이 기록에서 다시 시도해 주세요.',
  STT_EMPTY_TRANSCRIPT: '목소리를 구분하지 못했어요. 녹음에 대화가 들리는지 확인해 주세요.',
  STT_INVALID_AUDIO: '음성을 읽지 못했어요. 녹음 상태를 확인해 주세요.',
  STT_UPSTREAM_FAILED: '음성 변환에 실패했어요. 같은 녹음으로 다시 시도할 수 있어요.',
  STT_JOB_EXPIRED: '음성 변환이 중단됐어요. 원본을 보관 중이니 이 기록에서 다시 시도해 주세요.',
  STT_TIMEOUT: '음성 변환 시간이 초과됐어요. 원본은 보관 중이에요.',
  ANALYSIS_NOT_CONFIGURED: '검토한 대본을 저장했어요. 서버에 판정 모델을 설정한 뒤 다시 분석해 주세요.',
  INVALID_ANALYSIS: '응답 형식이나 발언 근거를 확인할 수 없어 결과를 저장하지 않았어요. 다시 분석해 주세요.',
  ANALYSIS_JOB_EXPIRED: '분석이 중단됐어요. 검토한 대본으로 다시 시도해 주세요.',
  ANALYSIS_VERSION_MISMATCH: '최신 대본을 다시 확인해 주세요.',
  ANALYSIS_TIMEOUT: '분석 시간이 초과됐어요. 검토한 대본으로 다시 시도해 주세요.',
  ANALYSIS_UNAVAILABLE: '판정 서비스에 연결할 수 없어요. 잠시 후 다시 시도해 주세요.',
  ANALYSIS_FAILED: '결과를 저장하지 못했어요. 잠시 후 다시 시도해 주세요.',
  RECORD_BUSY: '처리 중인 기록이에요. 처리가 끝난 뒤 다시 시도해 주세요.',
  REVIEW_REQUIRED: '먼저 화자와 대본을 검토해 주세요.',
  BOTH_SPEAKERS_REQUIRED: '화자 A와 B의 발언을 모두 확인해 주세요.',
  RECORD_NOT_FOUND: '이 기록을 찾을 수 없어요.',
  TRANSCRIPT_LOCKED: '이미 확정한 대본이에요. 내 기록에서 다시 열어 주세요.',
  SUPPLEMENT_LIMIT_REACHED: '보완 재분석 가능 횟수(2회)를 모두 사용했어요.',
  SUPPLEMENT_NOT_ALLOWED: '판단 유보 상태에서만 보완할 수 있어요.',
  SUPPLEMENT_VERSION_MISMATCH: '이미 더 최신 대본이 있어요. 최신 기록을 다시 열어 확인해 주세요.',
  SUPPLEMENT_CONFLICT: '같은 보완 요청으로 다른 내용이 전송됐어요. 최신 기록을 다시 열어 확인해 주세요.',
  INVALID_RECORD_ID: '올바른 기록 번호가 아니에요.',
  INVALID_CURSOR: '목록 위치가 올바르지 않아요. 다시 불러와 주세요.',
  INVALID_FILTER: '조회 조건을 확인해 주세요. 시작일은 종료일과 같거나 이전이어야 해요.',
  REVIEW_TOO_LONG: '발언 1,200개, 한 발언 2,000자, 전체 3만 자까지 가능해요. 원본은 내 기록에서 저장하고 짧게 나눠 녹음해 주세요.',
  REQUEST_ORIGIN_REJECTED: '진상규명에 접속한 주소를 확인해 주세요.',
  RATE_LIMITED: '요청이 잠시 몰렸어요. 잠시 후 다시 시도해 주세요.',
  DAILY_LIMIT_REACHED: '오늘 이용 가능한 횟수를 모두 사용했어요. 내일(UTC 기준) 다시 시도해 주세요.',
}

export const message = error => errors[error?.code] ?? '요청을 완료하지 못했어요. 연결을 확인한 뒤 다시 시도해 주세요.'
export const states = {
  STORED: '전사 전', TRANSCRIBING: '음성 변환 중', PENDING_REVIEW: '검토 대기', NEEDS_ROLE: '화자 확인',
  PROCESSING: '분석 중', COMPLETED: '분석 완료', NEEDS_INFO: '판단 유보', FAILED: '재시도 필요',
}
export const verdicts = { NEITHER: '진상 없음', BOTH: '막상막하', EMPLOYEE: '직원 진상', CUSTOMER: '고객 진상' }
export const levels = { NONE: '없음', MILD: '경미', CAUTION: '주의', SEVERE: '심각' }

const isAssignedSpeaker = speaker => speaker === 'A' || speaker === 'B'

export function resolveUserRole(transcript) {
  if (!isAssignedSpeaker(transcript?.employeeSpeaker) || !isAssignedSpeaker(transcript?.userSpeaker)) {
    return 'EMPLOYEE'
  }
  return transcript.userSpeaker === transcript.employeeSpeaker ? 'EMPLOYEE' : 'CUSTOMER'
}

export function roleLabel(role, transcript = null) {
  if (role !== 'EMPLOYEE' && role !== 'CUSTOMER') return ''
  const selfRole = resolveUserRole(transcript)
  const base = role === 'EMPLOYEE' ? '직원' : '고객'
  return role === selfRole ? `${base}(나)` : base
}

export function turnSpeakerLabel(speaker, transcript) {
  if (!isAssignedSpeaker(speaker)) return '화자 선택'
  if (!isAssignedSpeaker(transcript?.employeeSpeaker)) {
    return speaker === 'A' ? '화자 A' : '화자 B'
  }
  const role = speaker === transcript.employeeSpeaker ? 'EMPLOYEE' : 'CUSTOMER'
  return roleLabel(role, transcript)
}

const HISTORY_FALLBACK_TITLES = {
  STORED: '음성 변환 전 녹음 대화',
  TRANSCRIBING: '음성을 글로 옮기는 중인 대화',
  PENDING_REVIEW: '대본 검토 대기 중인 대화',
  NEEDS_ROLE: '화자 확인이 필요한 대화',
  PROCESSING: 'AI가 상황을 분석 중인 대화',
  NEEDS_INFO: '상황 보완이 필요한 대화',
  FAILED: '다시 확인이 필요한 대화',
  COMPLETED: '분석이 완료된 대화',
}

export function historyTitle(item, activeJob = null) {
  const raw = typeof item?.title === 'string' ? item.title.replace(/\s+/g, ' ').trim() : ''
  if (raw) return raw
  if (activeJob?.label) return `${activeJob.label}인 대화`
  if (item?.status === 'COMPLETED' && verdicts[item.finalVerdict]) {
    return `${verdicts[item.finalVerdict]} 분석 완료 대화`
  }
  return HISTORY_FALLBACK_TITLES[item?.status] ?? '저장된 대화 기록'
}
export function validId(id) {
  return Number.isSafeInteger(id) && id > 0
}

function localDayStartIso(dateStr, addDays = 0) {
  if (!dateStr) return null
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(dateStr)
  if (!match) return undefined
  const year = Number(match[1])
  const month = Number(match[2])
  const day = Number(match[3])
  const check = new Date(year, month - 1, day, 0, 0, 0, 0)
  if (Number.isNaN(check.getTime()) || check.getFullYear() !== year
      || check.getMonth() !== month - 1 || check.getDate() !== day) {
    return undefined
  }
  const target = addDays ? new Date(year, month - 1, day + addDays, 0, 0, 0, 0) : check
  const iso = target.toISOString()
  if (!/^[1-9]\d{3}-/.test(iso)) return undefined
  return iso
}

export function historyQuery({ before = null, fromDate = '', untilDate = '', status = '', verdict = '' } = {}) {
  const params = new URLSearchParams()
  if (before !== null && before !== undefined) {
    if (!validId(before)) return null
    params.set('before', String(before))
  }
  if (fromDate && untilDate && fromDate > untilDate) return null
  const fromIso = localDayStartIso(fromDate, 0)
  const untilIso = localDayStartIso(untilDate, 1)
  if (fromIso === undefined || untilIso === undefined) return null
  if (fromIso) params.set('from', fromIso)
  if (untilIso) params.set('until', untilIso)
  if (status) {
    if (!Object.hasOwn(states, status)) return null
    params.set('status', status)
  }
  if (verdict) {
    if (!Object.hasOwn(verdicts, verdict)) return null
    if (status && status !== 'COMPLETED') return null
    params.set('verdict', verdict)
  }
  const query = params.toString()
  return query ? '?' + query : ''
}

export function recordApi(memberId, signal, fetcher = fetch) {
  if (!validId(memberId)) throw new Error('Invalid member')
  return async (path, { method = 'GET', body, key, download = false, timeout = 20000 } = {}) => {
    const headers = { 'X-Jinsang-Member': String(memberId), Accept: 'application/json' }
    if (download) headers.Accept = 'audio/*, application/json'
    if (method !== 'GET') headers['X-Jinsang-Request'] = '1'
    if (key) headers['Idempotency-Key'] = key
    if (body && !(body instanceof FormData)) {
      headers['Content-Type'] = 'application/json'
      body = JSON.stringify(body)
    }
    const controller = new AbortController()
    const cancel = () => controller.abort()
    signal.throwIfAborted()
    signal.addEventListener('abort', cancel, { once: true })
    const timer = setTimeout(cancel, timeout)
    try {
      const response = await fetcher('/api/v1/records' + path, {
        method, body, headers, signal: controller.signal, cache: 'no-store', credentials: 'same-origin', redirect: 'error',
      })
      if (method === 'DELETE' && response.status === 204) return
      if (download && response.ok) {
        const blob = await response.blob()
        if (!blob.size || !blob.type.startsWith('audio/')) throw new Error('Invalid audio')
        const name = response.headers.get('Content-Disposition')?.match(/recording-\d+\.(?:webm|m4a|ogg|mp3|wav|aac)\b/i)?.[0]
        return { blob, name: name ?? 'recording' }
      }
      const data = await response.json().catch(() => null)
      if (!response.ok || !data || method === 'DELETE') {
        throw Object.assign(new Error('Record request failed'), { status: response.status, code: data?.code })
      }
      return data
    } finally {
      clearTimeout(timer)
      signal.removeEventListener('abort', cancel)
    }
  }
}

// 같은 녹음에 대한 재시도는 항상 같은 키·시작 시각·원본을 보낸다.
export function uploadRecording(api, capture, consent) {
  if (consent !== true || !capture?.audio?.size || !capture.key) throw new Error('Consent required')
  const body = new FormData()
  body.append('audio', capture.audio, 'recording.' + capture.extension)
  body.append('recordedAt', capture.recordedAt)
  body.append('sttConsent', 'true')
  return api('', { method: 'POST', body, key: capture.key, timeout: 120000 }).then(receipt => {
    const status = receipt?.status === 'LIMIT_REACHED' ? 'NEEDS_INFO' : receipt?.status
    if (!validId(receipt?.recordId) || !Object.hasOwn(states, status)) throw new Error('Invalid receipt')
    return { ...receipt, status }
  })
}
