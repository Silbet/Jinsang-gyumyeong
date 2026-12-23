// 테스트 전용 HTTPS 앱과 두 공급자 규격의 로컬 대역을 연결한다. 실음성, API 키, 계정은 사용하지 않는다.
const assert = require('node:assert/strict')
const { createServer } = require('node:https')
const { once } = require('node:events')
const { readFileSync } = require('node:fs')
const { randomUUID, X509Certificate, createHash } = require('node:crypto')
const { chromium } = require('playwright-core')

const cert = readFileSync(process.env.JG_TEST_TLS + '/test.crt')
const key = readFileSync(process.env.JG_TEST_TLS + '/test.key')
const pin = createHash('sha256').update(new X509Certificate(cert).publicKey.export({ format: 'der', type: 'spki' })).digest('base64')
const calls = []
let audio
let providerError
const server = createServer({ cert, key }, async (req, res) => {
  try {
    const route = req.method + ' ' + req.url
    calls.push(route)
    const chunks = []
    for await (const chunk of req) chunks.push(chunk)
    const body = Buffer.concat(chunks)
    const respond = data => {
      res.setHeader('Content-Type', 'application/json')
      res.end(JSON.stringify(data))
    }
    if (route === 'POST /v2/upload') {
      assert.equal(req.headers.authorization, 'local-test')
      audio = body
      assert.equal(audio.readUInt32BE(0), 0x1a45dfa3)
      return respond({ upload_url: 'https://example.invalid/synthetic' })
    }
    if (route === 'POST /v2/transcript') {
      const task = JSON.parse(body)
      assert.equal(task.speaker_labels, true)
      assert.equal(task.language_code, 'ko')
      return respond({ id: 'synthetic' })
    }
    if (route === 'GET /v2/transcript/synthetic') {
      return respond({ status: 'completed', id: 'synthetic', utterances: [
        { speaker: 'A', text: '가상표식 안내입니다.', start: 0, end: 500, confidence: 0.98 },
        { speaker: 'B', text: '확인 부탁드립니다.', start: 520, end: 850, confidence: 0.97 },
        { speaker: 'A', text: '네, 확인했어요.', start: 870, end: 1150, confidence: 0.96 },
      ] })
    }
    if (route === 'DELETE /v2/transcript/synthetic') return respond({ status: 'deleted' })
    assert.equal(route, 'POST /v1/chat/completions')
    assert.equal(req.headers.authorization, 'Bearer local-test')
    assert.ok(!body.toString().includes('가상표식'))
    const payload = JSON.parse(body)
    const input = JSON.parse(payload.messages[1].content)
    assert.equal(input.turns[0].text, '[가림] 안내입니다.')
    assert.equal(input.turns[1].role, 'CUSTOMER')
    assert.deepEqual(input.turns.map(t => t.origin), ['CORRECTED', 'STT', 'STT'])
    assert.equal(input.userRole, 'EMPLOYEE')
    assert.equal(input.ruleVersion, 'v1')
    assert.deepEqual(Object.keys(input).sort(), ['contextRedacted', 'ruleVersion', 'transcriptVersion', 'turns', 'userRole'])
    const toolReply = payload.messages.find(m => m.role === 'tool')
    if (!toolReply) {
      assert.equal(payload.tools[0].function.name, 'getJudgmentRules')
      return respond({
        choices: [{
          finish_reason: 'tool_calls',
          message: {
            role: 'assistant',
            content: null,
            tool_calls: [{
              id: 'call-mobile-1',
              type: 'function',
              function: { name: 'getJudgmentRules', arguments: JSON.stringify({ typeIds: [] }) },
            }],
          },
        }],
      })
    }
    assert.ok(toolReply.content.includes('"G1"'))
    assert.ok(!toolReply.content.includes('evidenceRefs'))
    const result = {
      status: 'READY', transcriptVersion: input.transcriptVersion, ruleVersion: input.ruleVersion,
      summary: '절차 확인을 주고받았어요.', empathy: '차분히 응대하셨어요.',
      advice: '안내를 이어가세요.', example: '확인하고 안내드릴게요.',
      findings: input.turns.map(t => ({ role: t.role, ruleId: 'G1', level: 'NONE', evidenceIds: [t.id],
        reason: '통상적인 문의와 안내', impact: null, alternative: null })),
    }
    respond({ choices: [{ finish_reason: 'stop', message: { role: 'assistant', content: JSON.stringify(result) } }] })
  } catch (error) {
    providerError = error
    res.writeHead(500)
    res.end()
  }
})

async function main() {
  assert.ok(/^[0-9]+$/.test(process.argv[2]))
  const base = 'https://127.0.0.1:' + process.argv[2]
  server.listen(19371, '127.0.0.1')
  await once(server, 'listening')
  const browser = await chromium.launch({
    executablePath: process.env.JG_CHROME,
    args: ['--use-fake-device-for-media-stream', '--ignore-certificate-errors-spki-list=' + pin],
  })
  try {
    const context = await browser.newContext({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true,
      permissions: ['microphone'], locale: 'ko-KR', timezoneId: 'Asia/Seoul' })
    const p = await context.newPage()
    p.setDefaultTimeout(12000)
    const failures = [], requests = []
    const shot = async name => {
      if (process.env.JG_QA_SCREENS) {
        await p.screenshot({ fullPage: true, path: process.env.JG_QA_SCREENS + '/' + name + '.png' })
      }
    }
    p.on('pageerror', e => failures.push(e.message))
    p.on('request', r => {
      if (r.url().startsWith(base + '/api/v1/records')) requests.push(r.method() + ' ' + new URL(r.url()).pathname)
    })
    let expired = false
    p.on('response', r => {
      if (r.status() === 401 && (r.url().endsWith('/sessions/current') || expired && r.url() === base + '/api/v1/records')) return
      if (r.status() >= 400) failures.push([r.status(), new URL(r.url()).pathname])
    })
    const button = name => p.getByRole('button', { name, exact: true })
    const fits = async () => assert.equal(await p.evaluate(() =>
      document.documentElement.scrollWidth <= innerWidth + 1), true, 'mobile horizontal overflow')
    const downloadBytes = async name => {
      const [file] = await Promise.all([
        p.waitForEvent('download'),
        p.getByRole(name === '원본 다운로드' ? 'button' : 'link', { name, exact: true }).click(),
      ])
      return readFileSync(await file.path())
    }
    const plays = async label => {
      const player = p.getByLabel(label)
      await player.evaluate(audio => audio.play(), undefined, { timeout: 8000 })
      await p.waitForFunction(() => document.querySelector('audio')?.currentTime > 0.05)
      await player.evaluate(audio => audio.pause())
    }
    const credentials = { email: randomUUID() + '@example.invalid', password: 'Test7-' + randomUUID() }
    const login = async () => {
      await p.locator('#email').fill(credentials.email)
      await p.locator('#password').fill(credentials.password)
      await button('로그인').click()
      await button('녹음 시작').waitFor()
    }
    // recordApi가 fetch를 보관하기 전에 등록한다. 서버가 저장한 뒤 접수·분석 응답을 각각 한 번씩 잃는다.
    await p.addInitScript(() => {
      const send = window.fetch.bind(window)
      let lostReceipt = false
      window.fetch = async (path, options) => {
        const response = await send(path, options)
        if (!lostReceipt && path === '/api/v1/records' && options.method === 'POST' && response.status === 201) {
          lostReceipt = true
          await response.arrayBuffer()
          throw new TypeError('synthetic lost response')
        }
        if (!window.lostReview && String(path).endsWith('/transcript/review') && response.ok) {
          await response.arrayBuffer()
          window.lostReview = true
          throw new TypeError('synthetic lost review response')
        }
        if (!window.lostAnalysis && response.ok && String(path).includes('/jobs')) {
          const receipt = await response.clone().json()
          if (String(path).endsWith('/jobs') && JSON.parse(options.body).phase === 'ANALYSIS') {
            window.analysisJob = receipt.jobId
          }
          if (!window.analysisJob || window.analysisJob !== receipt.jobId || receipt.status !== 'DONE') return response
          await response.arrayBuffer()
          window.lostAnalysis = true
          throw new TypeError('synthetic lost analysis response')
        }
        return response
      }
    })
    await p.goto(base + '/?qa=1')
    await button('로그인').waitFor()
    await shot('01-login')
    await button('처음이신가요?').click()
    await p.locator('#email').fill(credentials.email)
    await p.locator('#password').fill(credentials.password)
    await p.locator('#confirmation').fill(credentials.password)
    await button('가입하기').click()
    await button('로그인').waitFor()
    await login()
    await p.route('**/api/v1/social/providers', route => route.fulfill({ json: {} }), { times: 1 })
    await p.reload()
    await button('녹음 시작').waitFor()
    await button('계정').click()
    await Promise.all([
      p.waitForResponse(r => r.url().endsWith('/api/v1/social/providers') && r.status() === 200),
      button('제공자 상태 다시 확인').click(),
    ])
    await button('제공자 상태 다시 확인').waitFor({ state: 'hidden' })
    await p.locator('a.brand').click()
    await button('녹음 시작').waitFor()
    console.log('PASS account provider retry and home navigation')
    await fits()
    console.log('PASS signup, login, persisted session')
    const menuTop = () => p.locator('.records nav').evaluate(el => el.getBoundingClientRect().top + scrollY)
    const initialTop = await menuTop()
    await shot('02-ready')
    await p.setViewportSize({ width: 320, height: 640 })
    await fits()
    await p.setViewportSize({ width: 390, height: 844 })
    await p.evaluate(() => {
      const device = navigator.mediaDevices
      const original = device.getUserMedia.bind(device)
      device.getUserMedia = () => {
        device.getUserMedia = original
        return Promise.reject(new DOMException('Test', 'NotAllowedError'))
      }
    })
    await button('녹음 시작').click()
    await p.getByText(/마이크 접근을 허용/).waitFor()
    await button('녹음 시작').click()
    await p.getByText('00:01', { exact: true }).waitFor()
    // 마이크로 실제로 녹음하되 테스트에서만 경과 시간 계산을 상한 너머로 옮긴다.
    await p.evaluate(() => {
      const now = performance.now.bind(performance)
      performance.now = () => now() + 600001
    })
    await p.getByText('아직 전송하지 않았어요').waitFor()
    await p.getByText(/10:00 ·/).waitFor()
    await p.evaluate(() => { delete performance.now })
    await button('녹음 폐기').click()
    await button('폐기하기').click()
    assert.equal(requests.length, 0)
    assert.equal(calls.length, 0)
    console.log('PASS permission denied, simulated time limit and discard')
    await button('녹음 시작').click()
    await button('녹음 취소').click()
    await button('계속 녹음').click()
    await button('녹음 취소').click()
    await button('폐기하기').click()
    await button('녹음 시작').click()
    await p.getByText('00:01', { exact: true }).waitFor()
    assert.ok(Math.abs(await menuTop() - initialTop) <= 1, 'recording menu jumped')
    await p.locator('a.brand').click()
    await button('녹음 완료').waitFor()
    await shot('03-recording')
    await button('녹음 완료').click()
    await p.getByText('아직 전송하지 않았어요').waitFor()
    await fits()
    await p.locator('a.brand').click()
    await p.getByText('아직 전송하지 않았어요').waitFor()
    console.log('PASS logo preserves recording and unsent audio')
    await shot('04-consent')
    await plays('녹음 미리 듣기')
    assert.equal(await button('전송하고 대본 만들기').isDisabled(), true)
    const local = await downloadBytes('기기에 저장')
    assert.ok(local.length > 100)
    assert.equal(requests.length, 0)
    assert.equal(calls.length, 0)
    console.log('PASS real browser MediaRecorder, cancel, download and zero pre-consent record requests')
    await p.getByRole('checkbox').check()
    await button('전송하고 대본 만들기').click()
    await button('같은 녹음 다시 전송').waitFor()
    assert.equal(calls.length, 0)
    await button('같은 녹음 다시 전송').dblclick()
    await p.getByRole('group', { name: '직원 화자' }).waitFor()
    await p.getByRole('group', { name: '직원 화자' }).getByRole('button', { name: /화자 A/ }).click()
    await p.getByRole('group', { name: '본인 화자' }).getByRole('button', { name: /직원 \(나\)/ }).click()
    await button('다음: 대본 확인하기').click()
    assert.deepEqual(audio, local)
    await plays('녹음 원본')
    const savedBytes = await downloadBytes('원본 다운로드')
    await p.locator('.qa summary').click()
    await p.getByLabel('다운로드한 파일 대조').setInputFiles({
      name: 'saved.webm', mimeType: 'audio/webm', buffer: savedBytes,
    })
    await p.getByText(/원본 재생 확인 · 저장 파일 일치/).waitFor()
    const measured = JSON.parse(await p.locator('.qa pre').textContent())
    assert.equal(measured.statistics.short.upload.failureRate, 0.5)
    assert.equal(measured.statistics.short.stt.attempts, 1)
    assert.equal(measured.runs.at(-1).source, 'microphone')
    assert.equal(measured.runs.at(-1).bytesMatch, true)
    await fits()
    console.log('PASS HTTPS QA, retry counts and reselected download')
    assert.deepEqual(calls, ['POST /v2/upload', 'POST /v2/transcript', 'GET /v2/transcript/synthetic',
      'DELETE /v2/transcript/synthetic'])
    assert.equal(requests.filter(x => x === 'POST /api/v1/records').length, 2)
    await p.reload()
    await button('내 기록').click()
    await p.locator('.entry').first().waitFor()
    assert.equal(await p.locator('.entry').count(), 1)
    await p.locator('.entry').first().click()
    await p.getByRole('group', { name: '직원 화자' }).getByRole('button', { name: /화자 A/ }).click()
    await p.getByRole('group', { name: '본인 화자' }).getByRole('button', { name: /직원 \(나\)/ }).click()
    await button('다음: 대본 확인하기').click()
    await p.getByLabel('1번 발언 편집 열기').click()
    const firstTurn = p.getByLabel('1번 발언', { exact: true })
    await button('다음과 합치기').first().click()
    await p.getByText(/같은 사람이 말한 내용이면/).waitFor()
    await firstTurn.evaluate(el => { el.focus(); el.setSelectionRange(5, el.value.length) })
    await button('다른 화자로 분리').first().click()
    await p.getByText(/앞 발언과 겹침/).first().waitFor()
    await p.getByRole('button', { name: /2번 화자 변경/ }).click()
    await p.getByLabel('1번 발언 편집 열기').click()
    await button('다음과 합치기').first().click()
    assert.equal(await firstTurn.inputValue(), '가상표식 안내입니다.')
    await firstTurn.focus()
    await firstTurn.press('Home')
    for (let i = 0; i < 4; i++) await firstTurn.press('Shift+ArrowRight')
    // 탭 직전 OS가 포커스와 선택을 해제해도 직전 범위를 사용한다.
    await firstTurn.evaluate(el => { el.blur(); el.selectionEnd = 0 })
    await button('선택 가리기').first().tap()
    await p.getByRole('checkbox').check()
    await button('가리기 되돌리기').click()
    assert.equal(await firstTurn.inputValue(), '가상표식 안내입니다.')
    assert.equal(await p.getByRole('checkbox').isChecked(), false)
    await p.getByLabel('1번 발언').evaluate(el => { el.focus(); el.setSelectionRange(0, 4) })
    await button('선택 가리기').first().click()
    assert.equal(await p.getByLabel('1번 발언').inputValue(), '[가림] 안내입니다.')
    await fits()
    assert.equal(await button('검토 완료하고 분석하기').isDisabled(), true)
    await p.getByRole('checkbox').check()
    p.once('dialog', dialog => dialog.dismiss())
    await p.locator('a.brand').click()
    assert.equal(await p.getByLabel('1번 발언').inputValue(), '[가림] 안내입니다.')
    await shot('05-review')
    await button('검토 완료하고 분석하기').click()
    await button('검토한 대본으로 분석하기').click()
    assert.equal(await p.evaluate(() => window.lostReview), true)
    await p.getByRole('heading', { name: '진상 없음' }).first().waitFor()
    if (await p.locator('.reveal-overlay').isVisible()) {
      await p.locator('.reveal-overlay').click()
      await p.locator('.reveal-overlay').waitFor({ state: 'hidden' })
    }
    await fits()
    assert.equal(await p.evaluate(() => window.lostAnalysis), true)
    assert.equal(await p.locator('.records [role=alert]').count(), 0)
    assert.equal(await p.locator('.finding').count(), 3)
    console.log('PASS three normal findings and recovered analysis response')
    await shot('06-result')
    assert.equal(calls.at(-1), 'POST /v1/chat/completions')
    assert.equal(calls.length, 6)
    console.log('PASS stored original, STT and DELETE, resume, masking and verified result')
    await p.locator('.detail-tabs').getByRole('tab', { name: 'AI 질문', exact: true }).click()
    await fits()
    await p.locator('.detail-tabs').getByRole('tab', { name: '전체 대본', exact: true }).click()
    await fits()
    await plays('녹음 원본')
    console.log('PASS browser playback before consent and from stored original')
    assert.deepEqual(await downloadBytes('원본 다운로드'), local)
    await button('로그아웃').click()
    await login()
    await button('내 기록').click()
    await p.locator('.entry').first().waitFor()
    assert.ok(Math.abs(await menuTop() - initialTop) <= 1, 'history menu jumped')
    await shot('07-history')
    assert.equal(await p.locator('.entry').count(), 1)
    await p.locator('.entry').first().click()
    await p.getByText('절차 확인을 주고받았어요.').waitFor()
    await p.locator('.detail-tabs').getByRole('tab', { name: '전체 대본', exact: true }).click()
    await button('녹음만 삭제').click()
    await button('삭제하기').click()
    await p.getByText(/녹음 없음/).waitFor()
    await p.getByText('절차 확인을 주고받았어요.').waitFor()
    await button('기록 전체 삭제').click()
    await button('삭제하기').click()
    await p.getByText(/저장한 대화가 없어요/).waitFor()
    await button('녹음').click()
    await button('녹음 시작').click()
    await p.getByText('00:01', { exact: true }).waitFor()
    await button('녹음 완료').click()
    await p.getByRole('checkbox').check()
    expired = true
    await context.clearCookies()
    await button('전송하고 대본 만들기').click()
    await p.getByRole('heading', { name: '로그인 상태가 바뀌었어요' }).waitFor()
    assert.equal(await button('같은 녹음 다시 전송').count(), 0)
    assert.ok((await downloadBytes('기기에 저장')).length > 100)
    assert.equal(calls.length, 6)
    await button('임시본 닫고 로그인').click()
    await button('로그인').waitFor()
    console.log('PASS session expiry stops upload and permits local recovery')
    await login()
    const picker = p.getByLabel('녹음 파일 올리기')
    const imported = { name: 'synthetic.webm', mimeType: 'audio/webm', buffer: local }
    const posts = () => requests.filter(x => x === 'POST /api/v1/records').length
    const beforeImport = posts()
    const video = await p.evaluate(async () => {
      const canvas = document.createElement('canvas')
      const stream = canvas.captureStream(5)
      const recorder = new MediaRecorder(stream, { mimeType: 'video/webm' })
      const parts = []
      recorder.ondataavailable = e => parts.push(e.data)
      const done = new Promise(resolve => { recorder.onstop = resolve })
      recorder.start()
      canvas.getContext('2d').fillRect(0, 0, 32, 32)
      await new Promise(resolve => setTimeout(resolve, 500))
      recorder.stop()
      await done
      stream.getTracks().forEach(track => track.stop())
      return Array.from(new Uint8Array(await new Blob(parts).arrayBuffer()))
    })
    assert.ok(video.length > 0)
    await picker.setInputFiles({ name: 'video.webm', mimeType: 'video/webm', buffer: Buffer.from(video) })
    await p.getByText(/영상이 포함된 파일/).waitFor()
    assert.equal(posts(), beforeImport)
    await picker.setInputFiles(imported)
    await button('파일 선택 취소').click()
    await button('선택 취소하기').click()
    await picker.setInputFiles(imported)
    await plays('녹음 미리 듣기')
    assert.equal(posts(), beforeImport)
    assert.equal(await button('전송하고 대본 만들기').isDisabled(), true)
    await fits()
    await shot('08-file')
    await p.getByRole('checkbox').check()
    await button('전송하고 대본 만들기').click()
    await button('같은 녹음 다시 전송').waitFor()
    await button('같은 녹음 다시 전송').click()
    await p.getByRole('group', { name: '직원 화자' }).waitFor()
    await p.getByRole('group', { name: '직원 화자' }).getByRole('button', { name: /화자 A/ }).click()
    await p.getByRole('group', { name: '본인 화자' }).getByRole('button', { name: /직원 \(나\)/ }).click()
    await button('다음: 대본 확인하기').click()
    assert.deepEqual(audio, local)
    assert.deepEqual(await downloadBytes('원본 다운로드'), local)
    p.once('dialog', dialog => dialog.accept())
    await button('계정').click()
    await button('회원 탈퇴').click()
    await button('탈퇴 취소').click()
    await button('회원 탈퇴').click()
    await p.locator('#withdraw-password').fill(credentials.password)
    await p.locator('#withdraw-confirm').fill('회원 탈퇴')
    await fits()
    await button('계정과 모든 기록 삭제').click()
    await button('로그인').waitFor()
    await p.getByText('계정과 모든 기록을 삭제했어요.').waitFor()
    console.log('PASS HTTPS file import, consent, original bytes, cancel and withdraw')
    assert.deepEqual(failures, [])
    assert.equal(providerError, undefined)
    console.log('PASS byte-identical original, re-login, result after audio deletion and complete deletion')
  } finally {
    await browser.close()
  }
}
main().catch(error => { console.error(providerError || error); process.exitCode = 1 }).finally(() => {
  server.close()
  server.closeAllConnections()
})
