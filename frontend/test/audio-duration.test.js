import test from 'node:test'
import assert from 'node:assert/strict'
import { exceedsDuration, limit } from '../src/records/capture.js'

test('10분 녹음의 마지막 압축 프레임만 허용한다', () => {
  assert.equal(limit, 600000)
  for (const ext of ['mp3', 'm4a', 'webm', 'ogg', 'aac']) {
    for (const sec of [600, 600.064, 600.192, 600.5]) assert.equal(exceedsDuration(sec, ext), false)
    assert.equal(exceedsDuration(600.501, ext), true)
    assert.equal(exceedsDuration(601, ext), true)
  }
  assert.equal(exceedsDuration(600.001, 'wav'), true)
  assert.equal(exceedsDuration(600, 'wav'), false)
})
