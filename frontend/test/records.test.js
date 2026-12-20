import test from 'node:test'
import assert from 'node:assert/strict'
import { recordApi, uploadRecording } from '../src/records/api.js'
import { captureFrom, clock, limit, makeRecorder, acceptCaptureStream, watchCaptureVisibility } from '../src/records/capture.js'
import { draftTurns, redact, splitAt, mergeNext, reviewBody } from '../src/records/review.js'

test('동의가 없으면 요청하지 않고 재시도는 같은 키와 원본만 보낸다', async () => {
  const calls = []
  const api = recordApi(3, new AbortController().signal, async (path, request) => {
    calls.push({ path, request })
    return Response.json({ recordId: 7, status: 'STORED' }, { status: calls.length === 1 ? 201 : 200 })
  })
  const draft = captureFrom([new Blob(['a']), new Blob(['b'])], 'audio/mp4; codecs=mp4a.40.2', new Date().toISOString())
  for (const invalid of [false, 'true', 1, null]) assert.throws(() => uploadRecording(api, draft, invalid))
  assert.equal(calls.length, 0)
  for (let i = 0; i < 2; i++) {
    await uploadRecording(api, draft, true)
    const { path, request } = calls[i]
    assert.equal(path, '/api/v1/records')
    assert.equal(request.headers['X-Jinsang-Member'], '3')
    assert.equal(request.headers['Idempotency-Key'], draft.key)
    assert.equal(request.body.get('sttConsent'), 'true')
    assert.equal(request.body.get('recordedAt'), draft.recordedAt)
    assert.equal(request.body.get('audio').name, 'recording.m4a')
    assert.equal(await request.body.get('audio').text(), 'ab')
    assert.deepEqual([...request.body.keys()], ['audio', 'recordedAt', 'sttConsent'])
  }
})

test('응답 오류 및 잘못된 접수 ID는 전송 성공으로 처리하지 않는다', async () => {
  const draft = captureFrom([new Blob(['a'])], 'audio/webm', new Date().toISOString())
  for (const response of [Response.json({ recordId: 0, status: 'STORED' }),
    Response.json({ code: 'AUTH_REQUIRED' }, { status: 401 }), Response.json({ recordId: 1, status: 'bad' })]) {
    const api = recordApi(3, new AbortController().signal, async () => response)
    await assert.rejects(uploadRecording(api, draft, true))
  }
})

test('녹음 기기 호환, 권한 취소 및 화면 이탈', () => {
  class Recorder {
    static isTypeSupported(type) { return type === 'audio/mp4' }
    constructor(media, options) { this.mime = options.mimeType }
  }
  assert.equal(makeRecorder({}, Recorder).mime, 'audio/mp4')
  assert.equal(clock(limit + 300), '10:00')
  assert.equal(clock(61000), '01:01')
  let stopped = false
  assert.equal(acceptCaptureStream({ getTracks: () => [{ stop() { stopped = true } }] }, false), false)
  assert.equal(stopped, true)
  const doc = new EventTarget(), page = new EventTarget()
  let events = 0
  const cleanup = watchCaptureVisibility(doc, page, () => events++)
  doc.hidden = true
  doc.dispatchEvent(new Event('visibilitychange'))
  page.dispatchEvent(new Event('pagehide'))
  cleanup()
  page.dispatchEvent(new Event('pagehide'))
  assert.equal(events, 2)
})

test('두 화자와 본인 확인, 수동 가림, 분할 및 병합 후 검토본만 전송', () => {
  const turns = draftTurns([{ id: 1, speaker: 'A', redactedText: '예시 직원입니다', startMs: 1, endMs: 4 },
    { id: 2, speaker: 'UNKNOWN', redactedText: '문의합니다', origin: 'STT', maskMode: 'NONE' }])
  assert.equal(reviewBody('A', 'A', '', turns), null)
  turns[1].speaker = 'B'
  assert.equal(reviewBody('A', '', '', turns), null)
  assert.equal(redact(turns[0], 0, 2), true)
  assert.equal(splitAt(turns, 0, 5), true)
  assert.equal(mergeNext(turns, 1), false)
  assert.equal(mergeNext(turns, 0), true)
  const body = reviewBody('A', 'B', ' 상황 ', turns)
  assert.equal(body.turns[0].redactedText, '[가림] 직원입니다')
  assert.equal(body.turns[0].maskMode, 'MANUAL')
  assert.equal(body.turns[0].startMs, null)
  assert.equal(body.contextRedacted, '상황')
  assert.ok(!JSON.stringify(body).includes('예시'))
  assert.ok(!('id' in body.turns[0]))
})
