export function draftTurns(utterances) {
  return utterances.map(({ id, speaker, redactedText, origin, maskMode, startMs, endMs, confidence }) => ({
    id, speaker: speaker === 'UNKNOWN' ? '' : speaker, redactedText, origin, maskMode, startMs, endMs, confidence,
  }))
}

export function redact(turn, start, end) {
  if (start == null || end <= start) return false
  turn.redactedText = turn.redactedText.slice(0, start) + '[가림]' + turn.redactedText.slice(end)
  turn.maskMode = 'MANUAL'
  turn.origin = 'CORRECTED'
  return true
}

export function splitAt(turns, index, position) {
  const line = turns[index]
  const left = line.redactedText.slice(0, position).trim()
  const right = line.redactedText.slice(position).trim()
  if (!left || !right) return false
  // 분할 지점의 발화 시각을 추정하지 않는다.
  Object.assign(line, { redactedText: left, origin: 'CORRECTED', startMs: null, endMs: null, confidence: null })
  turns.splice(index + 1, 0, { ...line, id: crypto.randomUUID(), redactedText: right })
  return true
}

export function mergeNext(turns, index) {
  const line = turns[index], next = turns[index + 1]
  if (!next || line.speaker !== next.speaker || !line.speaker) return false
  const text = (line.redactedText + ' ' + next.redactedText).trim()
  if (text.length > 2000) return false
  const timed = line.startMs != null && next.endMs != null && next.endMs >= line.startMs
  Object.assign(line, { redactedText: text, startMs: timed ? line.startMs : null, endMs: timed ? next.endMs : null,
    origin: 'CORRECTED', confidence: null, maskMode: [line, next].some(t => t.maskMode === 'MANUAL') ? 'MANUAL' : 'NONE' })
  turns.splice(index + 1, 1)
  return true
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
