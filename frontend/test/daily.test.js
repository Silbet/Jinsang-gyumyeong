import test from 'node:test'
import assert from 'node:assert/strict'
import {
  dailyApi, dailyMessage, fetchDailyCase, formatCaseDate, shortDatePill, speakerLabel, submitDailyVote,
} from '../src/records/daily.js'

test('formats daily case dates and speaker labels in Korean', () => {
  assert.equal(formatCaseDate('2026-12-23', '2026-12-23'), '오늘 · 12월 23일')
  assert.equal(formatCaseDate('2026-12-22', '2026-12-23'), '어제 · 12월 22일')
  assert.equal(formatCaseDate('2026-12-20', '2026-12-23'), '12월 20일')
  assert.equal(shortDatePill('2026-12-23', '2026-12-23'), '오늘')
  assert.equal(shortDatePill('2026-12-22', '2026-12-23'), '어제')
  assert.equal(shortDatePill('2026-12-20', '2026-12-23'), '12.20')
  assert.equal(speakerLabel('EMPLOYEE'), '직원')
  assert.equal(speakerLabel('CUSTOMER'), '고객')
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
