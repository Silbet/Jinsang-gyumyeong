import test from 'node:test'
import assert from 'node:assert/strict'
import { draftTurns, maskSelection, undoMask, separateSpeech, overlapsPrevious, mergeNext,
  reviewBody } from '../src/records/review.js'
import { nicknames } from '../src/records/nicknames.js'

const sample = () => draftTurns([{ id: 1, speaker: 'A', redactedText: '앞 중간 뒤', origin: 'STT',
  maskMode: 'NONE', startMs: 200, endMs: 900 }])

test('가리기 두 번을 역순 복원하며 원문 이력은 내보내지 않는다', () => {
  const history = new Map(), turns = sample(), t = turns[0]
  assert.equal(maskSelection(history, t, 1, 1), false)
  assert.ok(maskSelection(history, t, 0, 1))
  assert.ok(maskSelection(history, t, 5, 7))
  turns.push({ ...t, id: 2, speaker: 'B' })
  assert.doesNotMatch(JSON.stringify(reviewBody('A', 'B', '', turns)), /앞|중간/)
  assert.ok(undoMask(history, t))
  assert.equal(t.redactedText, '[가림] 중간 뒤')
  assert.ok(undoMask(history, t))
  assert.deepEqual(t, sample()[0])
  assert.equal(history.size, 0)
  maskSelection(history, t, 0, 1)
  t.redactedText = '다른 문장'
  assert.equal(undoMask(history, t), false)
})

test('같은 시간의 발언을 분리하고 화자 확인 후에만 합친다', () => {
  const turns = sample()
  assert.equal(separateSpeech(turns, 0, 0, 6), false)
  assert.ok(separateSpeech(turns, 0, 2, 4))
  assert.equal(turns[1].redactedText, '중간')
  assert.equal(turns[1].sourceTurnId, 1)
  assert.equal(turns[1].speaker, 'B')
  assert.ok(overlapsPrevious(turns, 1))
  assert.equal(mergeNext(turns, 0), false)
  turns[1].startMs = 900
  assert.equal(overlapsPrevious(turns, 1), false)
  turns[1].speaker = 'A'
  assert.ok(mergeNext(turns, 0))
  assert.equal(turns.length, 1)
})

test('도감 32종, 양측 대표 1개, 버전·화자·안전 조건', () => {
  const f = { role: 'EMPLOYEE', level: 'CAUTION', type: '폭언·모욕', evidenceIds: [1], nicknameCode: 'v2:B05' }
  const other = { ...f, role: 'CUSTOMER', evidenceIds: [2] }
  const result = { employeeLevel: 'CAUTION', customerLevel: 'CAUTION', findings: [f, f, other] }
  const detail = { status: 'COMPLETED', result, transcript: { employeeSpeaker: 'A',
    turns: [{ turnId: 1, speaker: 'A', redactedText: '가' }, { turnId: 2, speaker: 'B', redactedText: '나' }] } }
  assert.equal(nicknames(detail).size, 2)
  assert.equal(nicknames(detail).get(0).name, '막말 수도꼭지')
  const names = new Set()
  for (const [i, type] of ['보상·특혜 압박', '폭언·모욕', '반복 요구·운영 방해', '수칙 위반·타인 방해'].entries()) {
    for (let n = 1; n <= 8; n++) {
      result.findings = [{ ...f, type, nicknameCode: 'v2:' + 'ABCD'[i] + '0' + n }]
      names.add(nicknames(detail).get(0).name)
    }
  }
  assert.equal(names.size, 32)
  for (const change of [{ evidenceIds: [2] }, { nicknameCode: 'v3:B05' }, { nicknameCode: 'v2:A01' },
    { level: 'MILD' }, { evidenceIds: [] }]) {
    result.findings = [{ ...f, ...change }]
    assert.equal(nicknames(detail).size, 0)
  }
  for (const change of [{ level: 'SEVERE' }, { type: '성희롱·성적 접촉' }, { type: '신체 위협·폭력' }]) {
    result.findings = [f, { ...other, ...change }]
    assert.equal(nicknames(detail).size, 0)
  }
  result.findings = [f]
  assert.equal(nicknames({ ...detail, status: 'NEEDS_INFO' }).size, 0)
})
