import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import {
  buildTallyRows, canOpenStep2, dailyApi, dailyMessage, fetchDailyCase, formatCaseDate,
  initialActiveStep, shortDatePill, speakerLabel, submitDailyVote, verdictClass, verdictTone, voteDeltaLabel,
} from '../src/records/daily.js'

test('formats daily case dates, speaker labels, and verdict tones', () => {
  assert.equal(formatCaseDate('2026-12-23', '2026-12-23'), '오늘 · 12월 23일')
  assert.equal(formatCaseDate('2026-12-22', '2026-12-23'), '어제 · 12월 22일')
  assert.equal(formatCaseDate('2026-12-20', '2026-12-23'), '12월 20일')
  assert.equal(shortDatePill('2026-12-23', '2026-12-23'), '오늘')
  assert.equal(shortDatePill('2026-12-22', '2026-12-23'), '어제')
  assert.equal(shortDatePill('2026-12-20', '2026-12-23'), '12.20')
  assert.equal(speakerLabel('EMPLOYEE'), '직원')
  assert.equal(speakerLabel('CUSTOMER'), '고객')
  assert.equal(verdictTone('CUSTOMER'), 'customer')
  assert.equal(verdictTone('EMPLOYEE'), 'employee')
  assert.equal(verdictTone('BOTH'), 'both')
  assert.equal(verdictTone('NEITHER'), 'neither')
  assert.equal(verdictTone('UNKNOWN'), '')
  assert.equal(verdictTone('toString'), '')
  assert.equal(verdictTone(null), '')
  assert.equal(verdictClass('tone', 'CUSTOMER'), 'tone-customer')
  assert.equal(verdictClass('seg', 'NEITHER'), 'seg-neither')
  assert.equal(verdictClass('tone', 'UNKNOWN'), '')
  assert.equal(verdictClass('seg', undefined), '')
})

test('derives active step, step-2 unlock guard, and sorted compact tally rows with deltas', () => {
  assert.equal(initialActiveStep({ myStage1Verdict: null, myStage2Verdict: null, extraContext: {} }), 1)
  assert.equal(initialActiveStep({ myStage1Verdict: 'CUSTOMER', myStage2Verdict: null, extraContext: {} }), 1)
  assert.equal(initialActiveStep({ myStage1Verdict: 'CUSTOMER', myStage2Verdict: 'BOTH', extraContext: {} }), 2)
  assert.equal(canOpenStep2({ myStage1Verdict: null, extraContext: {} }), false)
  assert.equal(canOpenStep2({ myStage1Verdict: 'CUSTOMER', extraContext: null }), false)
  assert.equal(canOpenStep2({ myStage1Verdict: 'CUSTOMER', extraContext: { summary: '반전' } }), true)

  const t1 = { totalVotes: 34, percents: { CUSTOMER: 47, EMPLOYEE: 18, BOTH: 23, NEITHER: 12 }, counts: { CUSTOMER: 16, EMPLOYEE: 6, BOTH: 8, NEITHER: 4 } }
  const t2 = { totalVotes: 30, percents: { CUSTOMER: 60, EMPLOYEE: 10, BOTH: 23, NEITHER: 7 }, counts: { CUSTOMER: 18, EMPLOYEE: 3, BOTH: 7, NEITHER: 2 } }

  const r1 = buildTallyRows(t1, 'CUSTOMER')
  assert.deepEqual(r1.map(r => r.code), ['CUSTOMER', 'BOTH', 'EMPLOYEE', 'NEITHER'])
  assert.equal(r1[0].isMine, true)
  assert.equal(r1[0].deltaText, '')

  const r2 = buildTallyRows(t2, 'BOTH', t1)
  assert.deepEqual(r2.map(r => r.code), ['CUSTOMER', 'BOTH', 'EMPLOYEE', 'NEITHER'])
  assert.equal(r2[0].deltaText, '+13%p')
  assert.equal(r2[1].isMine, true)
  assert.equal(r2[1].deltaText, '변동 없음')
  assert.equal(voteDeltaLabel(t1, t2, 'EMPLOYEE'), '-8%p')
})

test('dailyApi sends member header, same-origin mutation header, and propagates 401/409 errors', async () => {
  const calls = []
  const fetcher = async (url, init) => {
    calls.push({ url, init })
    if (url.endsWith('/today')) {
      return new Response(JSON.stringify({
        caseDate: '2026-12-23', caseCode: 'CASE-01', title: '가상 사건',
      }), { status: 200, headers: { 'Content-Type': 'application/json' } })
    }
    if (url.endsWith('/today/votes')) {
      return new Response(JSON.stringify({ code: 'STAGE_1_REQUIRED' }), {
        status: 409, headers: { 'Content-Type': 'application/json' },
      })
    }
    return new Response(null, { status: 404 })
  }
  const api = dailyApi(7, new AbortController().signal, fetcher)
  const view = await fetchDailyCase(api)
  assert.equal(view.caseCode, 'CASE-01')
  assert.equal(calls[0].url, '/api/v1/daily-cases/today')
  assert.equal(calls[0].init.headers['X-Jinsang-Member'], '7')
  assert.equal(calls[0].init.headers['X-Jinsang-Request'], undefined)
  assert.equal(calls[0].init.cache, 'no-store')

  await assert.rejects(
    () => submitDailyVote(api, { caseDate: '2026-12-23', caseCode: 'CASE-01', stage: 2, verdict: 'BOTH' }),
    err => err.status === 409 && err.code === 'STAGE_1_REQUIRED'
  )
  assert.equal(calls[1].init.method, 'POST')
  assert.equal(calls[1].init.headers['X-Jinsang-Request'], '1')
  assert.match(dailyMessage({ code: 'STAGE_1_REQUIRED' }), /1차 판정/)
  assert.match(dailyMessage({ code: 'ALREADY_VOTED' }), /이미/)
})

test('rejects invalid vote payloads client-side before sending requests', async () => {
  let called = false
  const api = () => { called = true }
  await assert.rejects(
    () => submitDailyVote(api, { caseDate: '2026-12-23', caseCode: 'CASE-01', stage: 3, verdict: 'BOTH' }),
    err => err.code === 'INVALID_CASE_REQUEST'
  )
  await assert.rejects(
    () => submitDailyVote(api, { caseDate: '2026-12-23', caseCode: 'CASE-01', stage: 1, verdict: 'BOGUS' }),
    err => err.code === 'INVALID_CASE_REQUEST'
  )
  assert.equal(called, false)

  await assert.rejects(
    () => submitDailyVote(async () => ({}), {
      caseDate: '2026-12-23', caseCode: 'CASE-01', stage: 1, verdict: 'EMPLOYEE',
    }),
    /Malformed daily case response/
  )
})

test('DailyCase.vue uses step verdict stamps and removes decorative sparkles and redundant severity chips', () => {
  const sfc = readFileSync(new URL('../src/records/DailyCase.vue', import.meta.url), 'utf8')
  assert.match(sfc, /class="aura-backdrop"/)
  assert.match(sfc, /class="verdict-stamp is-step1"/)
  assert.match(sfc, /class="verdict-stamp is-step2"/)
  assert.match(sfc, /:disabled="!step2Unlocked"/)
  assert.doesNotMatch(sfc, /\bSparkles\b/)
  assert.doesNotMatch(sfc, /\blevels\[/)
  assert.doesNotMatch(sfc, /match-pill/)
})
