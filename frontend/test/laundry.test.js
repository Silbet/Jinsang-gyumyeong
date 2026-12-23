import test from 'node:test'
import assert from 'node:assert/strict'
import {
  LAUNDRY_CHANNELS, LAUNDRY_SITUATIONS, channelBadge, engineBadge,
  laundryApi, laundryMessage, rewriteTone,
} from '../src/records/laundry.js'

test('laundryApi sends same-origin header, channel, validates response schema, and surfaces errors', async () => {
  const calls = []
  const fetcher = async (url, init) => {
    calls.push({ url, init })
    return new Response(JSON.stringify({
      engine: 'RULE_GUIDE',
      channel: 'SPOKEN',
      safetyMode: false,
      firm: '손님, 아까 말씀드린 대로 이 부분은 규정이 같아서 바뀌긴 어려워요.',
      gentle: '혹시 헷갈리셨을까요? 핵심만 짧게 다시 말씀드릴게요.',
      deescalate: '여기서 결정하긴 어렵고, 필요하시면 점장님 연결해 드릴까요?',
      tip: '현장에서 바로 말할 수 있는 구어체로 다듬었어요.',
      disclaimer: '참고용이에요.',
    }), { status: 200, headers: { 'Content-Type': 'application/json' } })
  }
  const api = laundryApi(9, new AbortController().signal, fetcher)
  const out = await rewriteTone(api, {
    rawText: '  아까부터 몇 번을 설명했는데요.  ',
    situation: 'GENERAL',
    channel: 'SPOKEN',
    confirmed: true,
  })
  assert.equal(calls[0].url, '/api/v1/tone-laundry/rewrite')
  assert.equal(calls[0].init.headers['X-Jinsang-Member'], '9')
  assert.equal(calls[0].init.headers['X-Jinsang-Request'], '1')
  assert.equal(JSON.parse(calls[0].init.body).channel, 'SPOKEN')
  assert.equal(out.channel, 'SPOKEN')
  assert.match(out.firm, /말씀드린 대로/)
  assert.equal(engineBadge('AI'), 'AI 현장 맞춤 변환')
  assert.match(engineBadge('RULE_GUIDE'), /현장 실전 가이드/)
  assert.equal(channelBadge('SPOKEN'), '현장 말하기 버전')
  assert.equal(channelBadge('WRITTEN'), '문자·리뷰 답글 버전')
  assert.equal(LAUNDRY_CHANNELS.length, 2)
  assert.ok(LAUNDRY_SITUATIONS.some(s => s.code === 'RUDE'))
  assert.ok(LAUNDRY_SITUATIONS.some(s => s.code === 'RULE'))
})

test('rejects unconfirmed, short, over-limit, invalid situation/channel, and malformed responses', async () => {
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
  await assert.rejects(
    () => rewriteTone(api, { rawText: '환불 안 돼요.', situation: 'REFUND', channel: 'FAX', confirmed: true }),
    err => err.code === 'INVALID_TONE_INPUT'
  )
  assert.equal(called, false)

  await assert.rejects(
    () => rewriteTone(async () => ({ firm: '만 있음' }), {
      rawText: '환불 안 돼요.', situation: 'REFUND', channel: 'WRITTEN', confirmed: true,
    }),
    err => err.code === 'INVALID_TONE_RESPONSE'
  )
  assert.match(laundryMessage({ code: 'TONE_TIMEOUT' }), /시간이 초과/)
  assert.match(laundryMessage({ code: 'DAILY_LIMIT_REACHED' }), /오늘 이용 가능한 AI 횟수/)
})
