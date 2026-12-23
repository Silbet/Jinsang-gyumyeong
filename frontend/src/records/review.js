export const maxTurns = 1200
export const maxText = 2000
export const maxTotal = 30000

export function draftTurns(utterances) {
  return utterances.map(({ id, turnId, speaker, redactedText, origin, maskMode, startMs, endMs, confidence }) => ({
    id: id ?? turnId ?? crypto.randomUUID(),
    sourceTurnId: id ?? turnId ?? null,
    speaker: speaker === 'UNKNOWN' ? '' : speaker,
    redactedText,
    origin,
    maskMode,
    startMs: startMs ?? null,
    endMs: endMs ?? null,
    confidence: confidence ?? null,
  }))
}

export function createManualTurn(speaker = '') {
  return {
    id: crypto.randomUUID(),
    sourceTurnId: null,
    speaker,
    redactedText: '',
    origin: 'MANUAL',
    maskMode: 'NONE',
    startMs: null,
    endMs: null,
    confidence: null,
  }
}

export function insertManualTurn(turns, index, speaker) {
  if (turns.length >= maxTurns || !Number.isInteger(index) || index < 0 || index > turns.length) return false
  turns.splice(index, 0, createManualTurn(speaker))
  return true
}

export function redact(turn, start, end) {
  if (!validRange(turn.redactedText, start, end) || overlapsMaskToken(turn.redactedText, start, end)
      || turn.redactedText.length - (end - start) + 4 > maxText) return false
  turn.redactedText = turn.redactedText.slice(0, start) + '[가림]' + turn.redactedText.slice(end)
  turn.maskMode = 'MANUAL'
  if (turn.origin !== 'MANUAL') turn.origin = 'CORRECTED'
  return true
}

export function splitAt(turns, index, position) {
  if (turns.length >= maxTurns) return false
  const line = turns[index]
  if (!Number.isInteger(position) || position <= 0 || position >= line.redactedText.length) return false
  const token = line.redactedText.lastIndexOf('[가림]', position - 1)
  if (token >= 0 && position < token + 4) return false
  const left = line.redactedText.slice(0, position).trim()
  const right = line.redactedText.slice(position).trim()
  if (!left || !right) return false
  // 분할 지점의 발화 시각을 추정하지 않는다.
  const nextOrigin = line.origin === 'MANUAL' ? 'MANUAL' : 'CORRECTED'
  Object.assign(line, { redactedText: left, origin: nextOrigin, startMs: null, endMs: null, confidence: null })
  turns.splice(index + 1, 0, { ...line, id: crypto.randomUUID(), redactedText: right })
  return true
}

export function canMergeNext(turns, index) {
  const line = turns[index], next = turns[index + 1]
  if (!line || !next || line.speaker !== next.speaker || !line.speaker) return false
  return (line.origin === 'MANUAL') === (next.origin === 'MANUAL')
}

export function mergeNext(turns, index) {
  if (!canMergeNext(turns, index)) return false
  const line = turns[index], next = turns[index + 1]
  const text = (line.redactedText + ' ' + next.redactedText).trim()
  if (text.length > maxText) return false
  const manual = line.origin === 'MANUAL'
  const timed = !manual && line.startMs != null && next.endMs != null && next.endMs >= line.startMs
  Object.assign(line, { redactedText: text, startMs: timed ? line.startMs : null, endMs: timed ? next.endMs : null,
    origin: manual ? 'MANUAL' : 'CORRECTED', confidence: null,
    maskMode: [line, next].some(t => t.maskMode === 'MANUAL') ? 'MANUAL' : 'NONE' })
  turns.splice(index + 1, 1)
  return true
}

const normalized = text => (text ?? '').replace(/\s+/gu, ' ').trim()

export function unchanged(base, employee, self, context, turns) {
  return employee === base.employeeSpeaker && self === base.userSpeaker &&
    normalized(context) === normalized(base.contextRedacted) && turns.length === base.utterances.length &&
    turns.every((turn, i) => turn.speaker === base.utterances[i].speaker &&
      normalized(turn.redactedText) === normalized(base.utterances[i].redactedText))
}

export function lengthWarning(context, turns) {
  if (turns.length > maxTurns) return '발언은 1,200개까지 검토할 수 있어요.'
  if (context.length > maxText) return '상황 설명은 2,000자까지 적을 수 있어요.'
  const long = turns.findIndex(t => t.redactedText.length > maxText)
  if (long !== -1) return (long + 1) + '번 발언을 2,000자 이내로 나눠 주세요.'
  if (turns.reduce((size, t) => size + t.redactedText.length, context.length) > maxTotal) {
    return '발언과 상황 설명을 합쳐 30,000자까지 검토할 수 있어요.'
  }
  return ''
}

export function reviewMetrics(context, turns) {
  const contextChars = (context ?? '').length
  const totalChars = turns.reduce((size, t) => size + (t.redactedText ?? '').length, contextChars)
  const turnCount = turns.length
  const overLimit = turnCount > maxTurns || contextChars > maxText || totalChars > maxTotal
    || turns.some(t => (t.redactedText ?? '').length > maxText)
  const nearLimit = !overLimit && (
    turnCount >= Math.floor(maxTurns * 0.85)
    || totalChars >= Math.floor(maxTotal * 0.85)
    || contextChars >= Math.floor(maxText * 0.85)
    || turns.some(t => (t.redactedText ?? '').length >= Math.floor(maxText * 0.85))
  )
  return { turnCount, maxTurns, totalChars, maxTotal, contextChars, maxText, nearLimit, overLimit }
}

export function removeTurn(turns, index) {
  if (turns.length <= 1 || !Number.isInteger(index) || index < 0 || index >= turns.length) return null
  const [turn] = turns.splice(index, 1)
  return { index, turn }
}

export function restoreTurn(turns, deleted) {
  if (!deleted?.turn || turns.length >= maxTurns) return false
  const pos = Math.max(0, Math.min(deleted.index, turns.length))
  turns.splice(pos, 0, deleted.turn)
  return true
}

export function supplementBody(baseVersion, employeeSpeaker, userSpeaker, context, turns, base) {
  if (base && unchanged(base, employeeSpeaker, userSpeaker, context, turns)) return null
  if (!Number.isSafeInteger(baseVersion) || baseVersion < 1 || baseVersion > 2) return null
  const review = reviewBody(employeeSpeaker, userSpeaker, context, turns)
  return review ? { baseVersion, ...review } : null
}

export function evidenceWarning(turns) {
  const missing = ['A', 'B'].some(speaker => turns.some(t => t.speaker === speaker)
    && !turns.some(t => t.speaker === speaker && t.origin !== 'MANUAL'))
  return missing ? '두 화자 모두 녹음에서 나온 발언이 한 개 이상 필요해요. 직접 추가한 발언은 근거로 쓸 수 없어요.' : ''
}

export function reviewBody(employeeSpeaker, userSpeaker, context, turns) {
  const valid = value => value === 'A' || value === 'B'
  if (!valid(employeeSpeaker) || !valid(userSpeaker) || !turns.length || evidenceWarning(turns) || lengthWarning(context, turns)
    || turns.some(line => !valid(line.speaker) || !line.redactedText.trim())
    || new Set(turns.map(line => line.speaker)).size !== 2) return null
  return { employeeSpeaker, userSpeaker, contextRedacted: context.trim() || null,
    turns: turns.map(({ sourceTurnId, speaker, redactedText, origin, maskMode, startMs, endMs, confidence }) => ({
      sourceTurnId,
      speaker, redactedText: redactedText.trim(), origin, maskMode, startMs, endMs, confidence,
    })) }
}

// 검토 화면에서만 유지하며 서버 요청에는 포함하지 않는다.
export function maskSelection(history, turn, start, end) {
  const before = { redactedText: turn.redactedText, origin: turn.origin, maskMode: turn.maskMode }
  if (!redact(turn, start, end)) return false
  const stack = history.get(turn.id) ?? []
  stack.push({ before, after: turn.redactedText })
  history.set(turn.id, stack.slice(-30))
  return true
}

export function undoMask(history, turn) {
  const stack = history.get(turn.id)
  if (!stack?.length || stack.at(-1).after !== turn.redactedText) return false
  Object.assign(turn, stack.pop().before)
  if (!stack.length) history.delete(turn.id)
  return true
}

export function overlapsMaskToken(text, start, end) {
  if (typeof text !== 'string' || !validRange(text, start, end)) return false
  let pos = text.indexOf('[가림]')
  while (pos !== -1) {
    if (start < pos + 4 && end > pos) return true
    pos = text.indexOf('[가림]', pos + 4)
  }
  return false
}

function replaceOutsideMasks(text, target) {
  const segments = text.split('[가림]')
  let hits = 0
  const next = segments.map(segment => {
    const parts = segment.split(target)
    hits += parts.length - 1
    return parts.join('[가림]')
  }).join('[가림]')
  return { next, hits }
}

// 사용자가 직접 선택한 문구와 정확히 일치하는 부분만 기존 [가림] 토큰 밖에서 일괄 가림 처리한다.
export function maskAllOccurrences(history, turns, target, context = '') {
  if (typeof target !== 'string' || target.trim().length < 2) return { ok: false, reason: 'SHORT' }
  if (target.includes('[가림]')) return { ok: false, reason: 'ALREADY_MASKED' }
  const safeContext = context ?? ''
  const contextResult = replaceOutsideMasks(safeContext, target)
  const contextHits = contextResult.hits
  const nextContext = contextHits > 0 ? contextResult.next : safeContext
  if (nextContext.length > maxText) return { ok: false, reason: 'TOO_LONG' }

  const planned = []
  let turnHits = 0
  let nextTotal = nextContext.length
  for (const turn of turns) {
    const result = replaceOutsideMasks(turn.redactedText, target)
    if (result.hits > 0) {
      if (result.next.length > maxText) return { ok: false, reason: 'TOO_LONG' }
      planned.push({ turn, nextText: result.next, hits: result.hits })
      turnHits += result.hits
      nextTotal += result.next.length
    } else {
      nextTotal += turn.redactedText.length
    }
  }
  if (turnHits + contextHits === 0) return { ok: false, reason: 'NO_MATCH' }
  if (nextTotal > maxTotal) return { ok: false, reason: 'TOO_LONG' }

  const entries = []
  for (const { turn, nextText } of planned) {
    const before = { redactedText: turn.redactedText, origin: turn.origin, maskMode: turn.maskMode }
    turn.redactedText = nextText
    turn.maskMode = 'MANUAL'
    if (turn.origin !== 'MANUAL') turn.origin = 'CORRECTED'
    const stack = history.get(turn.id) ?? []
    stack.push({ before, after: nextText })
    history.set(turn.id, stack.slice(-30))
    entries.push({ turnId: turn.id, before, after: nextText })
  }
  return {
    ok: true,
    totalHits: turnHits + contextHits,
    turnHits,
    affectedTurns: planned.length,
    contextHits,
    nextContext,
    batch: {
      entries,
      contextBefore: contextHits > 0 ? safeContext : null,
      contextAfter: contextHits > 0 ? nextContext : null,
    },
  }
}

export function undoBatchMask(history, turns, batch, currentContext = '') {
  if (!batch) return { restoredTurns: 0, restoredContext: false, nextContext: currentContext }
  const byId = new Map(turns.map(t => [t.id, t]))
  let restoredTurns = 0
  for (const entry of batch.entries ?? []) {
    const turn = byId.get(entry.turnId)
    if (!turn || turn.redactedText !== entry.after) continue
    const stack = history.get(turn.id)
    if (stack?.length && stack.at(-1).after === entry.after) {
      Object.assign(turn, stack.pop().before)
      if (!stack.length) history.delete(turn.id)
    } else {
      Object.assign(turn, entry.before)
    }
    restoredTurns++
  }
  const restoredContext = batch.contextAfter !== null && currentContext === batch.contextAfter
  const nextContext = restoredContext ? batch.contextBefore : currentContext
  return { restoredTurns, restoredContext, nextContext }
}

export function separateSpeech(turns, index, start, end) {
  const turn = turns[index]
  if (!turn?.speaker || turns.length >= maxTurns || !validRange(turn.redactedText, start, end)) return false
  const selected = turn.redactedText.slice(start, end).trim()
  if (overlapsMaskToken(turn.redactedText, start, end)) return false
  const left = turn.redactedText.slice(0, start)
  const right = turn.redactedText.slice(end)
  const rest = (left.trimEnd() + (/\s$/.test(left) || /^\s/.test(right) ? ' ' : '') + right.trimStart()).trim()
  if (!selected || !rest) return false
  const origin = turn.origin === 'MANUAL' ? 'MANUAL' : 'CORRECTED'
  Object.assign(turn, { redactedText: rest, origin, confidence: null })
  turns.splice(left.trim() ? index + 1 : index, 0, { ...turn, id: crypto.randomUUID(), redactedText: selected,
    speaker: turn.speaker === 'A' ? 'B' : 'A' })
  return true
}

function validRange(text, start, end) {
  return Number.isInteger(start) && Number.isInteger(end) && start >= 0 && start < end && end <= text.length
}

export function overlapsPrevious(turns, index) {
  const a = turns[index - 1], b = turns[index]
  return !!(a?.speaker && b?.speaker && a.speaker !== b.speaker &&
    [a.startMs, a.endMs, b.startMs, b.endMs].every(Number.isFinite) &&
    Math.max(a.startMs, b.startMs) < Math.min(a.endMs, b.endMs))
}
