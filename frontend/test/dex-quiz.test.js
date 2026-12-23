import test from 'node:test'
import assert from 'node:assert/strict'
import {
  ALL_DEX_ENTRIES,
  TOTAL_DEX_COUNT,
  loadCollected,
  pickNextQuiz,
  unlockNickname,
} from '../src/records/dexQuiz.js'

function memoryStorage() {
  const map = new Map()
  return {
    getItem: key => (map.has(key) ? map.get(key) : null),
    setItem: (key, value) => map.set(key, String(value)),
  }
}

test('loads all original behavior-dex quizzes with sprite artwork and prioritizes uncollected items', () => {
  assert.equal(TOTAL_DEX_COUNT, 32)
  assert.equal(ALL_DEX_ENTRIES.every(e => Boolean(e.sheet && e.box)), true)
  const collected = new Set(ALL_DEX_ENTRIES.slice(0, TOTAL_DEX_COUNT - 1).map(e => e.code))
  const lastMissing = ALL_DEX_ENTRIES[TOTAL_DEX_COUNT - 1].code

  const quiz = pickNextQuiz(ALL_DEX_ENTRIES, collected, '', () => 0)
  assert.equal(quiz.code, lastMissing)
  assert.equal(quiz.isNewTarget, true)
  assert.equal(quiz.options.length, 3)
  assert.ok(quiz.question.length > 10)

  // 모두 채우면 전체 중 랜덤 출제 (직전 코드 제외)
  collected.add(lastMissing)
  const randomQuiz = pickNextQuiz(ALL_DEX_ENTRIES, collected, lastMissing, () => 0)
  assert.notEqual(randomQuiz.code, lastMissing)
  assert.equal(randomQuiz.isNewTarget, false)
})

test('persists unlocked nicknames per member and normalizes v2 prefix', () => {
  const storage = memoryStorage()
  assert.equal(loadCollected(7, storage).size, 0)

  const first = unlockNickname(7, 'v2:A01', storage)
  assert.equal(first.added, true)
  assert.equal(first.collected.has('A01'), true)

  const duplicate = unlockNickname(7, 'A01', storage)
  assert.equal(duplicate.added, false)

  const invalid = unlockNickname(7, 'NOPE', storage)
  assert.equal(invalid.added, false)
  assert.equal(loadCollected(7, storage).size, 1)
  assert.equal(loadCollected(8, storage).size, 0)
})

test('handles corrupted storage gracefully', () => {
  const broken = { getItem: () => '{not-json', setItem: () => {} }
  assert.equal(loadCollected(1, broken).size, 0)
})

test('waiting quiz bank never exposes internal rule codes in user-facing copy', () => {
  const forbidden = /rules-v1|\b(P[1-6]|CO[12]|RV[12]|PR[12]|V[12]|G[1-3]|D[12]|A0[1-8]|B0[1-8]|C0[1-8]|D0[1-8]|SEVERE)\b/
  for (const entry of ALL_DEX_ENTRIES) {
    const texts = [entry.name, entry.summary, entry.question, ...entry.options, entry.explanation]
    for (const text of texts) {
      assert.equal(forbidden.test(text), false, `${entry.code} exposes internal code: ${text}`)
    }
  }
})
