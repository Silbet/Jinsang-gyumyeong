import { clock } from './capture.js'
import { levels, verdicts } from './api.js'

const koShort = new Intl.DateTimeFormat('ko-KR', {
  month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
})
const koFull = new Intl.DateTimeFormat('ko-KR', {
  year: 'numeric', month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
})

export function formatKoreanDateTime(iso, withYear = false) {
  if (typeof iso !== 'string' || !iso) return '시각 정보 없음'
  const d = new Date(iso)
  if (!Number.isFinite(d.getTime())) return '시각 정보 없음'
  const parts = Object.fromEntries((withYear ? koFull : koShort).formatToParts(d).map(p => [p.type, p.value]))
  const head = withYear ? `${parts.year}년 ${parts.month}월 ${parts.day}일` : `${parts.month}월 ${parts.day}일`
  return `${head} ${parts.hour}시 ${parts.minute}분`
}

export function formatUtteranceTime(startMs, endMs, origin) {
  if (Number.isFinite(startMs) && Number.isFinite(endMs)) return `${clock(startMs)} ~ ${clock(endMs)}`
  if (Number.isFinite(startMs)) return clock(startMs)
  return origin === 'MANUAL' ? '시각 없음 (직접 추가)' : '시각 정보 없음'
}

export function originTag(origin) {
  if (origin === 'MANUAL') return '직접 추가 (녹취 원문 아님)'
  if (origin === 'CORRECTED') return '수정된 발언'
  return '실제 발언 (녹음 대본)'
}

export function roleLabel(role) {
  return role === 'EMPLOYEE' ? '직원' : '고객'
}

export function formatReportText(report) {
  if (!report) return ''
  let sectionNo = 1
  const lines = [
    '고객 응대 상황 보고서',
    '========================================',
    `기록 번호: #${report.recordId} (검토 대본 v${report.transcriptVersion})`,
    `발생 일시: ${formatKoreanDateTime(report.occurredAt, true)}`,
    `작성 일시: ${formatKoreanDateTime(report.generatedAt, true)}`,
    `발생 유형 [AI 참고 분류]: ${(report.incidentTypes || []).join(', ')}`,
    report.reportStatus === 'FINAL'
      ? `판정 참고 [AI 해석]: ${verdicts[report.verdict] || report.verdict} (직원: ${levels[report.employeeLevel] || '-'} / 고객: ${levels[report.customerLevel] || '-'})`
      : '판정 상태: 판단 유보 (추가 확인 필요)',
    '',
    `${sectionNo++}. 사건 요약 [AI 참고 해석]`,
    report.aiSummary || '-',
    '',
    `${sectionNo++}. 주요 발언 및 발생 시각 [실제 확인 발언]`,
  ]
  for (const item of report.keyUtterances || []) {
    lines.push(`- [${formatUtteranceTime(item.startMs, item.endMs, item.origin)}] ${roleLabel(item.role)} (${originTag(item.origin)}): "${item.redactedText}"`)
    if (item.aiReasons?.length) {
      lines.push(`  · AI 참고 해석: ${item.aiReasons.join(' / ')}`)
    }
  }
  lines.push('', `${sectionNo++}. 직원의 대응 내용 [실제 확인 발언]`)
  if (report.employeeResponses?.length) {
    for (const item of report.employeeResponses) {
      lines.push(`- [${formatUtteranceTime(item.startMs, item.endMs, item.origin)}] (${originTag(item.origin)}): "${item.redactedText}"`)
    }
  } else {
    lines.push('- 확인된 직원 발언이 없어요.')
  }
  if (report.userContextNote) {
    lines.push('', `${sectionNo++}. 사용자 추가 상황 설명 [녹취 원문 아님]`, report.userContextNote)
  }
  lines.push('', `${sectionNo++}. 추가 확인이 필요한 사항`)
  for (const check of report.followUpChecks || []) {
    lines.push(`- ${check}`)
  }
  if (report.aiAdvice) {
    lines.push('', `${sectionNo++}. 대응 참고 가이드 [AI 참고 해석]`, report.aiAdvice)
  }
  lines.push('', `※ ${report.disclaimer || 'AI 해석은 참고용이며 법적 판단을 대신하지 않아요.'}`)
  return lines.join('\n')
}

/**
 * Pure zero-dependency PDF 1.4 binary builder from JPEG-encoded A4 page buffers.
 * Each page: { jpegBytes: Uint8Array, widthPx: number, heightPx: number }
 */
export function buildPdfFromJpegPages(pages) {
  if (!Array.isArray(pages) || !pages.length) throw new Error('At least one PDF page is required')
  const encoder = new TextEncoder()
  const chunks = []
  let byteLength = 0
  const pushText = str => {
    const bytes = encoder.encode(str)
    chunks.push(bytes)
    byteLength += bytes.length
  }
  const pushBytes = bytes => {
    chunks.push(bytes)
    byteLength += bytes.length
  }

  // Page A4 dimensions in PDF points (72 DPI)
  const pageW = 595.28
  const pageH = 841.89
  const offsets = [0]
  const totalObjects = 2 + pages.length * 3

  pushText('%PDF-1.4\n%\xE2\xE3\xCF\xD3\n')

  // Object 1: Catalog
  offsets.push(byteLength)
  pushText('1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n')

  // Object 2: Pages tree
  const kidRefs = pages.map((_, i) => `${3 + i * 3} 0 R`).join(' ')
  offsets.push(byteLength)
  pushText(`2 0 obj\n<< /Type /Pages /Kids [ ${kidRefs} ] /Count ${pages.length} >>\nendobj\n`)

  for (let i = 0; i < pages.length; i++) {
    const { jpegBytes, widthPx, heightPx } = pages[i]
    if (!(jpegBytes instanceof Uint8Array) || !jpegBytes.length || widthPx <= 0 || heightPx <= 0) {
      throw new Error('Invalid JPEG page data')
    }
    const pageObj = 3 + i * 3
    const imgObj = pageObj + 1
    const contentObj = pageObj + 2

    // Page object
    offsets.push(byteLength)
    pushText(
      `${pageObj} 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${pageW.toFixed(2)} ${pageH.toFixed(2)}]`
      + ` /Resources << /XObject << /Im${i} ${imgObj} 0 R >> >> /Contents ${contentObj} 0 R >>\nendobj\n`
    )

    // Image XObject
    offsets.push(byteLength)
    pushText(
      `${imgObj} 0 obj\n<< /Type /XObject /Subtype /Image /Width ${Math.round(widthPx)} /Height ${Math.round(heightPx)}`
      + ` /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpegBytes.length} >>\nstream\n`
    )
    pushBytes(jpegBytes)
    pushText('\nendstream\nendobj\n')

    // Content stream drawing the full A4 image
    const drawCmd = `q\n${pageW.toFixed(2)} 0 0 ${pageH.toFixed(2)} 0 0 cm\n/Im${i} Do\nQ\n`
    const drawBytes = encoder.encode(drawCmd)
    offsets.push(byteLength)
    pushText(`${contentObj} 0 obj\n<< /Length ${drawBytes.length} >>\nstream\n`)
    pushBytes(drawBytes)
    pushText('endstream\nendobj\n')
  }

  const xrefOffset = byteLength
  pushText(`xref\n0 ${totalObjects + 1}\n`)
  pushText('0000000000 65535 f \n')
  for (let i = 1; i <= totalObjects; i++) {
    pushText(`${String(offsets[i]).padStart(10, '0')} 00000 n \n`)
  }
  pushText(`trailer\n<< /Size ${totalObjects + 1} /Root 1 0 R >>\nstartxref\n${xrefOffset}\n%%EOF\n`)

  const out = new Uint8Array(byteLength)
  let cursor = 0
  for (const part of chunks) {
    out.set(part, cursor)
    cursor += part.length
  }
  return out
}

function wrapText(ctx, text, maxWidth) {
  const result = []
  const paragraphs = String(text ?? '').split('\n')
  for (const para of paragraphs) {
    if (!para.trim()) {
      result.push('')
      continue
    }
    let line = ''
    for (const ch of para) {
      const next = line + ch
      if (ctx.measureText(next).width > maxWidth && line) {
        result.push(line)
        line = ch === ' ' ? '' : ch
      } else {
        line = next
      }
    }
    if (line) result.push(line)
  }
  return result
}

function fillRoundRect(c, x, y, w, h, r) {
  c.beginPath()
  if (typeof c.roundRect === 'function') {
    c.roundRect(x, y, w, h, r)
  } else {
    const radius = Math.min(r, w / 2, h / 2)
    c.moveTo(x + radius, y)
    c.arcTo(x + w, y, x + w, y + h, radius)
    c.arcTo(x + w, y + h, x, y + h, radius)
    c.arcTo(x, y + h, x, y, radius)
    c.arcTo(x, y, x + w, y, radius)
    c.closePath()
  }
  c.fill()
}

async function canvasToJpegBytes(canvas) {
  const blob = await new Promise((resolve, reject) => {
    canvas.toBlob(b => (b ? resolve(b) : reject(new Error('Canvas export failed'))), 'image/jpeg', 0.92)
  })
  return new Uint8Array(await blob.arrayBuffer())
}

export async function renderReportToPdfBlob(report) {
  if (document.fonts?.ready) await document.fonts.ready
  const W = 1240
  const H = 1754
  const M = 84
  const CONTENT_W = W - M * 2
  const BOTTOM = H - 126
  const FONT = '"Pretendard Variable", Pretendard, "Malgun Gothic", -apple-system, sans-serif'

  const canvases = []
  let ctx, y

  const newPage = () => {
    const canvas = document.createElement('canvas')
    canvas.width = W
    canvas.height = H
    const c = canvas.getContext('2d')
    if (!c) throw new Error('Canvas 2D context unavailable')
    c.fillStyle = '#FFFFFF'
    c.fillRect(0, 0, W, H)
    canvases.push(canvas)
    ctx = c
    y = M
  }

  const ensureSpace = needed => {
    if (y + needed > BOTTOM) newPage()
  }

  const drawRule = (gapTop = 14, gapBottom = 22) => {
    y += gapTop
    ensureSpace(gapBottom + 4)
    ctx.fillStyle = 'rgba(20, 20, 22, 0.12)'
    ctx.fillRect(M, y, CONTENT_W, 2)
    y += gapBottom
  }

  const drawBadge = (label, bg, ink, x = M, topY = y) => {
    ctx.font = `700 20px ${FONT}`
    const w = ctx.measureText(label).width + 26
    ctx.fillStyle = bg
    fillRoundRect(ctx, x, topY - 22, w, 32, 16)
    ctx.fillStyle = ink
    ctx.fillText(label, x + 13, topY + 1)
    return w
  }

  const drawSectionTitle = (title, tag, tagBg, tagInk) => {
    ensureSpace(88)
    ctx.font = `800 28px ${FONT}`
    ctx.fillStyle = '#141416'
    ctx.fillText(title, M, y)
    if (tag) {
      const tw = ctx.measureText(title).width
      drawBadge(tag, tagBg, tagInk, M + tw + 16, y - 2)
    }
    y += 42
  }

  const drawParagraph = (text, {
    size = 23, weight = 500, color = '#52525B', lineH = 36, indent = 0, barColor = null,
  } = {}) => {
    const fontSpec = `${weight} ${size}px ${FONT}`
    ctx.font = fontSpec
    const lines = wrapText(ctx, text, CONTENT_W - indent)
    for (const line of lines) {
      ensureSpace(lineH)
      if (barColor) {
        ctx.fillStyle = barColor
        ctx.fillRect(M, y - size + 3, 5, lineH)
      }
      ctx.font = fontSpec
      ctx.fillStyle = color
      ctx.fillText(line, M + indent, y)
      y += lineH
    }
  }

  newPage()

  // Header
  ctx.fillStyle = report.safetyMode ? '#B91C1C' : '#FF5C39'
  ctx.fillRect(M, y - 8, 56, 6)
  y += 28
  ctx.font = `700 21px ${FONT}`
  ctx.fillStyle = report.safetyMode ? '#B91C1C' : '#8E8E98'
  ctx.fillText(report.safetyMode ? '진상규명 · 안전 우선 사건 보고서' : '진상규명 · 고객 응대 상황 보고서', M, y)
  y += 46
  ctx.font = `800 44px ${FONT}`
  ctx.fillStyle = '#141416'
  ctx.fillText('고객 응대 상황 보고서', M, y)
  y += 38
  ctx.font = `500 20px ${FONT}`
  ctx.fillStyle = '#8E8E98'
  ctx.fillText(
    `기록 #${report.recordId} · 검토 대본 v${report.transcriptVersion} · 작성 ${formatKoreanDateTime(report.generatedAt, true)}`,
    M, y
  )
  y += 20
  drawRule(16, 28)

  if (report.safetyMode) {
    const bannerFont = `700 22px ${FONT}`
    ctx.font = bannerFont
    const bannerLines = wrapText(
      ctx,
      '안전 우선 안내: 위협·심각 표현이 감지돼 현장 안전 확보 및 공식 절차 확인이 먼저 필요해요.',
      CONTENT_W - 44
    )
    const bannerH = 26 + bannerLines.length * 32 + 16
    ensureSpace(bannerH + 16)
    ctx.fillStyle = 'rgba(185, 28, 28, 0.08)'
    fillRoundRect(ctx, M, y - 22, CONTENT_W, bannerH, 16)
    ctx.font = bannerFont
    ctx.fillStyle = '#B91C1C'
    bannerLines.forEach((line, idx) => {
      ctx.fillText(line, M + 22, y + 12 + idx * 32)
    })
    y += bannerH + 10
  }

  // Metadata rows
  const metaRows = [
    ['발생 일시', formatKoreanDateTime(report.occurredAt, true)],
    ['발생 유형 (AI 참고)', (report.incidentTypes || []).join(' · ')],
    [
      '판정 참고 (AI 해석)',
      report.reportStatus === 'FINAL'
        ? `${verdicts[report.verdict] || report.verdict} (직원 ${levels[report.employeeLevel] || '-'} · 고객 ${levels[report.customerLevel] || '-'})`
        : '판단 유보 (추가 확인 필요)',
    ],
  ]
  for (const [label, value] of metaRows) {
    ensureSpace(44)
    ctx.font = `700 22px ${FONT}`
    ctx.fillStyle = '#8E8E98'
    ctx.fillText(label, M, y)
    const valueFont = `700 23px ${FONT}`
    ctx.font = valueFont
    const wrapped = wrapText(ctx, value, CONTENT_W - 240)
    for (let idx = 0; idx < wrapped.length; idx++) {
      if (idx > 0) {
        y += 34
        ensureSpace(34)
      }
      ctx.font = valueFont
      ctx.fillStyle = '#141416'
      ctx.fillText(wrapped[idx], M + 240, y)
    }
    y += 42
  }
  drawRule(8, 34)

  let sectionNo = 1

  // 1. Summary
  drawSectionTitle(`${sectionNo++}. 사건 요약`, 'AI 참고 해석', '#F7F7F9', '#52525B')
  drawParagraph(report.aiSummary || '-', { size: 24, weight: 600, color: '#141416', lineH: 38 })
  drawRule(16, 34)

  // 2. Key Utterances
  drawSectionTitle(`${sectionNo++}. 주요 발언 및 발생 시각`, '실제 확인 발언', 'rgba(20, 20, 22, 0.06)', '#141416')
  const accentBar = report.safetyMode ? '#B91C1C' : '#FF5C39'
  for (const u of report.keyUtterances || []) {
    ensureSpace(120)
    const timeText = formatUtteranceTime(u.startMs, u.endMs, u.origin)
    ctx.font = `700 21px ${FONT}`
    ctx.fillStyle = '#141416'
    const header = `${roleLabel(u.role)} · ${timeText}`
    ctx.fillText(header, M, y)
    const hw = ctx.measureText(header).width
    const isManual = u.origin === 'MANUAL'
    drawBadge(originTag(u.origin), isManual ? 'rgba(255, 92, 57, 0.12)' : '#F7F7F9', isManual ? '#D9381E' : '#52525B', M + hw + 14, y - 2)
    y += 34

    drawParagraph(`“${u.redactedText}”`, {
      size: 23, weight: 600, color: '#141416', lineH: 35, indent: 22, barColor: accentBar,
    })

    if (u.aiReasons?.length) {
      drawParagraph(`AI 참고 해석: ${u.aiReasons.join(' / ')}`, { size: 20, weight: 500, color: '#8E8E98', lineH: 30, indent: 22 })
    }
    y += 14
  }
  drawRule(8, 34)

  // 3. Employee Responses
  drawSectionTitle(`${sectionNo++}. 직원의 대응 내용`, '실제 확인 발언', 'rgba(20, 20, 22, 0.06)', '#141416')
  if (report.employeeResponses?.length) {
    for (const r of report.employeeResponses) {
      ensureSpace(80)
      drawParagraph(
        `[${formatUtteranceTime(r.startMs, r.endMs, r.origin)} · ${originTag(r.origin)}] “${r.redactedText}”`,
        { size: 22, weight: 500, color: '#141416', lineH: 34, indent: 10 }
      )
      y += 6
    }
  } else {
    drawParagraph('확인된 직원 발언이 없어요.', { size: 22, color: '#8E8E98' })
  }

  if (report.userContextNote) {
    drawRule(14, 34)
    drawSectionTitle(`${sectionNo++}. 사용자 추가 상황 설명`, '녹취 원문 아님', 'rgba(255, 92, 57, 0.11)', '#D9381E')
    drawParagraph(report.userContextNote, { size: 22, color: '#52525B', lineH: 34 })
  }

  drawRule(14, 34)
  drawSectionTitle(`${sectionNo++}. 추가 확인이 필요한 사항`, '점검 목록', '#F7F7F9', '#52525B')
  for (const check of report.followUpChecks || []) {
    drawParagraph(`• ${check}`, { size: 22, color: '#52525B', lineH: 34, indent: 8 })
    y += 6
  }

  if (report.aiAdvice) {
    drawRule(14, 34)
    drawSectionTitle(`${sectionNo++}. 대응 참고 가이드`, 'AI 참고 해석', '#F7F7F9', '#52525B')
    drawParagraph(report.aiAdvice, { size: 22, color: '#52525B', lineH: 34 })
  }

  // Footer page numbers & wrapped disclaimer on every page
  const total = canvases.length
  const disclaimerText = report.disclaimer || 'AI 해석은 참고용이며 법적 판단을 대신하지 않아요.'
  for (let i = 0; i < total; i++) {
    const c = canvases[i].getContext('2d')
    c.fillStyle = 'rgba(20, 20, 22, 0.10)'
    c.fillRect(M, H - 104, CONTENT_W, 1)
    c.font = `500 17px ${FONT}`
    c.fillStyle = '#8E8E98'
    const footerLines = wrapText(c, disclaimerText, CONTENT_W - 110).slice(0, 2)
    footerLines.forEach((line, idx) => {
      c.fillText(line, M, H - 72 + idx * 24)
    })
    const pageLabel = `${i + 1} / ${total}`
    const pw = c.measureText(pageLabel).width
    c.fillText(pageLabel, W - M - pw, H - 72)
  }

  const pages = []
  for (const canvas of canvases) {
    pages.push({ jpegBytes: await canvasToJpegBytes(canvas), widthPx: canvas.width, heightPx: canvas.height })
  }
  const pdfBytes = buildPdfFromJpegPages(pages)
  return new Blob([pdfBytes], { type: 'application/pdf' })
}

export async function downloadReportPdf(report) {
  const blob = await renderReportToPdfBlob(report)
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `고객응대_사건보고서_${report.recordId}.pdf`
  document.body.append(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(url), 60000)
}
