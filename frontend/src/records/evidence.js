export function isPlayableTurn(turn, hasAudio = true) {
  return Boolean(
    hasAudio && turn && ['STT', 'CORRECTED'].includes(turn.origin) &&
    Number.isSafeInteger(turn.startMs) && turn.startMs >= 0 &&
    Number.isSafeInteger(turn.endMs) && turn.endMs > turn.startMs,
  )
}

export function evidenceTurns(detail) {
  if (!detail?.hasAudio || detail.status !== 'COMPLETED') return []
  const ids = new Set(detail.result?.findings?.flatMap(f => f.evidenceIds ?? []))
  return (detail.transcript?.turns ?? []).filter(turn => ids.has(turn.turnId) && isPlayableTurn(turn, true))
}

export function splitQuote(text, quote) {
  const full = typeof text === 'string' ? text : ''
  const target = typeof quote === 'string' ? quote.trim() : ''
  if (!full || !target) return { before: full, match: '', after: '' }
  const first = full.indexOf(target)
  if (first < 0 || full.indexOf(target, first + 1) >= 0) {
    return { before: full, match: '', after: '' }
  }
  return {
    before: full.slice(0, first),
    match: full.slice(first, first + target.length),
    after: full.slice(first + target.length),
  }
}

export function resolveFindingEvidence(finding, turns = []) {
  const byId = new Map((turns ?? []).map(t => [t.turnId, t]))
  const evidenceIds = Array.isArray(finding?.evidenceIds) ? finding.evidenceIds : []
  const contextIds = Array.isArray(finding?.contextEvidenceIds) ? finding.contextEvidenceIds : []
  const rawPrimary = Array.isArray(finding?.primaryEvidence) ? finding.primaryEvidence : []

  const primaryMap = new Map()
  for (const item of rawPrimary) {
    if (item && Number.isSafeInteger(item.turnId) && byId.has(item.turnId) && !primaryMap.has(item.turnId)) {
      primaryMap.set(item.turnId, typeof item.quote === 'string' && item.quote.trim() ? item.quote.trim() : null)
    }
  }
  const hasExplicitPrimary = primaryMap.size > 0

  let lead = null
  if (hasExplicitPrimary) {
    const [leadId, leadQuote] = primaryMap.entries().next().value
    lead = { turn: byId.get(leadId), quote: leadQuote }
  } else {
    const fallbackId = evidenceIds.find(id => byId.has(id))
    if (fallbackId != null) {
      lead = { turn: byId.get(fallbackId), quote: null }
    }
  }

  const directSet = new Set(evidenceIds)
  const contextSet = new Set(contextIds.filter(id => !directSet.has(id)))
  const flow = []
  for (const turn of turns ?? []) {
    if (directSet.has(turn.turnId)) {
      const isPrimary = primaryMap.has(turn.turnId) || (!hasExplicitPrimary && lead?.turn?.turnId === turn.turnId)
      flow.push({
        turn,
        kind: isPrimary ? 'primary' : 'direct',
        quote: primaryMap.get(turn.turnId) ?? null,
      })
    } else if (contextSet.has(turn.turnId)) {
      flow.push({ turn, kind: 'context', quote: null })
    }
  }

  return {
    hasExplicitPrimary,
    lead,
    flow,
    extraCount: Math.max(0, flow.length - (lead ? 1 : 0)),
    contextCount: flow.filter(item => item.kind === 'context').length,
  }
}

const LEVEL_WEIGHT = { SEVERE: 3, CAUTION: 2, MILD: 1, NONE: 0 }
const KIND_WEIGHT = { primary: 3, direct: 2, context: 1 }

export function buildTranscriptHighlights(findings = []) {
  const map = new Map()
  const upsert = (turnId, level, kind, quote) => {
    const prev = map.get(turnId)
    const nextScore = (LEVEL_WEIGHT[level] ?? 0) * 10 + (KIND_WEIGHT[kind] ?? 0)
    const prevScore = prev ? (LEVEL_WEIGHT[prev.level] ?? 0) * 10 + (KIND_WEIGHT[prev.kind] ?? 0) : -1
    if (nextScore > prevScore) {
      map.set(turnId, { level, kind, quote: quote || null })
    } else if (nextScore === prevScore && !prev.quote && quote) {
      map.set(turnId, { ...prev, quote })
    }
  }

  for (const finding of findings ?? []) {
    if (!finding || !finding.level || finding.level === 'NONE') continue
    const primaryMap = new Map()
    for (const item of finding.primaryEvidence ?? []) {
      if (item && Number.isSafeInteger(item.turnId) && !primaryMap.has(item.turnId)) {
        primaryMap.set(item.turnId, typeof item.quote === 'string' && item.quote.trim() ? item.quote.trim() : null)
      }
    }
    const directSet = new Set(finding.evidenceIds ?? [])
    for (const id of directSet) {
      if (primaryMap.has(id)) {
        upsert(id, finding.level, 'primary', primaryMap.get(id))
      } else {
        upsert(id, finding.level, 'direct', null)
      }
    }
    for (const id of finding.contextEvidenceIds ?? []) {
      if (!directSet.has(id)) {
        upsert(id, finding.level, 'context', null)
      }
    }
  }
  return map
}

export function stopAtEnd(audio, endMs, signal) {
  const stop = () => {
    if (audio.currentTime * 1000 >= endMs) audio.pause()
  }
  const detach = () => audio.removeEventListener('timeupdate', stop)
  audio.addEventListener('timeupdate', stop, { signal })
  audio.addEventListener('pause', detach, { once: true, signal })
  audio.addEventListener('ended', detach, { once: true, signal })
}

export async function copyExample(example, clipboard) {
  try {
    if (!example?.trim()) return false
    await clipboard.writeText(example)
    return true
  } catch {
    return false
  }
}
