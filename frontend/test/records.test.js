import test from 'node:test'
import assert from 'node:assert/strict'
import { message, recordApi, uploadRecording } from '../src/records/api.js'
import {
  acceptCaptureStream, captureFrom, clock, formatBytes, limit, makeRecorder, maxUploadBytes, watchCaptureVisibility,
} from '../src/records/capture.js'
import { createManualTurn, draftTurns, mergeNext, redact, reviewBody, splitAt } from '../src/records/review.js'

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

test('파일 크기 표시와 보완 발언(MANUAL) 및 상세 turnId 매핑을 검증한다', async () => {
  assert.equal(maxUploadBytes, 25 * 1024 * 1024)
  assert.equal(formatBytes(-1), '0 B')
  assert.equal(formatBytes(Number.NaN), '0 B')
  assert.equal(formatBytes(512), '512 B')
  assert.equal(formatBytes(1536), '1.5 KB')
  assert.equal(formatBytes(2.5 * 1024 * 1024), '2.5 MB')

  const turns = draftTurns([
    { turnId: 10, speaker: 'A', redactedText: '먼저 규정을 안내했어요.', origin: 'STT', maskMode: 'NONE', startMs: 0, endMs: 800 },
    { turnId: 11, speaker: 'B', redactedText: '알겠습니다.', origin: 'STT', maskMode: 'NONE', startMs: 900, endMs: 1400 },
  ])
  assert.equal(turns[0].id, 10)
  const manual = createManualTurn('A')
  manual.redactedText = '이름은 홍길동으로 안내했습니다.'
  assert.equal(redact(manual, 4, 7), true)
  assert.equal(manual.origin, 'MANUAL')
  assert.equal(manual.startMs, null)
  assert.equal(manual.endMs, null)
  turns.push(manual)

  // MANUAL 발언 분할·병합 시 origin=MANUAL 및 null 시각 유지
  assert.equal(splitAt(turns, 2, 10), true)
  assert.equal(turns[2].origin, 'MANUAL')
  assert.equal(turns[3].origin, 'MANUAL')
  assert.equal(turns[3].startMs, null)
  assert.equal(mergeNext(turns, 2), true)
  assert.equal(turns[2].origin, 'MANUAL')
  assert.equal(turns[2].startMs, null)

  // STT + MANUAL 병합 시 CORRECTED 및 null 시각
  const mixed = [
    { id: '1', speaker: 'A', redactedText: '앞부분', origin: 'STT', maskMode: 'NONE', startMs: 0, endMs: 400, confidence: 0.9 },
    { id: '2', speaker: 'A', redactedText: '추가부분', origin: 'MANUAL', maskMode: 'NONE', startMs: null, endMs: null, confidence: null },
  ]
  assert.equal(mergeNext(mixed, 0), true)
  assert.equal(mixed[0].origin, 'CORRECTED')
  assert.equal(mixed[0].startMs, null)
  assert.equal(mixed[0].endMs, null)

  const body = reviewBody('A', 'A', '관찰한 사실만 기록', turns)
  assert.equal(body.turns[2].redactedText, '이름은 [가림]으로 안내했습니다.')
  assert.equal(body.turns[2].origin, 'MANUAL')
  assert.equal(body.turns[2].maskMode, 'MANUAL')
  assert.equal(message({ code: 'SUPPLEMENT_LIMIT_REACHED' }), '보완 재분석 가능 횟수(2회)를 모두 사용했어요.')
  assert.equal(message({ code: 'SUPPLEMENT_NOT_ALLOWED' }), '판단 유보 상태에서만 보완할 수 있어요.')
  assert.equal(message({ code: 'INVALID_RECORD_ID' }), '올바른 기록 번호가 아니에요.')
  assert.equal(message({ code: 'INVALID_CURSOR' }), '목록 위치가 올바르지 않아요. 다시 불러와 주세요.')

  const requests = []
  const api = recordApi(9, new AbortController().signal, async (path, req) => {
    requests.push({ path, req })
    return Response.json({ recordId: 42, versionNo: 2, maskState: 'REVIEWED' }, { status: 201 })
  })
  const res = await api('/42/supplements', { method: 'POST', body })
  assert.equal(res.versionNo, 2)
  assert.equal(requests[0].path, '/api/v1/records/42/supplements')
  assert.equal(requests[0].req.headers['X-Jinsang-Request'], '1')
  assert.equal(requests[0].req.headers['X-Jinsang-Member'], '9')
})
