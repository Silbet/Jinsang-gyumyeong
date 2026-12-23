import test from 'node:test'
import assert from 'node:assert/strict'
import { engineBadge, laundryApi, laundryMessage, rewriteTone } from '../src/records/laundry.js'

test('laundryApi sends same-origin header, validates response schema, and surfaces errors', async () => {
  const calls = []
  const fetcher = async (url, init) => {
    calls.push({ url, init })
    return new Response(JSON.stringify({
      engine: 'RULE_GUIDE',
      safetyMode: false,
      firm: '앞서 안내해 드린 기준에 따라 처리하겠습니다.',
      gentle: '다시 한번 안내해 드릴게요.',
      deescalate: '핵심 기준만 다시 정리해 드릴게요.',
      tip: '감정적 표현을 덜어냈어요.',
      disclaimer: '참고용이에요.',
    }), { status: 200, headers: { 'Content-Type': 'application/json' } })
  }
  const api = laundryApi(9, new AbortController().signal, fetcher)
  const out = await rewriteTone(api, {
    rawText: '  아까부터 몇 번을 설명했는데요.  ',
    situation: 'GENERAL',
    confirmed: true,
  })
  assert.equal(calls[0].url, '/api/v1/tone-laundry/rewrite')
  assert.equal(calls[0].init.headers['X-Jinsang-Member'], '9')
  assert.equal(calls[0].init.headers['X-Jinsang-Request'], '1')
  assert.equal(out.firm, '앞서 안내해 드린 기준에 따라 처리하겠습니다.')
  assert.equal(engineBadge('AI'), 'AI 맞춤 변환')
  assert.match(engineBadge('RULE_GUIDE'), /기본 가이드/)
})

test('rejects unconfirmed, short, over-limit, invalid situation, and malformed responses', async () => {
  let called = false
  const api = async () => { called = true; return {} }
  await assert.rejects(
    () => rewriteTone(api, { rawText: '환불 안 돼요.', situation: 'REFUND', confirmed: false }),
    err => err.code === 'INVALID_TONE_INPUT'
  )
  await assert.rejects(
    () => rewriteTone(api, { rawText: '아', situation: 'GENERAL', confirmed: true }),
    err => err.code === 'INVALID_TONE_INPUT'
  )
  await assert.rejects(
    () => rewriteTone(api, { rawText: '가'.repeat(301), situation: 'GENERAL', confirmed: true }),
    err => err.code === 'INVALID_TONE_INPUT'
  )
  await assert.rejects(
    () => rewriteTone(api, { rawText: '환불 안 돼요.', situation: 'BOGUS', confirmed: true }),
    err => err.code === 'INVALID_TONE_INPUT'
  )
  assert.equal(called, false)

  await assert.rejects(
    () => rewriteTone(async () => ({ firm: '만 있음' }), {
      rawText: '환불 안 돼요.', situation: 'REFUND', confirmed: true,
    }),
    err => err.code === 'INVALID_TONE_RESPONSE'
  )
  assert.match(laundryMessage({ code: 'TONE_TIMEOUT' }), /시간이 초과/)
  assert.match(laundryMessage({ code: 'DAILY_LIMIT_REACHED' }), /오늘 이용 가능한 AI 횟수/)
})
