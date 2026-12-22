import { maskHint, privacyHints } from '../src/records/privacy.js'
import test from 'node:test'
import assert from 'node:assert/strict'

test('추가 질문에서 선택한 위치만 가리고 후보 위치를 다시 계산한다', () => {
  const input = '🙂 010-0000-0000 또는 010-0000-0000, a@example.test'
  const hints = privacyHints(input)
  const result = maskHint(input, hints[1])
  assert.equal(result, '🙂 010-0000-0000 또는 [가림], a@example.test')
  assert.equal(maskHint(result, hints[2]), result)
  assert.equal(maskHint(result, privacyHints(result)[1]), '🙂 010-0000-0000 또는 [가림], [가림]')
})

test('입력 변경 후 이전 후보로 다른 부분을 가리지 않는다', () => {
  const [name] = privacyHints('이름은 가나입니다')
  assert.equal(maskHint('이름은 다라입니다', name), '이름은 다라입니다')
  assert.equal(maskHint('이름은 가나입니다', name), '이름은 [가림]입니다')
})
