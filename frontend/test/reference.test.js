import test from 'node:test'
import assert from 'node:assert/strict'
import { referenceScore } from '../src/records/reference.js'

test('정상 환불, 역할 반전, 중첩 및 정보 부족을 구분한다', () => {
  const script = '[00.00–01.00초] 손님: 환불되나요?\n[01.00–02.00초] 직원: 네.'
  const turns = [{ redactedText: '환불 되나요', speaker: 'A', startMs: 0, endMs: 1000 },
    { redactedText: '네', speaker: 'B', startMs: 1000, endMs: 2000 }]
  const score = referenceScore(script, turns)
  assert.equal(score.cerPercent, 0)
  assert.equal(score.employeeB, 2)
  assert.equal(score.employeeA, 0)
  turns[0].endMs = 1900
  turns[1].redactedText = '예'
  const overlap = referenceScore(script, turns)
  assert.equal(overlap.aligned, 1)
  assert.equal(overlap.errors, 1)
  assert.equal(referenceScore('', turns), null)
  assert.doesNotMatch(JSON.stringify(score), /환불/)
})
