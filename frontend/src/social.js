export const providers = Object.freeze({ google: 'Google', kakao: '카카오', naver: '네이버' })
const locations = { google: '/api/oauth2/authorization/google', kakao: '/api/oauth2/authorization/kakao',
  naver: '/api/oauth2/authorization/naver' }

export async function providerStatus(fetcher = fetch) {
  const response = await fetcher('/api/v1/social/providers', { cache: 'no-store', credentials: 'same-origin',
    signal: AbortSignal.timeout(4000) })
  if (response.status !== 200) throw new Error('Provider status unavailable')
  const data = await response.json()
  if (!data || Object.keys(providers).some((id) => typeof data[id] !== 'boolean')) {
    throw new Error('Provider status unavailable')
  }
  return Object.fromEntries(Object.keys(providers).map((id) => [id, data?.[id] === true]))
}

export async function beginSocial(provider, mode, password, fetcher = fetch) {
  if (!Object.hasOwn(locations, provider) || !['login', 'link'].includes(mode)) throw new Error('Social request')
  const response = await fetcher('/api/v1/social/' + provider + '/start', {
    method: 'POST', credentials: 'same-origin', cache: 'no-store', signal: AbortSignal.timeout(8000),
    headers: { 'Content-Type': 'application/json', 'X-Jinsang-Request': '1' },
    body: JSON.stringify(mode === 'link' ? { mode, password } : { mode }),
  })
  const data = await response.json().catch(() => null)
  if (response.status !== 200 || data?.next !== locations[provider]) {
    throw Object.assign(new Error('Social unavailable'), { status: response.status, code: data?.code })
  }
  return data.next
}

export async function readSocialOutcome(fetcher = fetch) {
  const response = await fetcher('/api/v1/social/result', { cache: 'no-store', credentials: 'same-origin',
    signal: AbortSignal.timeout(4000) })
  if (response.status !== 200) throw new Error('Social result unavailable')
  const data = await response.json()
  if (typeof data?.result !== 'string') throw new Error('Social result unavailable')
  return data.result
}

export function sessionCheckedSocialOutcome(outcome, member) {
  if (outcome === 'signed-in' || outcome === 'linked') return member ? outcome : 'failed'
  return outcome === 'failed' || outcome === 'link-conflict' ? outcome : undefined
}
