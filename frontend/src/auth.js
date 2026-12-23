export const PASSWORD_MIN = 8
export const PASSWORD_MAX = 32
export const LOGIN_PASSWORD_MAX = 128

const messages = {
  AUTH_REQUIRED: '로그인 상태를 확인할 수 없어요. 다시 로그인해 주세요.',
  RECENT_LOGIN_REQUIRED: '로그아웃한 뒤 소셜 계정으로 다시 로그인하고 5분 안에 진행해 주세요.',
  CONFIRM_WITHDRAWAL: '확인 문구를 정확히 입력해 주세요.',
  RECORD_BUSY: '대본 생성이나 분석이 진행 중이에요. 완료 후 다시 시도해 주세요.',
  RESET_DELIVERY_UNAVAILABLE: '메일 발송이 아직 설정되지 않았어요. 지금은 재설정 링크를 받을 수 없어요.',
  RESET_TRY_LATER: '요청이 많아요. 잠시 뒤 다시 시도해 주세요.',
  INVALID_RESET_LINK: '재설정 링크가 만료됐거나 이미 사용됐어요. 새 링크를 요청해 주세요.',
  WRONG_CURRENT_PASSWORD: '현재 비밀번호가 맞지 않아요.',
  SAME_PASSWORD: '현재와 다른 비밀번호를 정해 주세요.',
  INVALID_EMAIL: '이메일 주소 형식을 확인해 주세요.',
  INVALID_PASSWORD: '비밀번호는 공백 없이 8~32자이며 영문과 숫자가 모두 필요해요.',
  DUPLICATE_EMAIL: '이미 가입한 이메일이에요. 로그인해 주세요.',
  INVALID_CREDENTIALS: '이메일 또는 비밀번호를 확인해 주세요.',
  REQUEST_ORIGIN_REJECTED: '현재 진상규명 주소에서 다시 시도해 주세요.',
  LAST_LOGIN_METHOD: '이 소셜 계정이 유일한 로그인 수단이라 연결을 해제할 수 없어요.',
  SOCIAL_NOT_LINKED: '연결된 소셜 계정을 찾을 수 없어요.',
}

export function passwordChecks(value) {
  const text = typeof value === 'string' ? value : ''
  return {
    length: text.length >= PASSWORD_MIN && text.length <= PASSWORD_MAX,
    letter: /[a-z]/i.test(text),
    number: /[0-9]/.test(text),
    noSpace: text.length > 0 && !/\s/.test(text),
  }
}

export function validPassword(value) {
  if (typeof value !== 'string') return false
  const c = passwordChecks(value)
  return c.length && c.letter && c.number && c.noSpace
}

export function authMessage(error) {
  return messages[error?.code] ?? '서버에 연결하지 못했어요. 연결 상태를 확인하고 다시 시도해 주세요.'
}

const expectedStatus = {
  'DELETE /members/me': 204,
  'POST /password-resets': 202,
  'POST /password-resets/complete': 204,
  'POST /members': 201,
  'POST /sessions': 200,
  'GET /sessions/current': 200,
  'DELETE /sessions/current': 204,
  'PATCH /members/me/password': 204,
}

export async function authRequest(path, { method = 'GET', body } = {}, fetcher = fetch) {
  const expected = expectedStatus[method + ' ' + path]
  if (expected === undefined) throw new Error('Unsupported authentication request')
  const headers = { Accept: 'application/json' }
  if (method !== 'GET') headers['X-Jinsang-Request'] = '1'
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const response = await fetcher('/api/v1' + path, {
    method, headers, credentials: 'same-origin', cache: 'no-store', signal: AbortSignal.timeout(8000),
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  if (!response.ok) {
    const details = await response.json().catch(() => ({}))
    throw Object.assign(new Error('Authentication request failed'), { status: response.status, code: typeof details?.code === 'string' ? details.code : undefined })
  }
  if (response.status !== expected) throw new Error('Unexpected authentication response status')
  if (expected !== 200) return null
  const member = await response.json()
  if (!Number.isSafeInteger(member?.memberId) || member.memberId < 1 || (member.email !== null && (typeof member.email !== 'string' || !member.email.trim()))) {
    throw new Error('Unexpected session response')
  }
  return member
}

export async function fetchAccountProfile(fetcher = fetch) {
  const response = await fetcher('/api/v1/members/me', {
    method: 'GET',
    headers: { Accept: 'application/json' },
    credentials: 'same-origin',
    cache: 'no-store',
    signal: AbortSignal.timeout(8000),
  })
  if (!response.ok) {
    const details = await response.json().catch(() => ({}))
    throw Object.assign(new Error('Account profile request failed'), {
      status: response.status,
      code: typeof details?.code === 'string' ? details.code : undefined,
    })
  }
  const profile = await response.json()
  if (!Number.isSafeInteger(profile?.memberId) || !Array.isArray(profile?.linkedProviders)) {
    throw new Error('Unexpected account profile response')
  }
  return profile
}

export async function unlinkSocialProvider(provider, fetcher = fetch) {
  if (!['google', 'kakao', 'naver'].includes(provider)) throw new Error('Unsupported social provider')
  const response = await fetcher('/api/v1/members/me/social/' + provider, {
    method: 'DELETE',
    headers: { Accept: 'application/json', 'X-Jinsang-Request': '1' },
    credentials: 'same-origin',
    cache: 'no-store',
    signal: AbortSignal.timeout(8000),
  })
  if (!response.ok) {
    const details = await response.json().catch(() => ({}))
    throw Object.assign(new Error('Social unlink failed'), {
      status: response.status,
      code: typeof details?.code === 'string' ? details.code : undefined,
    })
  }
  if (response.status !== 204) throw new Error('Unexpected social unlink response status')
  return null
}
