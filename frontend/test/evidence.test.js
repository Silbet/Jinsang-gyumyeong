import test from 'node:test'
import assert from 'node:assert/strict'
import { evidenceTurns, stopAtEnd, copyExample } from '../src/records/evidence.js'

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
