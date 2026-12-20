import test from 'node:test'
import assert from 'node:assert/strict'
import { readRememberedEmail, storeRememberedEmail } from '../src/rememberedEmail.js'

test('동의 시 정규화된 이메일 한 건만 기억하고 동의 해제 시 삭제한다', () => {
  const values = new Map()
  const storage = { getItem: (k) => values.get(k), setItem: (k, v) => values.set(k, v), removeItem: (k) => values.delete(k) }
  assert.equal(readRememberedEmail(storage), '')
  storeRememberedEmail(true, ' Demo@Example.Invalid ', storage)
  assert.deepEqual([...values.values()], ['demo@example.invalid'])
  storeRememberedEmail(false, '', storage)
  assert.equal(values.size, 0)
})

test('저장소 거부는 로그인 결과에 영향을 주지 않는다', () => {
  const denied = () => { throw new Error('disabled') }
  const storage = { getItem: denied, setItem: denied, removeItem: denied }
  assert.equal(readRememberedEmail(storage), '')
  assert.doesNotThrow(() => storeRememberedEmail(true, 'a@example.invalid', storage))
  assert.doesNotThrow(() => storeRememberedEmail(false, '', storage))
})
