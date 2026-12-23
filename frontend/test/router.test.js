import test from 'node:test'
import assert from 'node:assert/strict'
import { route, activeJobs, jobLabels } from '../src/records/router.js'

test('only positive safe record IDs restore a detail', () => {
  assert.deepEqual(route('#history/31'), { tab: 'detail', id: 31 })
  for (const hash of ['#history/0', '#history/01', '#history/9007199254740992', '#history/1?x', '#reset=x'])
    assert.equal(route(hash).tab, 'record')
  for (const tab of ['history', 'account', 'daily', 'worldcup', 'simulator', 'laundry', 'dex', 'record']) assert.equal(route('#' + tab).tab, tab)
})

test('waiting and running jobs preserve jobId and label, completed jobs disappear', () => {
  const row = { recordId: 3, jobId: '11111111-1111-1111-1111-111111111111', phase: 'STT', state: 'QUEUED' }
  const queued = activeJobs([row]).get(3)
  assert.equal(queued.jobId, row.jobId)
  assert.equal(queued.label, '전사 대기 중')
  assert.equal(jobLabels([row]).get(3), '전사 대기 중')
  assert.equal(jobLabels([{ ...row, phase: 'ANALYSIS', state: 'RUNNING' }]).get(3), '분석 진행 중')
  assert.equal(jobLabels([]).size, 0)
  assert.throws(() => activeJobs(null))
  assert.throws(() => activeJobs([{ ...row, jobId: '' }]))
  assert.throws(() => jobLabels([{ ...row, state: 'UNKNOWN' }]))
})
