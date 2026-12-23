import test from 'node:test'
import assert from 'node:assert/strict'
import {
  buildPdfFromJpegPages, formatKoreanDateTime, formatReportText, formatUtteranceTime, originTag,
} from '../src/records/reportPdf.js'

test('formats Korean report timestamps and utterance ranges clearly', () => {
  assert.match(formatKoreanDateTime('2026-12-23T05:32:00Z', false), /\d{1,2}월 \d{1,2}일 \d{2}시 \d{2}분/)
  assert.match(formatKoreanDateTime('2026-12-23T05:32:00Z', true), /2026년 \d{1,2}월 \d{1,2}일 \d{2}시 \d{2}분/)
  assert.doesNotMatch(formatKoreanDateTime('2026-12-22T15:05:00Z', false), /24시/)
  assert.equal(formatKoreanDateTime('invalid'), '시각 정보 없음')
  assert.equal(formatUtteranceTime(65000, 72000, 'STT'), '01:05 ~ 01:12')
  assert.equal(formatUtteranceTime(null, null, 'MANUAL'), '시각 없음 (직접 추가)')
  assert.equal(originTag('MANUAL'), '직접 추가 (녹취 원문 아님)')
})

test('keeps sequential section numbering when optional sections are absent and handles DEFERRED status', () => {
  const text = formatReportText({
    recordId: 9,
    transcriptVersion: 2,
    occurredAt: '2026-12-23T05:32:00Z',
    generatedAt: '2026-12-23T06:00:00Z',
    reportStatus: 'DEFERRED',
    verdict: null,
    incidentTypes: ['판단 유보 (추가 확인 후 유형 확정)'],
    aiSummary: '앞선 안내 내용이 부족해 결론을 유보했어요.',
    keyUtterances: [],
    employeeResponses: [],
    userContextNote: null,
    followUpChecks: ['이전 할인 안내 여부를 확인해 주세요.'],
    disclaimer: 'AI 해석은 참고 자료예요.',
  })
  assert.match(text, /판정 상태: 판단 유보/)
  assert.match(text, /3\. 직원의 대응 내용 \[실제 확인 발언\]/)
  assert.match(text, /4\. 추가 확인이 필요한 사항/)
  assert.doesNotMatch(text, /5\. 추가 확인이 필요한 사항/)
})

test('formats report text with explicit separation between verified utterances and AI interpretation', () => {
  const text = formatReportText({
    recordId: 42,
    transcriptVersion: 1,
    occurredAt: '2026-12-23T05:32:00Z',
    generatedAt: '2026-12-23T06:00:00Z',
    reportStatus: 'FINAL',
    verdict: 'CUSTOMER',
    employeeLevel: 'NONE',
    customerLevel: 'CAUTION',
    incidentTypes: ['보상·특혜 압박', '폭언·모욕'],
    aiSummary: '환불 과정에서 고객의 반복 폭언이 확인되었어요.',
    keyUtterances: [
      {
        turnId: 1, seqNo: 1, role: 'CUSTOMER', startMs: 1000, endMs: 4000,
        redactedText: '당장 환불해 주세요.', origin: 'STT', aiReasons: ['특혜 요구 압박'],
      },
    ],
    employeeResponses: [
      { turnId: 2, seqNo: 2, startMs: 5000, endMs: 8000, redactedText: '규정 확인 후 안내드릴게요.', origin: 'STT' },
    ],
    userContextNote: '매장 마감 직전 상황',
    followUpChecks: ['CCTV와 결제 기록을 함께 확인해 주세요.'],
    disclaimer: 'AI 해석은 참고 자료예요.',
  })
  assert.match(text, /고객 응대 상황 보고서/)
  assert.match(text, /발생 유형 \[AI 참고 분류\]: 보상·특혜 압박, 폭언·모욕/)
  assert.match(text, /1\. 사건 요약 \[AI 참고 해석\]/)
  assert.match(text, /2\. 주요 발언 및 발생 시각 \[실제 확인 발언\]/)
  assert.match(text, /AI 참고 해석: 특혜 요구 압박/)
  assert.match(text, /3\. 직원의 대응 내용 \[실제 확인 발언\]/)
  assert.match(text, /4\. 사용자 추가 상황 설명 \[녹취 원문 아님\]/)
  assert.match(text, /5\. 추가 확인이 필요한 사항/)
  assert.match(text, /AI 해석은 참고 자료예요\./)
})

test('builds valid multi-page PDF 1.4 binary with exact xref byte offsets', () => {
  const fakeJpeg1 = new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46, 0xff, 0xd9])
  const fakeJpeg2 = new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0xff, 0xd9])
  const pdf = buildPdfFromJpegPages([
    { jpegBytes: fakeJpeg1, widthPx: 1240, heightPx: 1754 },
    { jpegBytes: fakeJpeg2, widthPx: 1240, heightPx: 1754 },
  ])
  const text = new TextDecoder('latin1').decode(pdf)
  assert.ok(text.startsWith('%PDF-1.4\n'))
  assert.ok(text.includes('/Count 2'))
  assert.ok(text.includes('/Filter /DCTDecode'))
  assert.ok(text.endsWith('%%EOF\n'))

  const startXrefMatch = /startxref\n(\d+)\n%%EOF\n$/.exec(text)
  assert.ok(startXrefMatch)
  const xrefPos = Number(startXrefMatch[1])
  assert.equal(text.slice(xrefPos, xrefPos + 5), 'xref\n')
  assert.throws(() => buildPdfFromJpegPages([]))
})
