import test from 'node:test'
import assert from 'node:assert/strict'
import {
  completeWorldcup, createTournament, currentPair, fetchWorldcup,
  pickMatchWinner, roundLabel, worldcupApi, worldcupMessage,
} from '../src/records/worldcup.js'

function sampleContenders() {
  return Array.from({ length: 16 }, (_, i) => ({
    code: `WC-CAFE-${String(i + 1).padStart(2, '0')}`,
    title: `상황 ${i + 1}`,
    quote: `대사 ${i + 1}`,
    context: `맥락 ${i + 1}`,
    behaviorType: '보상·특혜 압박',
    ruleId: 'P1',
    quickTip: `팁 ${i + 1}`,
  }))
}

test('runs full 16 -> 8 -> 4 -> final 15-match tournament deterministically', () => {
  const contenders = sampleContenders()
  let state = createTournament(contenders, () => 0.999)
  assert.equal(roundLabel(16), '16강')
  assert.equal(roundLabel(2), '결승전')

  for (let i = 0; i < 15; i++) {
    const pair = currentPair(state)
    assert.ok(pair?.left && pair?.right)
    state = pickMatchWinner(state, 'left')
  }
  assert.equal(state.matches.length, 15)
  assert.ok(state.winner && state.runnerUp)
  assert.notEqual(state.winner.code, state.runnerUp.code)
  assert.equal(currentPair(state), null)
})

test('worldcupApi fetches weekly season, submits 15 matches with same-origin header, and rejects bad payloads', async () => {
  const contenders = sampleContenders()
  const calls = []
  const fetcher = async (url, init) => {
    calls.push({ url, init })
    return new Response(JSON.stringify({
      seasonWeek: '2026-W52', currentWeek: '2026-W52',
      weekLabel: '2026년 52주차', weekRangeLabel: '12.21(월) ~ 12.27(일)',
      availableWeeks: [], seasonCode: 'SEASON-CAFE', workplace: 'CAFE', workplaceLabel: '카페 시즌',
      title: '카페 월드컵', description: '설명', contenders,
      myResult: init?.method === 'POST' ? { winnerCode: contenders[0].code, runnerUpCode: contenders[8].code } : null,
      stats: { totalParticipants: init?.method === 'POST' ? 1 : 0, ranking: [] },
      disclaimer: '가상',
    }), { status: 200, headers: { 'Content-Type': 'application/json' } })
  }

  const api = worldcupApi(7, new AbortController().signal, fetcher)
  const view = await fetchWorldcup(api, '2026-W52')
  assert.equal(view.seasonWeek, '2026-W52')
  assert.equal(calls[0].url, '/api/v1/worldcup/current?week=2026-W52')
  assert.equal(calls[0].init.headers['X-Jinsang-Request'], undefined)

  let state = createTournament(contenders, () => 0.999)
  for (let i = 0; i < 15; i++) state = pickMatchWinner(state, 'left')

  const done = await completeWorldcup(api, {
    seasonWeek: view.seasonWeek,
    seasonCode: view.seasonCode,
    winnerCode: state.winner.code,
    runnerUpCode: state.runnerUp.code,
    matches: state.matches,
  })
  assert.equal(done.stats.totalParticipants, 1)
  assert.equal(calls[1].init.headers['X-Jinsang-Request'], '1')

  await assert.rejects(
    () => completeWorldcup(api, {
      seasonWeek: view.seasonWeek, seasonCode: view.seasonCode,
      winnerCode: state.winner.code, runnerUpCode: state.runnerUp.code,
      matches: state.matches.slice(0, 5),
    }),
    err => err.code === 'INVALID_WORLDCUP_REQUEST',
  )
  assert.match(worldcupMessage({ code: 'ALREADY_COMPLETED' }), /이미 저장됐어요/)
})
