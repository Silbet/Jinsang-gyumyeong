export function draftTurns(utterances) {
  return utterances.map(({ id, turnId, speaker, redactedText, origin, maskMode, startMs, endMs, confidence }) => ({
    id: id ?? turnId ?? crypto.randomUUID(),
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
    speaker,
    redactedText: '',
    origin: 'MANUAL',
    maskMode: 'NONE',
    startMs: null,
    endMs: null,
    confidence: null,
  }
}

export function redact(turn, start, end) {
  if (start == null || end <= start) return false
  turn.redactedText = turn.redactedText.slice(0, start) + '[가림]' + turn.redactedText.slice(end)
  turn.maskMode = 'MANUAL'
  if (turn.origin !== 'MANUAL') turn.origin = 'CORRECTED'
  return true
}

export function splitAt(turns, index, position) {
  const line = turns[index]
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
  if (text.length > 2000) return false
  const manual = line.origin === 'MANUAL'
  const timed = !manual && line.startMs != null && next.endMs != null && next.endMs >= line.startMs
  Object.assign(line, { redactedText: text, startMs: timed ? line.startMs : null, endMs: timed ? next.endMs : null,
    origin: manual ? 'MANUAL' : 'CORRECTED', confidence: null,
    maskMode: [line, next].some(t => t.maskMode === 'MANUAL') ? 'MANUAL' : 'NONE' })
  turns.splice(index + 1, 1)
  return true
}

export function supplementBody(baseVersion, employeeSpeaker, userSpeaker, context, turns) {
  if (!Number.isSafeInteger(baseVersion) || baseVersion < 1 || baseVersion > 2) return null
  const review = reviewBody(employeeSpeaker, userSpeaker, context, turns)
  return review ? { baseVersion, ...review } : null
}

export function reviewBody(employeeSpeaker, userSpeaker, context, turns) {
  const valid = value => value === 'A' || value === 'B'
  if (!valid(employeeSpeaker) || !valid(userSpeaker) || !turns.length || turns.length > 300
    || turns.some(line => !valid(line.speaker) || !line.redactedText.trim() || line.redactedText.length > 2000)
    || new Set(turns.map(line => line.speaker)).size !== 2
    || turns.reduce((size, t) => size + t.redactedText.length, context.length) > 30000) return null
  return { employeeSpeaker, userSpeaker, contextRedacted: context.trim() || null,
    turns: turns.map(({ speaker, redactedText, origin, maskMode, startMs, endMs, confidence }) => ({
      speaker, redactedText: redactedText.trim(), origin, maskMode, startMs, endMs, confidence,
    })) }
}
