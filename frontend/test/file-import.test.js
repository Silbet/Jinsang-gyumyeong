import test from 'node:test'
import assert from 'node:assert/strict'
import { importAudio, maxUploadBytes } from '../src/records/capture.js'
import { uploadRecording } from '../src/records/api.js'

test('선택한 파일은 동의 전 전송하지 않고 재시도 시 원본과 요청 키를 유지한다', async () => {
  const original = new File(['synthetic'], 'private.M4A', { type: 'audio/x-m4a', lastModified: 1 })
  const draft = importAudio(original, Date.UTC(2026, 0))
  assert.equal(draft.recordedAt, '2026-01-01T00:00:00.000Z')
  const calls = []
  const api = async (_, options) => {
    calls.push(options)
    return { recordId: 1, status: 'STORED' }
  }
  assert.throws(() => uploadRecording(api, draft, false))
  assert.equal(calls.length, 0)
  for (let i = 0; i < 2; i++) {
    await uploadRecording(api, draft, true)
    const file = calls[i].body.get('audio')
    assert.equal(file.name, 'recording.m4a')
    assert.equal(file.type, 'audio/mp4')
    assert.deepEqual(await file.bytes(), await original.bytes())
    assert.equal(calls[i].key, draft.key)
  }
})

test('지원 파일 구분과 크기 제한', () => {
  for (const ext of ['mp3', 'wav', 'ogg', 'webm', 'm4a']) {
    const file = new File(['test'], 'sample.' + ext, { lastModified: Date.UTC(2025, 0) })
    assert.equal(importAudio(file).recordedAt, '2025-01-01T00:00:00.000Z')
  }
  assert.throws(() => importAudio(new File([], 'empty.wav')))
  assert.throws(() => importAudio(new File(['x'], 'image.png')))
  assert.throws(() => importAudio({ size: maxUploadBytes + 1 }))
})
