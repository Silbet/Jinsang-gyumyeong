import test from 'node:test'
import assert from 'node:assert/strict'
import {
  buildTranscriptHighlights, copyExample, evidenceTurns, isPlayableTurn, resolveFindingEvidence, splitQuote, stopAtEnd,
} from '../src/records/evidence.js'

test('본인 결과의 시간 있는 근거만 대본 순서대로 한 번씩 표시한다', () => {
  const turn = { origin: 'STT', startMs: 0, endMs: 1200 }
  const detail = { hasAudio: true, status: 'COMPLETED',
    result: { findings: [{ evidenceIds: [2, 1, 2, 3, 4, 5, 99] }] },
    transcript: { turns: [{ ...turn, turnId: 1 }, { ...turn, turnId: 2, origin: 'CORRECTED' },
      { ...turn, turnId: 3, origin: 'MANUAL' }, { ...turn, turnId: 4, startMs: null },
      { ...turn, turnId: 5, endMs: 0 }, { ...turn, turnId: 6 }] } }
  assert.deepEqual(evidenceTurns(detail).map(t => t.turnId), [1, 2])
  assert.deepEqual(evidenceTurns({ ...detail, hasAudio: false }), [])
  assert.deepEqual(evidenceTurns({ ...detail, status: 'NEEDS_INFO' }), [])
})

test('구간 끝에서 일시정지하고 이전 구간의 종료 처리가 다음 재생에 남지 않는다', () => {
  const audio = new EventTarget()
  let stops = 0
  audio.pause = () => { stops++; audio.dispatchEvent(new Event('pause')) }
  const old = new AbortController()
  stopAtEnd(audio, 1000, old.signal)
  old.abort()
  stopAtEnd(audio, 2000, new AbortController().signal)
  audio.currentTime = 1.5
  audio.dispatchEvent(new Event('timeupdate'))
  assert.equal(stops, 0)
  audio.currentTime = 2
  audio.dispatchEvent(new Event('timeupdate'))
  audio.dispatchEvent(new Event('timeupdate'))
  assert.equal(stops, 1)
})

test('대응 예시만 복사하고 권한 거부와 미지원은 실패로 표시한다', async () => {
  const written = []
  assert.equal(await copyExample('예시', { writeText: text => written.push(text) }), true)
  assert.deepEqual(written, ['예시'])
  assert.equal(await copyExample('예시', { writeText: async () => { throw Error() } }), false)
  assert.equal(await copyExample('예시', undefined), false)
})

test('부분 인용은 원문에 정확히 한 번만 일치할 때만 분리하고 모호하거나 불일치하면 전문으로 폴백한다', () => {
  assert.deepEqual(
    splitQuote('저 단골인데요. 그냥 천 원만 빼달라니까요.', '그냥 천 원만 빼달라니까요.'),
    { before: '저 단골인데요. ', match: '그냥 천 원만 빼달라니까요.', after: '' },
  )
  assert.deepEqual(
    splitQuote('할인해 주세요. 할인해 주세요.', '할인해 주세요.'),
    { before: '할인해 주세요. 할인해 주세요.', match: '', after: '' },
  )
  assert.deepEqual(
    splitQuote('저 단골인데요.', '없는 문구'),
    { before: '저 단골인데요.', match: '', after: '' },
  )
})

test('핵심·추가·맥락 근거를 시간순으로 정리하고 NONE은 대본 하이라이트에서 제외한다', () => {
  const turns = [
    { turnId: 3, speaker: 'B', redactedText: '할인 좀 해주세요.', origin: 'STT', startMs: 1000, endMs: 2000 },
    { turnId: 4, speaker: 'A', redactedText: '죄송하지만 할인은 어렵습니다.', origin: 'STT', startMs: 2000, endMs: 3500 },
    { turnId: 5, speaker: 'B', redactedText: '에이, 조금만 해주세요.', origin: 'STT', startMs: 3500, endMs: 5000 },
    { turnId: 6, speaker: 'A', redactedText: '정가로 판매하고 있습니다.', origin: 'STT', startMs: 5000, endMs: 6500 },
    { turnId: 7, speaker: 'B', redactedText: '저 단골인데요. 그냥 천 원만 빼달라니까요.', origin: 'STT', startMs: 6500, endMs: 8500 },
  ]
  const customerFinding = {
    role: 'CUSTOMER',
    level: 'CAUTION',
    evidenceIds: [3, 5, 7],
    primaryEvidence: [{ turnId: 7, quote: '그냥 천 원만 빼달라니까요.' }],
    contextEvidenceIds: [4, 6],
  }
  const employeeNormal = {
    role: 'EMPLOYEE',
    level: 'NONE',
    evidenceIds: [4, 6],
    primaryEvidence: [],
    contextEvidenceIds: [],
  }

  const resolved = resolveFindingEvidence(customerFinding, turns)
  assert.equal(resolved.hasExplicitPrimary, true)
  assert.equal(resolved.lead.turn.turnId, 7)
  assert.equal(resolved.lead.quote, '그냥 천 원만 빼달라니까요.')
  assert.equal(resolved.extraCount, 4)
  assert.deepEqual(
    resolved.flow.map(item => [item.turn.turnId, item.kind]),
    [[3, 'direct'], [4, 'context'], [5, 'direct'], [6, 'context'], [7, 'primary']],
  )

  const highlights = buildTranscriptHighlights([employeeNormal, customerFinding])
  assert.equal(highlights.get(7)?.kind, 'primary')
  assert.equal(highlights.get(7)?.quote, '그냥 천 원만 빼달라니까요.')
  assert.equal(highlights.get(3)?.kind, 'direct')
  assert.equal(highlights.get(4)?.kind, 'context')

  const onlyNormal = buildTranscriptHighlights([employeeNormal])
  assert.equal(onlyNormal.size, 0)
  assert.equal(isPlayableTurn(turns[0], true), true)
  assert.equal(isPlayableTurn(turns[0], false), false)
})
