import test from 'node:test'
import assert from 'node:assert/strict'
import { recordJob } from '../src/records/jobs.js'

test('polls only its job and never resends a failed job', async () => {
  for (const status of ['DONE', 'FAILED', 'other']) {
    let calls = 0
    const jobId = crypto.randomUUID()
    const api = async (path, options) => {
      assert.equal(path, calls ? '/1/jobs/' + jobId : '/1/jobs')
      assert.equal(options?.method, calls ? undefined : 'POST')
      return { jobId, recordId: 1, status: calls++ ? status : 'PENDING' }
    }
    const result = recordJob(api, '/1', { phase: 'STT' }, new AbortController().signal, async () => {})
    if (status === 'DONE') assert.equal((await result).status, status)
    else await assert.rejects(result)
    assert.equal(calls, 2)
  }
})

test('expired receipt triggers detail recovery without resubmitting, authentication errors propagate', async () => {
  for (const status of [404, 401]) {
    let posts = 0
    const api = async (_path, options) => {
      if (!options) throw Object.assign(Error(), { status })
      posts++
      return { recordId: 1, jobId: crypto.randomUUID(), status: 'PENDING' }
    }
    await assert.rejects(recordJob(api, '/1', { phase: 'STT' }, new AbortController().signal, async () => {}),
      err => status === 404 ? !err.status && err.cause.status === 404 : err.status === 401)
    assert.equal(posts, 1)
  }
})
