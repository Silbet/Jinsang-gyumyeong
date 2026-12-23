export const BAR_COUNT = 19

// 200ms마다 호출한다. 백그라운드에서 빠진 시간은 무음으로 계산하지 않는다.
export function quietDetector() {
  let since, last, quiet = false
  return (samples, now) => {
    let power = 0
    for (const value of samples) power += value * value
    const rms = Math.sqrt(power / samples.length)
    if (last == null || now - last > 600) {
      quiet = false
      since = undefined
    }
    last = now
    if (rms < (quiet ? 0.012 : 0.008)) {
      since ??= now
      quiet = now - since >= 5000
    } else {
      since = undefined
      quiet = false
    }
    return quiet
  }
}

export function extractWaveLevels(samples, barCount = BAR_COUNT) {
  if (barCount <= 0) return []
  if (!samples || !samples.length) return new Array(barCount).fill(0)
  const stride = Math.max(1, Math.floor(samples.length / barCount))
  const center = (barCount - 1) / 2
  const levels = new Array(barCount)
  for (let i = 0; i < barCount; i++) {
    const start = Math.min(samples.length - 1, i * stride)
    const end = i === barCount - 1 ? samples.length : Math.min(samples.length, start + stride)
    let power = 0
    for (let j = start; j < end; j++) {
      const s = samples[j]
      power += s * s
    }
    const rms = Math.sqrt(power / Math.max(1, end - start))
    const dist = center === 0 ? 0 : Math.abs(i - center) / center
    const envelope = 0.82 + 0.18 * (1 - dist)
    const normalized = rms < 0.002 ? 0 : Math.min(1, Math.pow(rms * 5.2, 0.72) * envelope)
    levels[i] = Math.round(normalized * 1000) / 1000
  }
  return levels
}

export function monitor(stream, notify, Context = globalThis.AudioContext, onLevels = null) {
  let context, source, timer
  function close() {
    clearInterval(timer)
    try { source?.disconnect() } catch { /* 이미 해제됨 */ }
    try { context?.close().catch(() => {}) } catch { /* 측정만 종료 */ }
    context = source = null
    notify(false)
    onLevels?.(null)
  }
  if (!Context) {
    onLevels?.(null)
    return close
  }
  try {
    context = new Context()
    const analyser = context.createAnalyser()
    analyser.fftSize = 2048
    const data = new Float32Array(analyser.fftSize)
    const detect = quietDetector()
    source = context.createMediaStreamSource(stream)
    source.connect(analyser)
    if (context.state === 'suspended') context.resume().catch(() => { if (context) close() })
    let lastQuietAt = null
    const intervalMs = onLevels ? 65 : 200
    timer = setInterval(() => {
      try {
        if (context.state !== 'running') {
          notify(false)
          onLevels?.(null)
          return
        }
        analyser.getFloatTimeDomainData(data)
        const now = performance.now()
        if (onLevels) onLevels(extractWaveLevels(data, BAR_COUNT))
        if (lastQuietAt === null || now - lastQuietAt >= 180) {
          lastQuietAt = now
          notify(detect(data, now))
        }
      } catch { close() }
    }, intervalMs)
  } catch { close() }
  return close
}
