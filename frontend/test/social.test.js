import test from 'node:test'
import assert from 'node:assert/strict'
import { providerStatus, beginSocial, readSocialOutcome } from '../src/social.js'

test('명시적으로 true인 제공자만 활성으로 읽는다', async () => {
  assert.deepEqual(await providerStatus(async () => Response.json({ google: true, kakao: false, naver: false })),
    { google: true, kakao: false, naver: false })
})

test('로그인에는 비밀번호를 싣지 않고, 정해진 제공자 경로만 연다', async () => {
  assert.equal(await beginSocial('naver', 'login', 'fixture-unused-1', async (path, init) => {
    assert.equal(path, '/api/v1/social/naver/start')
    assert.equal(init.headers['X-Jinsang-Request'], '1')
    assert.deepEqual(JSON.parse(init.body), { mode: 'login' })
    return Response.json({ next: '/api/oauth2/authorization/naver' })
  }), '/api/oauth2/authorization/naver')
  await assert.rejects(beginSocial('google', 'login', '', async () => Response.json({ next: '/unexpected' })))
})

test('소셜 연결에서 세션 만료와 비밀번호 오류를 구분한다', async () => {
  for (const [status, code] of [[401, 'AUTH_REQUIRED'], [400, 'WRONG_CURRENT_PASSWORD']]) {
    await assert.rejects(beginSocial('google', 'link', 'fixture-only9',
      async () => Response.json({ code }, { status })), { status, code })
  }
})

test('provider status distinguishes a valid empty configuration from temporary or malformed responses', async () => {
  const off = { google: false, kakao: false, naver: false }
  assert.deepEqual(await providerStatus(async () => Response.json(off)), off)
  await assert.rejects(providerStatus(async () => Response.json(off, { status: 503 })))
  await assert.rejects(providerStatus(async () => Response.json({ ...off, naver: 'true' })))
  await assert.rejects(providerStatus(async () => Response.json({ google: true })))
  await assert.rejects(providerStatus(async () => { throw new TypeError('offline') }))
})

test('the callback result is not treated as success on missing, malformed, or failed responses', async () => {
  assert.equal(await readSocialOutcome(async () => Response.json({ result: 'signed-in' })), 'signed-in')
  assert.equal(await readSocialOutcome(async () => Response.json({ result: '' })), '')
  await assert.rejects(readSocialOutcome(async () => Response.json({ result: 'signed-in' }, { status: 503 })))
  await assert.rejects(readSocialOutcome(async () => Response.json({ result: null })))
  await assert.rejects(readSocialOutcome(async () => { throw new TypeError('offline') }))
})

test('callback success requires a restored local session', async () => {
  const { sessionCheckedSocialOutcome } = await import('../src/social.js')
  assert.equal(sessionCheckedSocialOutcome('signed-in', null), 'failed')
  assert.equal(sessionCheckedSocialOutcome('signed-in', { memberId: 7, email: null }), 'signed-in')
  assert.equal(sessionCheckedSocialOutcome('linked', undefined), 'failed')
  assert.equal(sessionCheckedSocialOutcome('linked', { memberId: 8, email: 'local@example.invalid' }), 'linked')
  assert.equal(sessionCheckedSocialOutcome('link-conflict', null), 'link-conflict')
  assert.equal(sessionCheckedSocialOutcome('toString', null), undefined)
})
