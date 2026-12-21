export function releaseAudio(recorder, stream) {
  try {
    if (recorder) {
      recorder.ondataavailable = recorder.onstop = recorder.onerror = null
      if (recorder.state !== 'inactive') recorder.stop()
    }
  } catch {
    // A device can disappear during cleanup. Tracks still need to be closed.
  } finally {
    for (const track of stream?.getTracks() ?? []) {
      try { track.stop() } catch { /* Continue releasing the remaining tracks. */ }
    }
  }
}

export function acceptCaptureStream(stream, requestCurrentAndVisible) {
  if (requestCurrentAndVisible === true) return true
  releaseAudio(null, stream)
  return false
}

export function watchCaptureVisibility(doc, page, cancel) {
  const check = () => { if (doc.hidden) cancel() }
  doc.addEventListener('visibilitychange', check)
  page.addEventListener('pagehide', cancel)
  return () => {
    doc.removeEventListener('visibilitychange', check)
    page.removeEventListener('pagehide', cancel)
  }
}

export const limit = 600000
export const maxUploadBytes = 25 * 1024 * 1024
const formats = ['audio/webm;codecs=opus', 'audio/mp4', 'audio/webm', 'audio/ogg;codecs=opus']

export function formatBytes(bytes) {
  if (!Number.isFinite(bytes) || bytes < 0) return '0 B'
  if (bytes < 1024) return `${Math.round(bytes)} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

export function makeRecorder(stream, Recorder = MediaRecorder) {
  const mimeType = formats.find(type => Recorder.isTypeSupported?.(type))
  return mimeType ? new Recorder(stream, { mimeType }) : new Recorder(stream)
}

export function captureFrom(chunks, mime, recordedAt) {
  const type = (chunks[0]?.type || mime || '').split(';')[0].trim().toLowerCase()
  const extension = { 'audio/webm': 'webm', 'audio/mp4': 'm4a', 'audio/ogg': 'ogg' }[type]
  if (!extension) throw new Error('Unsupported recording')
  const audio = new Blob(chunks, { type })
  if (!audio.size) throw new Error('Empty recording')
  return { audio, extension, recordedAt, key: crypto.randomUUID() }
}

export function clock(ms) {
  const seconds = Math.floor(Math.min(ms, limit) / 1000)
  return [Math.floor(seconds / 60), seconds % 60].map(n => String(n).padStart(2, '0')).join(':')
}
