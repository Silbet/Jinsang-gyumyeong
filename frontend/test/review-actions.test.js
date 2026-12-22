import test from 'node:test'
import assert from 'node:assert/strict'
import {
  draftTurns, maskAllOccurrences, maskSelection, overlapsMaskToken, undoBatchMask, undoMask, separateSpeech,
  overlapsPrevious, mergeNext, removeTurn, restoreTurn, reviewBody, reviewMetrics,
} from '../src/records/review.js'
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
  const examples = new Set()
  const names = new Set()
  for (const [i, type] of ['보상·특혜 압박', '폭언·모욕', '반복 요구·운영 방해', '수칙 위반·타인 방해'].entries()) {
    for (let n = 1; n <= 8; n++) {
      result.findings = [{ ...f, type, nicknameCode: 'v2:' + 'ABCD'[i] + '0' + n }]
      const card = nicknames(detail).get(0)
      assert.equal(card.code, 'ABCD'[i] + '0' + n)
      names.add(card.name)
      assert.ok(card.example.trim())
      examples.add(card.example)
    }
  }
  assert.equal(names.size, 32)
  assert.equal(examples.size, 32)
  for (const change of [{ evidenceIds: [2] }, { nicknameCode: 'v3:B05' }, { nicknameCode: 'v2:A01' },
    { nicknameCode: ['v2:B05'] }, { nicknameCode: 'N01' }, { level: 'MILD' }, { evidenceIds: [] }]) {
    result.findings = [{ ...f, ...change }]
    assert.equal(nicknames(detail).size, 0)
  }
  for (const change of [{ level: 'SEVERE' }, { type: '성희롱·성적 접촉' }, { type: '신체 위협·폭력' }]) {
    result.findings = [f, { ...other, ...change }]
    assert.equal(nicknames(detail).size, 0)
  }
  result.findings = [f]
  assert.equal(nicknames(detail).get(0).example, '욕설을 줄줄 쏟아 내')
  for (const status of ['NEEDS_INFO', 'FAILED']) {
    assert.equal(nicknames({ ...detail, status }).size, 0)
  }
  for (const employeeLevel of ['NONE', 'MILD', 'SEVERE']) {
    assert.equal(nicknames({ ...detail, result: { ...result, employeeLevel } }).size, 0)
  }
  assert.equal(nicknames({ ...detail, result: { ...result, customerLevel: 'SEVERE' } }).size, 0)
})

test('반복 개인정보 일괄 가리기와 되돌리기, 한도 보호 및 원문 미노출을 검증한다', () => {
  const history = new Map()
  const turns = draftTurns([
    { id: 1, speaker: 'A', redactedText: '홍길동님, 홍길동 고객님 맞으시죠?', origin: 'STT', maskMode: 'NONE', startMs: 0, endMs: 500 },
    { id: 2, speaker: 'B', redactedText: '네 홍길동입니다. 확인해 주세요.', origin: 'STT', maskMode: 'NONE', startMs: 600, endMs: 1200 },
    { id: 3, speaker: 'A', redactedText: '홍길동 메모 추가', origin: 'MANUAL', maskMode: 'NONE', startMs: null, endMs: null },
  ])
  assert.deepEqual(maskAllOccurrences(history, turns, '홍', ''), { ok: false, reason: 'SHORT' })
  assert.deepEqual(maskAllOccurrences(history, turns, '[가림]', ''), { ok: false, reason: 'ALREADY_MASKED' })

  const res = maskAllOccurrences(history, turns, '홍길동', '홍길동 고객 환불 문의')
  assert.equal(res.ok, true)
  assert.equal(res.affectedTurns, 3)
  assert.equal(res.turnHits, 4)
  assert.equal(res.contextHits, 1)
  assert.equal(res.totalHits, 5)
  assert.equal(turns[0].redactedText, '[가림]님, [가림] 고객님 맞으시죠?')
  assert.equal(turns[0].origin, 'CORRECTED')
  assert.equal(turns[0].maskMode, 'MANUAL')
  assert.equal(turns[2].origin, 'MANUAL')
  assert.equal(turns[2].maskMode, 'MANUAL')
  assert.equal(res.nextContext, '[가림] 고객 환불 문의')
  assert.doesNotMatch(JSON.stringify(reviewBody('A', 'B', res.nextContext, turns)), /홍길동/)

  const undone = undoBatchMask(history, turns, res.batch, res.nextContext)
  assert.equal(undone.restoredTurns, 3)
  assert.equal(undone.restoredContext, true)
  assert.equal(undone.nextContext, '홍길동 고객 환불 문의')
  assert.equal(turns[0].redactedText, '홍길동님, 홍길동 고객님 맞으시죠?')
  assert.equal(turns[0].origin, 'STT')
  assert.equal(turns[0].maskMode, 'NONE')
  assert.equal(history.size, 0)

  // 일괄 가리기 후 2,000자 초과 시 어느 발언도 변경하지 않는다
  const longTurns = draftTurns([
    { id: 10, speaker: 'A', redactedText: '가나'.repeat(1000), origin: 'STT', maskMode: 'NONE' },
    { id: 11, speaker: 'B', redactedText: '가나 확인', origin: 'STT', maskMode: 'NONE' },
  ])
  assert.deepEqual(maskAllOccurrences(new Map(), longTurns, '가나', ''), { ok: false, reason: 'TOO_LONG' })
  assert.equal(longTurns[1].redactedText, '가나 확인')

  // 이미 존재하는 [가림] 토큰 내부는 부분 일치 문구로 덮어쓰지 않는다
  const maskedTurns = draftTurns([
    { id: 20, speaker: 'A', redactedText: '[가림] 고객, 김가림님 확인', origin: 'CORRECTED', maskMode: 'MANUAL' },
    { id: 21, speaker: 'B', redactedText: '[가림]입니다.', origin: 'CORRECTED', maskMode: 'MANUAL' },
  ])
  const safeMask = maskAllOccurrences(new Map(), maskedTurns, '가림', '[가림] 메모의 김가림')
  assert.equal(safeMask.ok, true)
  assert.equal(safeMask.affectedTurns, 1)
  assert.equal(safeMask.turnHits, 1)
  assert.equal(safeMask.contextHits, 1)
  assert.equal(maskedTurns[0].redactedText, '[가림] 고객, 김[가림]님 확인')
  assert.equal(maskedTurns[1].redactedText, '[가림]입니다.')
  assert.equal(safeMask.nextContext, '[가림] 메모의 김[가림]')
  assert.equal(overlapsMaskToken('[가림] 김가림님', 1, 3), true)
  assert.equal(overlapsMaskToken('[가림] 김가림님', 6, 8), false)
})

test('실시간 글자 수·발언 수 카운터와 잡음 STT 발언 삭제·복원을 검증한다', () => {
  const turns = draftTurns([
    { id: 1, speaker: 'UNKNOWN', redactedText: '배경 잡음', origin: 'STT', maskMode: 'NONE', startMs: 0, endMs: 200 },
    { id: 2, speaker: 'A', redactedText: '안내드립니다.', origin: 'STT', maskMode: 'NONE', startMs: 300, endMs: 800 },
    { id: 3, speaker: 'B', redactedText: '알겠습니다.', origin: 'STT', maskMode: 'NONE', startMs: 900, endMs: 1400 },
  ])
  const m = reviewMetrics('상황', turns)
  assert.equal(m.turnCount, 3)
  assert.equal(m.contextChars, 2)
  assert.equal(m.totalChars, 2 + '배경 잡음'.length + '안내드립니다.'.length + '알겠습니다.'.length)
  assert.equal(m.nearLimit, false)
  assert.equal(m.overLimit, false)
  assert.equal(reviewMetrics('', [{ redactedText: '가'.repeat(1700) }]).nearLimit, true)

  const deleted = removeTurn(turns, 0)
  assert.ok(deleted)
  assert.equal(deleted.index, 0)
  assert.equal(turns.length, 2)
  assert.ok(reviewBody('A', 'A', '', turns))

  assert.equal(restoreTurn(turns, deleted), true)
  assert.equal(turns.length, 3)
  assert.equal(turns[0].sourceTurnId, 1)
  assert.equal(turns[0].redactedText, '배경 잡음')

  // 마지막 1개 발언은 삭제할 수 없다
  assert.ok(removeTurn(turns, 0))
  assert.ok(removeTurn(turns, 0))
  assert.equal(removeTurn(turns, 0), null)
  assert.equal(turns.length, 1)
})
