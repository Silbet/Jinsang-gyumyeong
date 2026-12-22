import test from 'node:test'
import assert from 'node:assert/strict'
import { captureFrom, clock, finalizeCapture, importAudio, singleOggAudio } from '../src/records/capture.js'
import { evidenceWarning, reviewBody, maskSelection, separateSpeech, splitAt } from '../src/records/review.js'
import { message, recordApi } from '../src/records/api.js'
import { measurement } from '../src/records/measurement.js'
import { nicknames } from '../src/records/nicknames.js'
import { authMessage } from '../src/auth.js'

test('10분 이후 발언과 모바일 기기의 실제 녹음 형식을 보존한다', async () => {
  assert.equal(clock(745000), '12:25')
  assert.equal(importAudio(new File(['sample'], 'sample.mp4', { type: 'video/mp4' })).audio.type, 'audio/mp4')
  const mp4 = new Blob(['0000ftypisom'])
  assert.equal(captureFrom([mp4], 'audio/x-m4a').extension, 'm4a')
  for (const mime of ['', 'audio/aac']) {
    const file = await finalizeCapture([mp4], mime)
    assert.equal(file.audio.type, 'audio/mp4')
    assert.deepEqual(await file.audio.bytes(), await mp4.bytes())
  }
  const adts = new Blob([new Uint8Array([255, 241, 80, 0, 2, 0, 0])])
  assert.equal((await finalizeCapture([adts], '')).extension, 'aac')
  await assert.rejects(finalizeCapture([], 'audio/mp4'))
})

test('Ogg 대체 검사에서 별도 영상 스트림과 잘린 페이지를 차단한다', async () => {
  const header = new Uint8Array(28)
  header.set([79, 103, 103, 83, 0, 2])
  header[26] = 1
  header[27] = 8
  const first = new Blob([header, 'OpusHead'])
  assert.equal(await singleOggAudio(first), true)
  assert.equal(await singleOggAudio(first.slice(0, -1)), false)
  header[14] = 2
  assert.equal(await singleOggAudio(new Blob([first, header, 'video123'])), false)
})

test('단건 가림은 토큰과 길이를 보호하고 화자 분리는 순서와 공백을 유지한다', () => {
  const history = new Map()
  const turn = { id: 1, speaker: 'A', redactedText: '[가림] 내용' }
  assert.equal(maskSelection(history, turn, 1, 2), false)
  assert.equal(splitAt([turn], 0, 2), false)
  turn.redactedText = '가'.repeat(2000)
  assert.equal(maskSelection(history, turn, 0, 1), false)
  assert.equal(history.size, 0)
  const turns = [{ ...turn, redactedText: '앞 가운데 끝' }]
  assert.equal(separateSpeech(turns, 0, 0, 1), true)
  assert.deepEqual(turns.map(t => t.redactedText), ['앞', '가운데 끝'])
  assert.equal(turns[0].speaker, 'B')
  const middle = [{ ...turn, redactedText: '앞 가운데 끝' }]
  separateSpeech(middle, 0, 2, 5)
  assert.equal(middle[0].redactedText, '앞 끝')
})

test('신규 분류와 기존 별명을 연결하고 위험 상황은 양측에서 생략한다', () => {
  for (const code of ['A06', 'A07', 'D05']) {
    const f = { role: 'EMPLOYEE', level: 'CAUTION', evidenceIds: [1], nicknameCode: 'v2:' + code,
      type: code === 'D05' ? '사생활 침해' : '비신체적 강요·보복 압박' }
    const detail = { status: 'COMPLETED', result: { findings: [f], employeeLevel: 'CAUTION', customerLevel: 'CAUTION' },
      transcript: { employeeSpeaker: 'A', turns: [{ turnId: 1, speaker: 'A', redactedText: '예시' }] } }
    assert.equal(nicknames(detail).get(0).code, code)
    f.nicknameCode = 'v2:A01'
    assert.equal(nicknames(detail).size, 0)
    f.nicknameCode = 'v2:' + code
    detail.result.findings.push({ role: 'CUSTOMER', type: '신체 위협·폭력·기물 파손', level: 'CAUTION' })
    assert.equal(nicknames(detail).size, 0)
  }
})

test('원본 다운로드는 인증 실패와 음성 응답을 구분한다', async () => {
  const request = response => recordApi(1, new AbortController().signal, async () => response)(
    '/1/audio?download=true', { download: true })
  await assert.rejects(request(Response.json({ code: 'AUTH_REQUIRED' }, { status: 401 })), { status: 401 })
  await assert.rejects(request(Response.json({})))
  const { blob, name } = await request(new Response('sample', { headers: {
    'Content-Type': 'audio/webm', 'Content-Disposition': 'attachment; filename="recording-1.webm"',
  } }))
  assert.equal(name, 'recording-1.webm')
  assert.equal(await blob.text(), 'sample')
})

test('검토 상태를 다시 조회해도 같은 버전의 청취 평가를 유지한다', async () => {
  const runs = []
  const qa = measurement(runs)
  qa.begin({ audio: new Blob(['sample']) }, 4000)
  await qa.measure('upload', async () => ({ recordId: 2 }))
  const detail = { recordId: 2, status: 'NEEDS_INFO', transcript: { version: 1 } }
  qa.result(detail)
  runs[0].listeningReview = '확인'
  qa.result(detail)
  assert.equal(runs[0].listeningReview, '확인')
  detail.transcript.version++
  qa.result(detail)
  assert.equal(runs[0].listeningReview, '')
})

test('업무 오류를 네트워크 오류로 안내하지 않는다', () => {
  for (const code of ['RECORD_RESULT_UNAVAILABLE', 'AUDIO_NOT_FOUND', 'TRANSCRIPT_NOT_FOUND', 'INVALID_RECORD_STATE',
    'INVALID_UTTERANCE', 'INVALID_SPEAKER', 'INVALID_ROLE_MAPPING', 'EMPTY_TRANSCRIPT', 'INVALID_MASK_MODE',
    'INVALID_UPLOAD', 'INVALID_REQUEST']) assert.notEqual(message({ code }), message({}))
  assert.match(authMessage({ status: 409, code: 'AUTH_REQUIRED' }), /로그인/)
})

test('한쪽이 직접 추가한 발언뿐이면 확정 전 안내하고 녹음 기반 보완은 허용한다', () => {
  const turns = [{ speaker: 'A', origin: 'STT', redactedText: '직원' },
    { speaker: 'B', origin: 'MANUAL', redactedText: '고객' }]
  assert.match(evidenceWarning(turns), /녹음/)
  assert.equal(reviewBody('A', 'B', '', turns), null)
  turns.push({ speaker: 'B', origin: 'CORRECTED', redactedText: '문의' })
  assert.ok(reviewBody('A', 'B', '', turns))
})
