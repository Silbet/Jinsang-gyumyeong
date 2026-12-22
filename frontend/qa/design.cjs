// npm run build 후 실행. 기존 모바일 QA와 같은 playwright-core 및 Chrome을 사용한다.
const { chromium } = require('playwright-core')
const assert = require('node:assert/strict')
const path = require('node:path')
const { tmpdir } = require('node:os')

const turns = [
  { turnId: 1, speaker: 'A', redactedText: '교환 기간은 일주일이에요.' },
  { turnId: 2, speaker: 'B', redactedText: '저만 특별히 더 연장해 주세요.' },
]
const transcript = { version: 1, employeeSpeaker: 'A', userSpeaker: 'A', turns }
const result = {
  verdict: 'CUSTOMER', employeeLevel: 'NONE', customerLevel: 'CAUTION',
  summary: '고객이 정해진 교환 기간을 넘어 예외를 요청했어요.',
  empathy: '같은 기준을 여러 번 설명하느라 힘드셨겠어요.',
  findings: [{ role: 'CUSTOMER', level: 'CAUTION', type: '보상·특혜 압박', nicknameCode: 'v2:A01',
    evidenceIds: [2], reason: '다른 이용자와 다른 조건을 요구한 표현이에요.' }],
  response: { advice: '모두에게 적용되는 기준을 안내해 보세요.', example: '교환 기간은 모든 분께 똑같이 적용돼요.' },
}
const sample = { recordId: 1, recordedAt: '2026-01-01T00:00:00Z', status: 'COMPLETED', transcript, result, hasAudio: false }

async function run(browser, url) {
  const context = await browser.newContext({ permissions: ['microphone', 'clipboard-write'], locale: 'ko-KR' })
  const page = await context.newPage()
  page.setDefaultTimeout(5000)
  const errors = []
  page.on('pageerror', e => errors.push(e.message))
  page.on('console', msg => { if (msg.type() === 'error') errors.push(msg.text()) })
  let detail = sample
  let empty = true
  const keys = []
  await page.route('**/api/**', async route => {
    const endpoint = new URL(route.request().url()).pathname.split('/v1/')[1]
    if (endpoint === 'records' && route.request().method() === 'POST') {
      keys.push(route.request().headers()['idempotency-key'])
      // 첫 응답에서 접수 번호가 누락된 경우를 재현한다.
      return route.fulfill({ json: keys.length === 1 ? {} : { recordId: 1, status: 'STORED' } })
    }
    if (endpoint === 'records/1/stt') {
      await new Promise(resolve => setTimeout(resolve, 400))
      return route.fulfill({ json: { recordId: 1 } })
    }
    if (endpoint === 'records/1/transcript/review') {
      assert.ok(route.request().postDataJSON().turns[0].redactedText.includes('[가림]'))
      return route.fulfill({ json: { recordId: 1, versionNo: 1, maskState: 'REVIEWED' } })
    }
    if (endpoint === 'records/1/analyses') {
      detail = sample
      return route.fulfill({ json: { recordId: 1 } })
    }
    const routes = {
      'sessions/current': { memberId: 1, email: null },
      'social/providers': { google: false, naver: false, kakao: false },
      records: { items: empty ? [] : [{ id: 1, savedAtUtc: '2026-01-01T00:00:00', status: detail.status }] },
      'records/1': detail,
      'records/1/transcript': { recordId: 1, revisionId: 1, utterances: Array.from({ length: 60 },
        (_, i) => ({ ...turns[i % 2], turnId: i + 1 })) },
    }
    assert.ok(Object.hasOwn(routes, endpoint), endpoint)
    await route.fulfill({ json: routes[endpoint] })
  })
  const button = name => page.getByRole('button', { name, exact: true })
  async function shots(name, widths = [360, 390, 430, 768, 1440]) {
    for (const width of widths) {
      await page.setViewportSize({ width, height: width === 360 ? 740 : 844 })
      await page.evaluate(() => document.fonts.ready)
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), name + width)
      await page.screenshot({ path: path.join(tmpdir(), 'jg41qa', name + width + '.png'), animations: 'disabled' })
    }
    console.log(name, widths.join(' '))
  }
  async function open(value) {
    detail = value
    await button('내 기록').click()
    await page.locator('.entry').click()
    if (page.viewportSize().width >= 1024) {
      await button('기록 자세히 보기').waitFor()
      await shots('history', [1440])
      await button('기록 자세히 보기').click()
    }
    await page.locator('.metadata').first().waitFor()
  }
  await page.goto(url)
  await button('녹음 시작').waitFor()
  await shots('home')
  await button('내 기록').click()
  await button('첫 녹음 시작하기').waitFor()
  await shots('empty', [390])
  empty = false
  await open(sample)
  await page.locator('.behavior').waitFor()
  await shots('result')
  await button('예시 복사').click()
  await page.getByText('복사했어요').waitFor()
  for (const changes of [{ employeeLevel: 'SEVERE' },
    { findings: [...result.findings, { type: '신체 위협·폭력', role: 'EMPLOYEE' }] }]) {
    await open({ ...sample, result: { ...result, ...changes } })
    await page.locator('.safe .safety').waitFor()
    assert.equal(await page.locator('.behavior').count(), 0)
  }
  await shots('safety', [390, 1440])
  for (const customerLevel of ['NONE', 'MILD']) {
    await open({ ...sample, result: { ...result, customerLevel, verdict: 'NEITHER', findings: [] } })
    await page.getByRole('heading', { name: '진상 없음' }).waitFor()
    assert.equal(await page.locator('.behavior, .records.caution, .records.safe').count(), 0)
  }
  await open({ ...sample, status: 'NEEDS_INFO', result: null, supplementRemaining: 0 })
  assert.equal(await page.locator('.outcome button').count(), 0)
  await shots('deferred', [390])
  await open({ ...sample, status: 'PENDING_REVIEW', transcript: null, result: null, hasAudio: true })
  await page.getByLabel('직원 화자').waitFor()
  await shots('review')
  await button('화자 전환').first().click()
  assert.equal(await page.getByLabel('1번 화자', { exact: true }).inputValue(), 'B')
  page.once('dialog', dialog => dialog.accept())
  await button('녹음').click()
  await page.setViewportSize({ width: 390, height: 844 })
  await button('녹음 시작').click()
  await button('녹음 취소').click()
  await button('계속 녹음하기').click()
  await page.getByText('00:01').waitFor()
  await shots('live', [390])
  await button('녹음 완료').click()
  assert.ok(await button('동의하고 글로 옮기기').isDisabled())
  await shots('consent', [360, 1440])
  await page.getByRole('checkbox').check()
  await button('동의하고 글로 옮기기').click()
  await button('다시 보내기').waitFor()
  await button('다시 보내기').click()
  await page.locator('.orb').waitFor()
  await shots('processing', [390])
  assert.ok(keys[0] && keys.length === 2 && keys[0] === keys[1])
  await page.getByLabel('직원 화자').selectOption('A')
  await page.getByLabel('본인 화자').selectOption('A')
  await page.getByLabel('1번 발언', { exact: true }).evaluate(el => { el.focus(); el.setSelectionRange(0, 2) })
  await button('선택 가리기').first().click()
  await page.getByRole('checkbox').check()
  await button('검토 완료하고 분석하기').click()
  await page.locator('.behavior').waitFor()
  await button('기록 전체 삭제').click()
  await page.getByRole('dialog').getByText('취소').click()
  await button('녹음').click()
  await page.evaluate(() => {
    const device = navigator.mediaDevices
    const original = device.getUserMedia.bind(device)
    device.getUserMedia = () => {
      device.getUserMedia = original
      return Promise.reject(new DOMException('Test', 'NotAllowedError'))
    }
  })
  await button('녹음 시작').click()
  await button('권한 다시 확인').waitFor()
  assert.ok(await button('녹음 시작').isDisabled())
  await shots('denied', [360])
  await page.emulateMedia({ reducedMotion: 'reduce' })
  assert.equal(await page.locator('.waves path').first().evaluate(el => getComputedStyle(el).animationName), 'none')
  await button('권한 다시 확인').click()
  await button('녹음 완료').waitFor()
  await page.waitForTimeout(500)
  await page.evaluate(() => {
    const clock = performance.now.bind(performance)
    performance.now = () => clock() + 600001
  })
  await page.getByText(/10:00 ·/).waitFor()
  await shots('timeout', [390])
  assert.deepEqual(errors, [])
  await page.route('**/api/v1/sessions/current', route => route.fulfill({ status: 401, json: {} }))
  await page.reload()
  await button('로그인').waitFor()
  await shots('login')
  await button('처음이신가요? 회원가입').click()
  await shots('signup', [360])
  // 비로그인 세션 확인에 쓰는 401만 허용한다.
  assert.deepEqual(errors.filter(e => !e.includes('401')), [])
  assert.ok(errors.length <= 1)
}

async function main() {
  const { preview } = await import('vite')
  const server = await preview({ preview: { port: 0, open: false } })
  const browser = await chromium.launch({ channel: 'chrome', args: ['--use-fake-device-for-media-stream'] })
  try {
    await run(browser, server.resolvedUrls.local[0])
  } finally {
    await browser.close()
    server.httpServer.close()
  }
}
main().catch(error => { console.error(error); process.exit(1) })
