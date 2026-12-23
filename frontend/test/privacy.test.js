import { privacyHints } from '../src/records/privacy.js'
import test from 'node:test'
import assert from 'node:assert/strict'

test('후보의 원문 위치를 보존하고 가린 부분을 다시 표시하지 않음', () => {
  const input = '🙂 이름은 가나님 010-0000-0000, a@example.test 예시로 123 [가림]'
  const hits = privacyHints(input)
  assert.deepEqual(hits.map(h => input.slice(h.start, h.end)), ['가나', '010-0000-0000', 'a@example.test', '예시로 123'])
  assert.deepEqual(privacyHints('[가림] 환불 3000원'), [])
  assert.equal(privacyHints('01000000000 01000000000').length, 2)
})
