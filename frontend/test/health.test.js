import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { checkHealth } from '../src/health.js'

test('같은 출처의 REST 진단 API에서 서버와 DB 상태를 모두 확인한다', async () => {
  const state = await checkHealth(async (url, options) => {
    assert.equal(url, '/api/v1/health')
    assert.equal(options.cache, 'no-store')
    return Response.json({ status: 'UP', database: 'UP' })
  })
  assert.equal(state, 'ready')
})

test('계약에 맞는 503만 DB 문제로 표시한다', async () => {
  const response = Response.json({ status: 'DOWN', database: 'DOWN' }, { status: 503 })
  assert.equal(await checkHealth(async () => response), 'database')
})

test('프록시 실패·잘못된 응답·시간 초과 시 연결 성공으로 표시하지 않는다', async () => {
  for (const response of [
    new Response('Bad gateway', { status: 502 }),
    Response.json({ status: 'UP' }),
    Response.json({ status: 'UP', database: 'UP' }, { status: 500 }),
  ]) {
    assert.equal(await checkHealth(async () => response), 'api')
  }
  assert.equal(await checkHealth(() => Promise.reject(new Error('timeout'))), 'api')
})

test('홈 화면 헤더에 연결 상태 링크를 노출하지 않고 개발 모드에서만 진단 화면을 허용한다', () => {
  const appVue = readFileSync(new URL('../src/App.vue', import.meta.url), 'utf8')
  assert.doesNotMatch(appVue, /href=["']\/\?view=health["']/)
  assert.doesNotMatch(appVue, />\s*연결\s*상태\s*</)
  assert.match(appVue, /import\.meta\.env\.DEV[\s\S]*view['"]?\)\s*===\s*['"]health['"]/)
})
