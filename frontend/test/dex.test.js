import test from 'node:test'
import assert from 'node:assert/strict'
import { nicknameArt } from '../src/records/nicknames.js'
import {
  DEX_CATEGORIES, dexApi, dexMessage, dexShapeClass, fetchBehaviorDex,
  filterDexItems, severityBadge, submitDexQuiz,
} from '../src/records/dex.js'

test('nicknameArt resolves all 32 original behavior codes A01..D08 with sprite metadata', () => {
  for (const cat of ['A', 'B', 'C', 'D']) {
    for (let i = 1; i <= 8; i++) {
      const code = `${cat}0${i}`
      const art = nicknameArt(code)
      assert.ok(art, `missing sprite art for ${code}`)
      assert.ok(['o', 'n'].includes(art.sheet))
      assert.match(art.box, /^\d+ \d+ \d+ \d+$/)
    }
  }
  assert.equal(nicknameArt('F01'), null)
  assert.equal(nicknameArt('Z99'), null)
})

test('category shapes, severity badges, and filters cover all 6 categories including safety alerts', () => {
  assert.equal(DEX_CATEGORIES.length, 7)
  assert.equal(dexShapeClass('A', false), 'shape-squircle')
  assert.equal(dexShapeClass('B', false), 'shape-circle')
  assert.equal(dexShapeClass('C', false), 'shape-leaf')
  assert.equal(dexShapeClass('D', false), 'shape-sharp')
  assert.equal(dexShapeClass('E', false), 'shape-badge')
  assert.equal(dexShapeClass('E', true), 'shape-shield')
  assert.equal(dexShapeClass('F', true), 'shape-shield')
  assert.equal(severityBadge('SEVERE').tone, 'danger')
  assert.equal(severityBadge('CAUTION_TO_SEVERE').tone, 'escalate')
  assert.equal(severityBadge('CAUTION').tone, 'warn')

  const sample = [
    { code: 'A01', categoryCode: 'A', unlocked: true },
    { code: 'E03', categoryCode: 'E', unlocked: false },
    { code: 'F01', categoryCode: 'F', unlocked: true },
  ]
  assert.equal(filterDexItems(sample, 'ALL', 'ALL').length, 3)
  assert.equal(filterDexItems(sample, 'F', 'ALL').length, 1)
  assert.equal(filterDexItems(sample, 'ALL', 'UNLOCKED').length, 2)
  assert.deepEqual(filterDexItems(sample, 'E', 'LOCKED').map(i => i.code), ['E03'])
})

test('dexApi sends headers, accepts extended E/F codes, validates schemas, and rejects invalid inputs', async () => {
  const calls = []
  const fetcher = async (url, init) => {
    calls.push({ url, init })
    if (url === '/api/v1/behavior-dex') {
      return new Response(JSON.stringify({
        unlockedCount: 0, totalCount: 42, completionPercent: 0, categories: [], items: [], disclaimer: '학습 도감',
      }), { status: 200, headers: { 'Content-Type': 'application/json' } })
    }
    if (url === '/api/v1/behavior-dex/F01/quiz') {
      return new Response(JSON.stringify({
        code: 'F01', correct: true, newlyUnlocked: true, unlocked: true, explanation: '안전 최우선',
        dex: { unlockedCount: 1, totalCount: 42, completionPercent: 2, categories: [], items: [] },
      }), { status: 200, headers: { 'Content-Type': 'application/json' } })
    }
    return new Response(null, { status: 404 })
  }
  const api = dexApi(5, new AbortController().signal, fetcher)
  const dex = await fetchBehaviorDex(api)
  assert.equal(dex.totalCount, 42)
  assert.equal(calls[0].init.headers['X-Jinsang-Member'], '5')
  assert.equal(calls[0].init.headers['X-Jinsang-Request'], undefined)

  const quiz = await submitDexQuiz(api, 'F01', 1)
  assert.equal(quiz.correct, true)
  assert.equal(quiz.dex.unlockedCount, 1)
  assert.equal(calls[1].init.method, 'POST')
  assert.equal(calls[1].init.headers['X-Jinsang-Request'], '1')

  await assert.rejects(() => submitDexQuiz(api, 'Z99', 0), err => err.code === 'INVALID_DEX_REQUEST')
  await assert.rejects(() => submitDexQuiz(api, 'F01', 3), err => err.code === 'INVALID_DEX_REQUEST')
  await assert.rejects(() => submitDexQuiz(async () => ({}), 'F01', 0), /Malformed quiz response/)
  assert.match(dexMessage({ code: 'INVALID_DEX_REQUEST' }), /선택한 답/)
})
