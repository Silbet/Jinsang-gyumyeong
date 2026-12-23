export function evidenceTurns(detail) {
  if (!detail?.hasAudio || detail.status !== 'COMPLETED') return []
  const ids = new Set(detail.result?.findings?.flatMap(f => f.evidenceIds ?? []))
  return (detail.transcript?.turns ?? []).filter(turn =>
    ids.has(turn.turnId) && ['STT', 'CORRECTED'].includes(turn.origin) &&
    Number.isSafeInteger(turn.startMs) && turn.startMs >= 0 &&
    Number.isSafeInteger(turn.endMs) && turn.endMs > turn.startMs)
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
