import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import {
  WORKPLACE_FILTERS, buildDisplayMessages, customerProfile, difficultyMeta, engineLabel, evaluateSimulator,
  fetchScenarios, filterScenarios, moodBadge, outcomeBadge, sendSimulatorTurn, simulatorApi,
  simulatorMessage, tensionTone,
} from '../src/records/simulator.js'

test('filters scenarios by workplace and difficulty and maps status badges', () => {
  const list = [
    { code: 'SIM-CAFE-01', workplace: 'CAFE', difficulty: 'EASY' },
    { code: 'SIM-CAFE-02', workplace: 'CAFE', difficulty: 'HARD' },
    { code: 'SIM-REST-01', workplace: 'RESTAURANT', difficulty: 'NORMAL' },
  ]
  assert.equal(filterScenarios(list, 'ALL', 'ALL').length, 3)
  assert.equal(filterScenarios(list, 'CAFE', 'ALL').length, 2)
  assert.deepEqual(filterScenarios(list, 'CAFE', 'HARD').map(s => s.code), ['SIM-CAFE-02'])
  assert.equal(engineLabel('AI_LIGHT'), '경량 AI 손님 역할극')
  assert.equal(moodBadge('ESCALATED').tone, 'danger')
  assert.equal(outcomeBadge('RESOLVED').tone, 'calm')
  assert.equal(tensionTone(20), 'calm')
  assert.equal(tensionTone(80), 'danger')

  const normalProfile = customerProfile({ personaCode: 'A01', personaName: '나만예외 대왕', safetyScenario: false })
  assert.equal(normalProfile.name, '나만예외 대왕')
  assert.equal(normalProfile.isSafety, false)
  assert.ok(normalProfile.art?.sheet)
  assert.ok(normalProfile.art?.box)

  const safetyProfile = customerProfile({ personaCode: 'D05', personaName: '무단 촬영 압박 손님', safetyScenario: true })
  assert.equal(safetyProfile.name, '무단 촬영 압박 손님')
  assert.equal(safetyProfile.isSafety, true)
  assert.equal(safetyProfile.art, null)

  assert.equal(difficultyMeta('EASY').label, '입문')
  assert.match(difficultyMeta('HARD').hint, /강성/)
  assert.equal(WORKPLACE_FILTERS.length, 9)
  assert.deepEqual(
    filterScenarios([
      { code: 'SIM-HOSPITAL-01', workplace: 'HOSPITAL', difficulty: 'EASY' },
      { code: 'SIM-HOTEL-02', workplace: 'HOTEL', difficulty: 'HARD' },
    ], 'HOTEL', 'HARD').map(s => s.code),
    ['SIM-HOTEL-02'],
  )
})

test('simulatorApi fetches scenarios, sends turns, evaluates, and validates client payloads', async () => {
  const calls = []
  const fetcher = async (url, init) => {
    calls.push({ url, init })
    if (url === '/api/v1/simulator/scenarios') {
      return new Response(JSON.stringify({
        engine: 'AI_LIGHT', workplaces: [], difficulties: [],
        scenarios: [{ code: 'SIM-CAFE-01', title: '라떼 환불' }], disclaimer: '가상 연습',
      }), { status: 200, headers: { 'Content-Type': 'application/json' } })
    }
    if (url === '/api/v1/simulator/turn') {
      return new Response(JSON.stringify({
        scenarioCode: 'SIM-CAFE-01', engine: 'AI_LIGHT', turnNumber: 1, maxTurns: 4,
        nextTension: 32, tensionDelta: -23, customerMood: 'CALMED',
        customerReply: '그럼 샷만 추가해 주세요.', turnCoaching: '잘 대응했어요.',
        suggestedReplies: ['바로 넣어드릴게요.', '잠시만요.', '확인할게요.'], finished: false,
      }), { status: 200, headers: { 'Content-Type': 'application/json' } })
    }
    if (url === '/api/v1/simulator/evaluate') {
      return new Response(JSON.stringify({
        scenarioCode: 'SIM-CAFE-01', engine: 'AI_LIGHT', score: 90, grade: 'S', outcome: 'RESOLVED',
        summary: '차분히 정리했어요.', goodExpressions: ['대안 제시'],
        improvements: [{ original: '안 돼요', issue: '이유 보강', betterPhrase: '기준상 환불은 안 돼요.' }],
        keyTakeaway: '기준+대안', ruleIds: ['P1'], disclaimer: '참고용',
      }), { status: 200, headers: { 'Content-Type': 'application/json' } })
    }
    return new Response(null, { status: 404 })
  }

  const api = simulatorApi(12, new AbortController().signal, fetcher)
  const catalog = await fetchScenarios(api)
  assert.equal(catalog.scenarios.length, 1)
  assert.equal(calls[0].init.headers['X-Jinsang-Request'], undefined)

  const turn = await sendSimulatorTurn(api, {
    scenarioCode: 'SIM-CAFE-01',
    history: [{ speaker: 'CUSTOMER', text: '환불해 줘요' }],
    userMessage: '죄송한데 환불은 어렵고 샷 추가는 해드릴게요.',
    currentTension: 58,
    confirmed: true,
    customInput: true,
  })
  assert.equal(turn.nextTension, 32)
  assert.equal(calls[1].init.headers['X-Jinsang-Request'], '1')
  assert.equal(JSON.parse(calls[1].init.body).customInput, true)

  const evalRes = await evaluateSimulator(api, {
    scenarioCode: 'SIM-CAFE-01',
    history: [
      { speaker: 'CUSTOMER', text: '환불해 줘요' },
      { speaker: 'EMPLOYEE', text: '죄송한데 환불은 어렵고 샷 추가는 해드릴게요.' },
    ],
    finalTension: 32,
    confirmed: true,
  })
  assert.equal(evalRes.grade, 'S')

  await assert.rejects(
    () => sendSimulatorTurn(api, { scenarioCode: 'SIM-CAFE-01', history: [], userMessage: '아', currentTension: 55, confirmed: true }),
    err => err.code === 'INVALID_SIMULATOR_INPUT',
  )
  await assert.rejects(
    () => evaluateSimulator(api, { scenarioCode: 'SIM-CAFE-01', history: [{ speaker: 'CUSTOMER', text: 'hi' }], finalTension: 55, confirmed: true }),
    err => err.code === 'INVALID_SIMULATOR_INPUT',
  )
  assert.match(simulatorMessage({ code: 'DAILY_LIMIT_REACHED' }), /오늘 이용 가능한 AI 횟수/)
})

test('buildDisplayMessages appends optimistic employee reply before customer typing indicator', () => {
  const initial = [{ speaker: 'CUSTOMER', text: '전액 환불해 주세요.' }]
  assert.deepEqual(buildDisplayMessages(initial, ''), initial)
  assert.deepEqual(buildDisplayMessages(initial, '   '), initial)

  const pending = buildDisplayMessages(initial, '  아 죄송합니다. 해결해드리겠습니다  ')
  assert.equal(pending.length, 2)
  assert.equal(initial.length, 1)
  assert.deepEqual(pending[1], {
    speaker: 'EMPLOYEE',
    text: '아 죄송합니다. 해결해드리겠습니다',
    pending: true,
  })

  const sfc = readFileSync(new URL('../src/records/SimulatorGame.vue', import.meta.url), 'utf8')
  const displayIdx = sfc.indexOf('v-for="(msg, idx) in displayMessages"')
  const typingIdx = sfc.indexOf('답변을 생각하고 있어요')
  assert.ok(displayIdx > 0 && typingIdx > displayIdx, 'optimistic reply list must render above typing indicator')
  assert.doesNotMatch(sfc, /sc-diff-hint|sc-turns|sc-opening|difficultyMeta/)
})
