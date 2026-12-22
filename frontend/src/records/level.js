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

export function monitor(stream, notify, Context = globalThis.AudioContext) {
  let context, source, timer
  function close() {
    clearInterval(timer)
    try { source?.disconnect() } catch { /* 이미 해제됨 */ }
    try { context?.close().catch(() => {}) } catch { /* 측정만 종료 */ }
    context = source = null
    notify(false)
  }
  if (!Context) return close
  try {
    context = new Context()
    const analyser = context.createAnalyser()
    analyser.fftSize = 4096
    const data = new Float32Array(analyser.fftSize)
    const detect = quietDetector()
    source = context.createMediaStreamSource(stream)
    source.connect(analyser)
    if (context.state === 'suspended') context.resume().catch(() => { if (context) close() })
    timer = setInterval(() => {
      try {
        if (context.state !== 'running') return notify(false)
        analyser.getFloatTimeDomainData(data)
        notify(detect(data, performance.now()))
      } catch { close() }
    }, 200)
  } catch { close() }
  return close
}
