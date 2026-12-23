import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import {
  historyQuery, historyTitle, message, recordApi, resolveUserRole, roleLabel, turnSpeakerLabel, uploadRecording,
} from '../src/records/api.js'
import {
  acceptCaptureStream, captureFrom, clock, formatBytes, limit, makeRecorder, maxUploadBytes, watchCaptureVisibility,
} from '../src/records/capture.js'
import {
  canMergeNext, createManualTurn, draftTurns, insertManualTurn, lengthWarning, maxTurns, mergeNext, redact, reviewBody, splitAt, supplementBody,
} from '../src/records/review.js'

test('동의가 없으면 요청하지 않고 재시도는 같은 키와 원본만 보낸다', async () => {
  const calls = []
  const api = recordApi(3, new AbortController().signal, async (path, request) => {
    calls.push({ path, request })
    return Response.json({ recordId: 7, status: 'STORED' }, { status: calls.length === 1 ? 201 : 200 })
  })
  const draft = captureFrom([new Blob(['a']), new Blob(['b'])], 'audio/mp4; codecs=mp4a.40.2', new Date().toISOString())
  for (const invalid of [false, 'true', 1, null]) assert.throws(() => uploadRecording(api, draft, invalid))
  assert.equal(calls.length, 0)
  for (let i = 0; i < 2; i++) {
    await uploadRecording(api, draft, true)
    const { path, request } = calls[i]
    assert.equal(path, '/api/v1/records')
    assert.equal(request.headers['X-Jinsang-Member'], '3')
    assert.equal(request.headers['Idempotency-Key'], draft.key)
    assert.equal(request.body.get('sttConsent'), 'true')
    assert.equal(request.body.get('recordedAt'), draft.recordedAt)
    assert.equal(request.body.get('audio').name, 'recording.m4a')
    assert.equal(await request.body.get('audio').text(), 'ab')
    assert.deepEqual([...request.body.keys()], ['audio', 'recordedAt', 'sttConsent'])
  }
})

test('응답 오류 및 잘못된 접수 ID는 전송 성공으로 처리하지 않는다', async () => {
  const draft = captureFrom([new Blob(['a'])], 'audio/webm', new Date().toISOString())
  for (const response of [Response.json({ recordId: 0, status: 'STORED' }),
    Response.json({ code: 'AUTH_REQUIRED' }, { status: 401 }), Response.json({ recordId: 1, status: 'bad' })]) {
    const api = recordApi(3, new AbortController().signal, async () => response)
    await assert.rejects(uploadRecording(api, draft, true))
  }
})

test('녹음 기기 호환, 권한 취소 및 화면 이탈', () => {
  class Recorder {
    static isTypeSupported(type) { return type === 'audio/mp4' }
    constructor(media, options) { this.mime = options.mimeType }
  }
  assert.equal(makeRecorder({}, Recorder).mime, 'audio/mp4')
  assert.equal(clock(limit + 300), '10:00')
  assert.equal(clock(61000), '01:01')
  let stopped = false
  assert.equal(acceptCaptureStream({ getTracks: () => [{ stop() { stopped = true } }] }, false), false)
  assert.equal(stopped, true)
  const doc = new EventTarget(), page = new EventTarget()
  let events = 0
  const cleanup = watchCaptureVisibility(doc, page, () => events++)
  doc.hidden = true
  doc.dispatchEvent(new Event('visibilitychange'))
  page.dispatchEvent(new Event('pagehide'))
  cleanup()
  page.dispatchEvent(new Event('pagehide'))
  assert.equal(events, 2)
})

test('두 화자와 본인 확인, 수동 가림, 분할 및 병합 후 검토본만 전송', () => {
  const turns = draftTurns([{ id: 1, speaker: 'A', redactedText: '예시 직원입니다', startMs: 1, endMs: 4 },
    { id: 2, speaker: 'UNKNOWN', redactedText: '문의합니다', origin: 'STT', maskMode: 'NONE' }])
  assert.equal(reviewBody('A', 'A', '', turns), null)
  turns[1].speaker = 'B'
  assert.equal(reviewBody('A', '', '', turns), null)
  assert.equal(redact(turns[0], 0, 2), true)
  assert.equal(splitAt(turns, 0, 5), true)
  assert.equal(mergeNext(turns, 1), false)
  assert.equal(mergeNext(turns, 0), true)
  const body = reviewBody('A', 'B', ' 상황 ', turns)
  assert.equal(body.turns[0].redactedText, '[가림] 직원입니다')
  assert.equal(body.turns[0].maskMode, 'MANUAL')
  assert.equal(body.turns[0].startMs, null)
  assert.equal(body.contextRedacted, '상황')
  assert.ok(!JSON.stringify(body).includes('예시'))
  assert.ok(!('id' in body.turns[0]))
})

test('파일 크기 표시와 보완 발언(MANUAL) 및 상세 turnId 매핑을 검증한다', async () => {
  assert.equal(maxUploadBytes, 25 * 1024 * 1024)
  assert.equal(formatBytes(-1), '0 B')
  assert.equal(formatBytes(Number.NaN), '0 B')
  assert.equal(formatBytes(512), '512 B')
  assert.equal(formatBytes(1536), '1.5 KB')
  assert.equal(formatBytes(2.5 * 1024 * 1024), '2.5 MB')

  const turns = draftTurns([
    { turnId: 10, speaker: 'A', redactedText: '먼저 규정을 안내했어요.', origin: 'STT', maskMode: 'NONE', startMs: 0, endMs: 800 },
    { turnId: 11, speaker: 'B', redactedText: '알겠습니다.', origin: 'STT', maskMode: 'NONE', startMs: 900, endMs: 1400 },
  ])
  assert.equal(turns[0].id, 10)
  const manual = createManualTurn('A')
  manual.redactedText = '이름은 홍길동으로 안내했습니다.'
  assert.equal(redact(manual, 4, 7), true)
  assert.equal(manual.origin, 'MANUAL')
  assert.equal(manual.startMs, null)
  assert.equal(manual.endMs, null)
  turns.push(manual)

  // MANUAL 발언 분할·병합 시 origin=MANUAL 및 null 시각 유지
  assert.equal(splitAt(turns, 2, 10), true)
  assert.equal(turns[2].origin, 'MANUAL')
  assert.equal(turns[3].origin, 'MANUAL')
  assert.equal(turns[3].startMs, null)
  assert.equal(mergeNext(turns, 2), true)
  assert.equal(turns[2].origin, 'MANUAL')
  assert.equal(turns[2].startMs, null)

  // 직접 추가(MANUAL) 발언과 녹취(STT/CORRECTED) 발언은 합치지 못하도록 차단해 출처를 보존한다
  const mixedSttManual = [
    { id: '1', speaker: 'A', redactedText: '환불해 주세요', origin: 'STT', maskMode: 'NONE', startMs: 0, endMs: 400, confidence: 0.9 },
    { id: '2', speaker: 'A', redactedText: '말투가 위협적이었어요', origin: 'MANUAL', maskMode: 'NONE', startMs: null, endMs: null, confidence: null },
  ]
  assert.equal(canMergeNext(mixedSttManual, 0), false)
  assert.equal(mergeNext(mixedSttManual, 0), false)
  assert.equal(mixedSttManual.length, 2)
  assert.equal(mixedSttManual[0].origin, 'STT')
  assert.equal(mixedSttManual[1].origin, 'MANUAL')

  const mixedManualCorrected = [
    { id: '3', speaker: 'A', redactedText: '직접 추가 발언', origin: 'MANUAL', maskMode: 'NONE', startMs: null, endMs: null, confidence: null },
    { id: '4', speaker: 'A', redactedText: '수정한 녹취 발언', origin: 'CORRECTED', maskMode: 'NONE', startMs: 500, endMs: 900, confidence: null },
  ]
  assert.equal(canMergeNext(mixedManualCorrected, 0), false)
  assert.equal(mergeNext(mixedManualCorrected, 0), false)
  assert.equal(mixedManualCorrected.length, 2)

  assert.equal(supplementBody(0, 'A', 'A', '', turns), null)
  assert.equal(supplementBody(3, 'A', 'A', '', turns), null)
  const body = supplementBody(1, 'A', 'A', '관찰한 사실만 기록', turns)
  assert.equal(body.baseVersion, 1)
  assert.equal(body.turns[2].redactedText, '이름은 [가림]으로 안내했습니다.')
  assert.equal(body.turns[2].origin, 'MANUAL')
  assert.equal(body.turns[2].maskMode, 'MANUAL')
  assert.equal(message({ code: 'SUPPLEMENT_LIMIT_REACHED' }), '보완 재분석 가능 횟수(2회)를 모두 사용했어요.')
  assert.equal(message({ code: 'SUPPLEMENT_NOT_ALLOWED' }), '판단 유보 상태에서만 보완할 수 있어요.')
  assert.equal(message({ code: 'SUPPLEMENT_VERSION_MISMATCH' }), '이미 더 최신 대본이 있어요. 최신 기록을 다시 열어 확인해 주세요.')
  assert.equal(message({ code: 'SUPPLEMENT_CONFLICT' }), '같은 보완 요청으로 다른 내용이 전송됐어요. 최신 기록을 다시 열어 확인해 주세요.')
  assert.equal(message({ code: 'ANALYSIS_VERSION_MISMATCH' }), '최신 대본을 다시 확인해 주세요.')
  assert.equal(message({ code: 'INVALID_RECORD_ID' }), '올바른 기록 번호가 아니에요.')
  assert.equal(message({ code: 'INVALID_CURSOR' }), '목록 위치가 올바르지 않아요. 다시 불러와 주세요.')

  const requests = []
  const api = recordApi(9, new AbortController().signal, async (path, req) => {
    requests.push({ path, req })
    if (path.endsWith('/analyses')) {
      return Response.json({ recordId: 42, status: 'COMPLETED' }, { status: 200 })
    }
    return Response.json({ recordId: 42, versionNo: 2, maskState: 'REVIEWED', sessionStatus: 'PENDING_REVIEW' }, { status: 201 })
  })
  const key = crypto.randomUUID()
  const res = await api('/42/supplements', { method: 'POST', body, key })
  assert.equal(res.versionNo, 2)
  assert.equal(requests[0].path, '/api/v1/records/42/supplements')
  assert.equal(requests[0].req.headers['X-Jinsang-Request'], '1')
  assert.equal(requests[0].req.headers['X-Jinsang-Member'], '9')
  assert.equal(requests[0].req.headers['Idempotency-Key'], key)
  assert.equal(JSON.parse(requests[0].req.body).baseVersion, 1)

  const analysed = await api('/42/analyses', { method: 'POST', body: { versionNo: res.versionNo } })
  assert.equal(analysed.status, 'COMPLETED')
  assert.equal(requests[1].path, '/api/v1/records/42/analyses')
  assert.equal(requests[1].req.headers['X-Jinsang-Request'], '1')
  assert.equal(requests[1].req.headers['Content-Type'], 'application/json')
  assert.deepEqual(JSON.parse(requests[1].req.body), { versionNo: 2 })
})

test('보완 한도 도달 후 같은 업로드 응답을 판단 유보로 연다', async () => {
  const capture = captureFrom([new Blob(['a'])], 'audio/webm', new Date().toISOString())
  const api = recordApi(3, new AbortController().signal,
    async () => Response.json({ recordId: 7, status: 'LIMIT_REACHED' }))
  assert.deepEqual(await uploadRecording(api, capture, true), { recordId: 7, status: 'NEEDS_INFO' })
})

test('공백과 메타데이터만 달라진 보완은 막고 중간에 추가한 발언의 순서와 출처를 유지한다', () => {
  const base = { employeeSpeaker: 'A', userSpeaker: 'B', contextRedacted: '가상 상황', utterances: [
    { turnId: 1, speaker: 'A', redactedText: '첫 안내', origin: 'STT', confidence: 0.91 },
    { turnId: 2, speaker: 'B', redactedText: '마지막 문의', origin: 'STT' },
  ] }
  const turns = draftTurns(base.utterances)
  turns[0].redactedText = ' 첫  안내 '
  turns[0].confidence = null
  turns[0].origin = 'CORRECTED'
  const submit = () => supplementBody(1, 'A', 'B', '가상   상황 ', turns, base)
  assert.equal(submit(), null)
  assert.ok(supplementBody(1, 'A', 'A', '가상 상황', turns, base))
  assert.ok(supplementBody(1, 'A', 'B', '새 상황', turns, base))
  assert.equal(insertManualTurn(turns, 1, 'B'), true)
  assert.equal(submit(), null)
  turns[1].redactedText = '중간 문의'
  assert.deepEqual(submit().turns.map(t => t.sourceTurnId), [1, null, 2])
  assert.equal(submit().turns[1].origin, 'MANUAL')
  assert.equal(splitAt(turns, 2, 3), true)
  assert.deepEqual(submit().turns.map(t => t.sourceTurnId), [1, null, 2, 2])
})

test('301개 교차 발언도 검토하며 발언 수와 글자 수 한도를 안내한다', () => {
  const turns = Array.from({ length: maxTurns }, (_, i) => ({ speaker: i % 2 ? 'B' : 'A', redactedText: '예시' }))
  assert.equal(reviewBody('A', 'B', '', turns.slice(0, 301)).turns.length, 301)
  assert.equal(reviewBody('A', 'B', '', turns).turns.length, maxTurns)
  assert.equal(insertManualTurn(turns, 0, 'B'), false)
  assert.equal(splitAt(turns, 0, 1), false)
  assert.equal(reviewBody('A', 'B', '', [...turns, turns[0]]), null)
  assert.match(lengthWarning('', [...turns, turns[0]]), /1,200/)
  assert.match(lengthWarning('', turns.map(t => ({ ...t, redactedText: '가'.repeat(30) }))), /30,000/)
  assert.match(lengthWarning('가'.repeat(2001), turns), /2,000/)
})

test('내 기록 필터 쿼리를 UTC 이상/미만 경계와 상태·판정 조합 규칙에 맞게 생성한다', () => {
  assert.equal(historyQuery(), '')
  assert.equal(historyQuery({ before: 42 }), '?before=42')
  assert.equal(historyQuery({ before: 0 }), null)

  const q = historyQuery({
    fromDate: '2026-12-20',
    untilDate: '2026-12-21',
    status: 'COMPLETED',
    verdict: 'CUSTOMER',
    before: 15,
  })
  const params = new URLSearchParams(q.slice(1))
  assert.equal(params.get('before'), '15')
  assert.equal(params.get('status'), 'COMPLETED')
  assert.equal(params.get('verdict'), 'CUSTOMER')
  assert.equal(params.get('from'), new Date(2026, 11, 20, 0, 0, 0, 0).toISOString())
  assert.equal(params.get('until'), new Date(2026, 11, 22, 0, 0, 0, 0).toISOString())

  assert.equal(historyQuery({ fromDate: '2026-12-22', untilDate: '2026-12-21' }), null)
  assert.equal(historyQuery({ fromDate: '2026-02-31' }), null)
  assert.equal(historyQuery({ fromDate: '0999-01-01' }), null)
  assert.equal(historyQuery({ status: 'FAILED', verdict: 'CUSTOMER' }), null)
  assert.equal(historyQuery({ status: 'UNKNOWN' }), null)
  assert.equal(historyQuery({ verdict: 'UNKNOWN' }), null)
  assert.equal(historyQuery({ verdict: 'NEITHER' }), '?verdict=NEITHER')
  const sameDay = new URLSearchParams(historyQuery({ fromDate: '2026-12-21', untilDate: '2026-12-21' }).slice(1))
  assert.equal(sameDay.get('from'), new Date(2026, 11, 21, 0, 0, 0, 0).toISOString())
  assert.equal(sameDay.get('until'), new Date(2026, 11, 22, 0, 0, 0, 0).toISOString())
  assert.equal(message({ code: 'INVALID_FILTER' }), '조회 조건을 확인해 주세요. 시작일은 종료일과 같거나 이전이어야 해요.')
  assert.match(message({ code: 'RATE_LIMITED' }), /잠시 후/)
  assert.match(message({ code: 'DAILY_LIMIT_REACHED' }), /오늘 이용 가능한 횟수/)
})

test('내 기록 목록 제목은 한 줄 요약이 있으면 우선 표시하고 없으면 상태별 기본 문구를 사용한다', () => {
  assert.equal(
    historyTitle({ status: 'COMPLETED', finalVerdict: 'CUSTOMER', title: '  라떼 환불 반복 요구 상황  ' }),
    '라떼 환불 반복 요구 상황',
  )
  assert.equal(
    historyTitle({ status: 'NEEDS_INFO', title: null }),
    '상황 보완이 필요한 대화',
  )
  assert.equal(
    historyTitle({ status: 'PENDING_REVIEW', title: '' }),
    '대본 검토 대기 중인 대화',
  )
  assert.equal(
    historyTitle({ status: 'PROCESSING', title: null }, { label: '분석 중' }),
    '분석 중인 대화',
  )
  assert.equal(
    historyTitle({ status: 'COMPLETED', finalVerdict: 'NEITHER', title: null }),
    '진상 없음 분석 완료 대화',
  )
})

test('직원(나) 단일 화자 선택 및 결과·대본 나 관점 라벨을 일관되게 처리한다', () => {
  assert.equal(resolveUserRole({ employeeSpeaker: 'A', userSpeaker: 'A' }), 'EMPLOYEE')
  assert.equal(resolveUserRole({ employeeSpeaker: 'A' }), 'EMPLOYEE')
  assert.equal(resolveUserRole({ employeeSpeaker: 'A', userSpeaker: 'UNKNOWN' }), 'EMPLOYEE')
  assert.equal(resolveUserRole({ employeeSpeaker: 'UNKNOWN', userSpeaker: 'A' }), 'EMPLOYEE')
  assert.equal(resolveUserRole(null), 'EMPLOYEE')
  assert.equal(resolveUserRole({ employeeSpeaker: 'A', userSpeaker: 'B' }), 'CUSTOMER')

  const staffSelf = { employeeSpeaker: 'A', userSpeaker: 'A' }
  assert.equal(roleLabel('EMPLOYEE', staffSelf), '직원(나)')
  assert.equal(roleLabel('CUSTOMER', staffSelf), '고객')
  assert.equal(roleLabel('UNKNOWN', staffSelf), '')
  assert.equal(roleLabel(null, staffSelf), '')
  assert.equal(turnSpeakerLabel('A', staffSelf), '직원(나)')
  assert.equal(turnSpeakerLabel('B', staffSelf), '고객')
  assert.equal(turnSpeakerLabel('UNKNOWN', staffSelf), '화자 선택')
  assert.equal(turnSpeakerLabel('A', { employeeSpeaker: 'A' }), '직원(나)')
  assert.equal(turnSpeakerLabel('B', { employeeSpeaker: 'A' }), '고객')
  assert.equal(turnSpeakerLabel('A', { employeeSpeaker: 'UNKNOWN' }), '화자 A')
  assert.equal(turnSpeakerLabel('A', null), '화자 A')
  assert.equal(turnSpeakerLabel('', staffSelf), '화자 선택')

  const legacyCustomerSelf = { employeeSpeaker: 'A', userSpeaker: 'B' }
  assert.equal(roleLabel('EMPLOYEE', legacyCustomerSelf), '직원')
  assert.equal(roleLabel('CUSTOMER', legacyCustomerSelf), '고객(나)')
  assert.equal(turnSpeakerLabel('B', legacyCustomerSelf), '고객(나)')
  assert.equal(turnSpeakerLabel('UNKNOWN', legacyCustomerSelf), '화자 선택')

  const sfc = readFileSync(new URL('../src/records/TranscriptReview.vue', import.meta.url), 'utf8')
  assert.match(sfc, /aria-label="나\(직원\) 화자"/)
  assert.doesNotMatch(sfc, /aria-label="본인 화자"|selectSelfRole|이 중 나는 누구인가요/)
})
