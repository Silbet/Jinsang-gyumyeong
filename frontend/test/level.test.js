import test from 'node:test'
import assert from 'node:assert/strict'
import { monitor, quietDetector } from '../src/records/level.js'

test('short silence, sustained quiet, recovery and missing samples', () => {
  const check = quietDetector()
  for (let t = 0; t < 5000; t += 200) assert.equal(check([0, 0], t), false)
  assert.equal(check([0.004, -0.004], 5000), true)
  assert.equal(check([0.01], 5200), true)
  assert.equal(check([-0.1, 0.1], 5400), false)
  assert.equal(check([0], 5600), false)
  assert.equal(check([0], 12000), false)
})

test('optional monitor never stops the recorder track and releases once', () => {
  let closed = 0, disconnected = 0
  class Fake {
    createAnalyser() { return {} }
    createMediaStreamSource() { return { connect() {}, disconnect() { disconnected++ } } }
    async close() { closed++ }
  }
  const close = monitor({}, () => {}, Fake)
  close()
  close()
  assert.deepEqual([closed, disconnected], [1, 1])
  monitor({}, () => {}, null)()
  monitor({}, () => {}, class { constructor() { throw Error() } })()
})
