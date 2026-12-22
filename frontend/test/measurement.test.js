import test from 'node:test'
import assert from 'node:assert/strict'
import { evidenceCheck, measurement, statistics } from '../src/records/measurement.js'

test('separates recordings, lost responses and retries without exporting inputs', async () => {
  const runs = []
  const qa = measurement(runs)
  const audio = new Blob(['private'])
  qa.begin({ audio }, 30000)
  await assert.rejects(qa.measure('upload', async () => { throw Error('private') }))
  await qa.measure('upload', async () => ({ recordId: 77 }))
  await qa.measure('stt', async () => ({ text: 'private' }))
  assert.equal(qa.forRecord(78), null)
  const run = qa.forRecord(77)
  run.downloadClicked = true
  await qa.compare(new Blob(['private'.toUpperCase()]))
  assert.equal(run.bytesMatch, false)
  await qa.compare(audio)
  assert.equal(run.bytesMatch, true)
  qa.result({ recordId: 77, status: 'NEEDS_INFO' })
  assert.equal(run.evidence, 'deferred')
  qa.begin({ audio, imported: true }, 600000)
  await qa.measure('upload', async () => ({ recordId: 78 }))
  assert.equal(qa.forRecord(77), null)
  const stats = statistics(runs)
  assert.equal(stats.short.upload.failureRate, 0.5)
  assert.equal(stats.short.stt.successMs.length, 1)
  assert.equal(stats['10min'].upload.attempts, 1)
  assert.doesNotMatch(JSON.stringify(runs), /private|audio|recordId/)
  qa.reset()
  assert.equal(qa.forRecord(78), null)
})

test('checks swapped roles, missing evidence, both parties and abstention', () => {
  const detail = { transcript: { employeeSpeaker: 'B', turns: [
    { turnId: 1, speaker: 'A' }, { turnId: 2, speaker: 'B' },
  ] }, result: { verdict: 'BOTH', findings: [
    { role: 'EMPLOYEE', evidenceIds: [2] }, { role: 'CUSTOMER', evidenceIds: [1] },
  ] } }
  assert.equal(evidenceCheck(detail), 'matched')
  detail.transcript.employeeSpeaker = 'A'
  assert.equal(evidenceCheck(detail), 'invalid')
  detail.transcript.employeeSpeaker = 'B'
  detail.result.findings[0].evidenceIds = [3]
  assert.equal(evidenceCheck(detail), 'invalid')
  assert.equal(evidenceCheck({ status: 'NEEDS_INFO' }), 'deferred')
})
