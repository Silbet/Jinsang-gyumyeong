import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import {
  authRequest,
  authMessage,
  fetchAccountProfile,
  unlinkSocialProvider,
  passwordChecks,
  validPassword,
} from '../src/auth.js'

test('restores a social-only session without requiring or inventing email', async () => {
  const session = { memberId: 17, email: null }
  assert.deepEqual(await authRequest('/sessions/current', {},
    async () => Response.json(session)), session)
  await assert.rejects(authRequest('/sessions/current', {},
    async () => Response.json({ memberId: 17 })), /Unexpected session response/)
})

test('로그인 요청은 같은 출처로 전송하고 인증 정보는 JSON에만 싣는다', async () => {
  const email = 'fixture@example.invalid'
  const result = await authRequest('/sessions', { method: 'POST', body: { email, password: 'fixture-123' } },
    async (path, options) => {
      assert.equal(path, '/api/v1/sessions')
      assert.equal(options.credentials, 'same-origin')
      assert.equal(options.cache, 'no-store')
      assert.equal(options.headers['X-Jinsang-Request'], '1')
      assert.equal(JSON.parse(options.body).email, email)
      return new Response(JSON.stringify({ memberId: 1, email }), { status: 200 })
    })
  assert.deepEqual(result, { memberId: 1, email })
})

test('중복 가입과 인증 실패에 맞는 메시지를 사용한다', async () => {
  await assert.rejects(authRequest('/members', { method: 'POST', body: {} },
    async () => new Response(JSON.stringify({ code: 'DUPLICATE_EMAIL' }), { status: 409 })),
  (error) => error.status === 409 && authMessage(error).includes('이미 가입'))
})

test('서버 장애 또는 세션 응답 형식이 다르면 로그인으로 표시하지 않는다', async () => {
  await assert.rejects(authRequest('/sessions/current', {}, async () => new Response('not-json', { status: 502 })))
  await assert.rejects(authRequest('/sessions/current', {}, async () => Response.json({ email: 'e' })))
})

test('가입 201과 로그아웃 204는 비어 있는 응답을 허용한다', async () => {
  assert.equal(await authRequest('/members', { method: 'POST', body: {} },
    async () => new Response(null, { status: 201 })), null)
  assert.equal(await authRequest('/sessions/current', { method: 'DELETE' },
    async () => new Response(null, { status: 204 })), null)
})

test('가입 비밀번호는 공백 없이 8~32자이며 영문과 숫자 정책을 따른다', () => {
  assert.equal(validPassword('onlyletters'), false)
  assert.equal(validPassword('12345678'), false)
  assert.equal(validPassword('abc123'), false)
  assert.equal(validPassword('a' + '1'.repeat(31)), true)
  assert.equal(validPassword('a' + '1'.repeat(32)), false)
  assert.equal(validPassword('abc 12345'), false)
  assert.equal(validPassword('가ab12345'), true)
  assert.deepEqual(passwordChecks('ab123456'), {
    length: true,
    letter: true,
    number: true,
    noSpace: true,
  })
  assert.deepEqual(passwordChecks('ab 1234'), {
    length: false,
    letter: true,
    number: true,
    noSpace: false,
  })
})

test('계정 프로필 조회와 소셜 연결 해제 요청은 동일 출처 정책과 오류 코드를 처리한다', async () => {
  const profile = await fetchAccountProfile(async (path, options) => {
    assert.equal(path, '/api/v1/members/me')
    assert.equal(options.credentials, 'same-origin')
    assert.equal(options.cache, 'no-store')
    return Response.json({
      memberId: 9,
      email: 'user@example.invalid',
      hasPassword: true,
      createdAt: '2026-12-23T01:00:00Z',
      linkedProviders: ['google'],
      recordCount: 3,
      completedAnalysisCount: 2,
      unlockedDexCount: 5,
      totalDexCount: 32,
      worldcupCount: 1,
    })
  })
  assert.equal(profile.memberId, 9)
  assert.deepEqual(profile.linkedProviders, ['google'])

  assert.equal(await unlinkSocialProvider('google', async (path, options) => {
    assert.equal(path, '/api/v1/members/me/social/google')
    assert.equal(options.method, 'DELETE')
    assert.equal(options.headers['X-Jinsang-Request'], '1')
    return new Response(null, { status: 204 })
  }), null)

  await assert.rejects(
    unlinkSocialProvider('kakao', async () => Response.json({ code: 'LAST_LOGIN_METHOD' }, { status: 409 })),
    (err) => err.status === 409 && authMessage(err).includes('유일한 로그인 수단'),
  )
  await assert.rejects(unlinkSocialProvider('unknown'), /Unsupported social provider/)
})


test('오류 응답이 null이어도 정상적인 인증 오류로 표시한다', async () => {
  for (const status of [401, 403]) {
    await assert.rejects(authRequest('/sessions/current', {},
      async () => Response.json(null, { status })),
    (error) => error.status === status && typeof authMessage(error) === 'string')
  }
})

test('요청마다 정의된 정상 응답 상태 이외에는 성공으로 표시하지 않는다', async () => {
  const member = { memberId: 1, email: 'fixture@example.invalid' }
  for (const [path, method, status] of [
    ['/members', 'POST', 200], ['/members', 'POST', 204], ['/sessions', 'POST', 201],
    ['/sessions', 'POST', 204], ['/sessions/current', 'GET', 201],
    ['/sessions/current', 'DELETE', 200], ['/sessions/current', 'DELETE', 201],
  ]) {
    await assert.rejects(authRequest(path, { method },
      async () => new Response(status === 204 ? null : JSON.stringify(member), { status })),
    (error) => /Unexpected authentication response status/.test(error.message) && authMessage(error).includes('서버'))
  }
})
test('비밀번호 변경은 현재 계정 경로에 PATCH로 요청하고 204만 성공으로 읽는다', async () => {
  assert.equal(await authRequest('/members/me/password', { method: 'PATCH', body: {
    currentPassword: 'synthetic-old-1', newPassword: 'synthetic-new-2',
  } }, async (path, request) => {
    assert.equal(path, '/api/v1/members/me/password')
    assert.equal(request.method, 'PATCH')
    assert.equal(request.headers['X-Jinsang-Request'], '1')
    return new Response(null, { status: 204 })
  }), null)
})

test('계정 관리 페이지(.account-page)는 모바일과 데스크톱 모두 가운데 정렬을 유지한다', () => {
  const css = readFileSync(new URL('../src/shell.css', import.meta.url), 'utf8')
  const desktopBlock = css.match(/@media\s*\(min-width:\s*1024px\)\s*\{\s*\.account-page\s*\{[^}]*\}\s*\}/)
  assert.ok(desktopBlock, '데스크톱 .account-page 미디어 쿼리가 존재해야 합니다')
  assert.match(desktopBlock[0], /margin:\s*0\s+auto\s*;/)
  assert.doesNotMatch(desktopBlock[0], /margin:\s*0\s*;/)
})
