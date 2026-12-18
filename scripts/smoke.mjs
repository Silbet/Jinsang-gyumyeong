import assert from 'node:assert/strict'

async function request(url) {
  return fetch(url, { signal: AbortSignal.timeout(8000), cache: 'no-store' })
}

try {
  const web = 'http://127.0.0.1:5173'
  const page = await request(web)
  assert.equal(page.status, 200)
  assert.match(await page.text(), /<div id="app">/)
  console.log('OK  Vue 개발 서버')
  for (const origin of ['http://127.0.0.1:8080', web]) {
    const response = await request(origin + '/api/v1/health')
    assert.equal(response.status, 200, origin + ' HTTP ' + response.status)
    const body = await response.json()
    assert.equal(body.status, 'UP')
    assert.equal(body.database, 'UP')
    console.log('OK  ' + origin + '/api/v1/health → MySQL')
  }
} catch (error) {
  const detail = error.cause?.code || error.message
  console.error('연결 점검 실패:', detail)
  console.error('DB, 백엔드, 프론트엔드를 차례로 실행한 뒤 다시 확인하세요.')
  process.exitCode = 1
}
