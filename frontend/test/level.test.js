import test from 'node:test'
import assert from 'node:assert/strict'
import { BAR_COUNT, extractWaveLevels, monitor, quietDetector } from '../src/records/level.js'

test('short silence, sustained quiet, recovery and missing samples', () => {
  const check = quietDetector()
  for (let t = 0; t < 5000; t += 200) assert.equal(check([0, 0], t), false)
  assert.equal(check([0.004, -0.004], 5000), true)
  assert.equal(check([0.01], 5200), true)
  assert.equal(check([-0.1, 0.1], 5400), false)
  assert.equal(check([0], 5600), false)
  assert.equal(check([0], 12000), false)
})

test('extractWaveLevels maps silence to zero and speech samples to bounded 0..1 bar heights', () => {
  const silent = extractWaveLevels(new Float32Array(2048))
  assert.equal(silent.length, BAR_COUNT)
  assert.equal(silent.every(v => v === 0), true)

  const loud = new Float32Array(2048)
  for (let i = 0; i < loud.length; i++) loud[i] = Math.sin(i * 0.25) * 0.25
  const levels = extractWaveLevels(loud)
  assert.equal(levels.length, BAR_COUNT)
  assert.equal(levels.every(v => v > 0.5 && v <= 1), true)
  assert.deepEqual(extractWaveLevels(null, 5), [0, 0, 0, 0, 0])
})

test('optional monitor never stops the recorder track, emits live levels, and releases once', async () => {
  let closed = 0, disconnected = 0
  class Fake {
    state = 'running'
    createAnalyser() {
      return {
        fftSize: 2048,
        getFloatTimeDomainData(buf) {
          for (let i = 0; i < buf.length; i++) buf[i] = (i % 2 === 0 ? 0.18 : -0.18)
        },
      }
    }
    createMediaStreamSource() { return { connect() {}, disconnect() { disconnected++ } } }
    async close() { closed++ }
  }
  const received = []
  const close = monitor({}, () => {}, Fake, levels => received.push(levels))
  await new Promise(resolve => setTimeout(resolve, 95))
  close()
  close()
  assert.deepEqual([closed, disconnected], [1, 1])
  assert.ok(received.some(item => Array.isArray(item) && item.length === BAR_COUNT && item.some(v => v > 0.4)))
  assert.equal(received.at(-1), null)
  monitor({}, () => {}, null)()
  monitor({}, () => {}, class { constructor() { throw Error() } })()
})
