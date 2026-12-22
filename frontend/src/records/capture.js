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

const fileTypes = new Map([
  ['m4a', 'audio/mp4'], ['mp4', 'audio/mp4'], ['webm', 'audio/webm'],
  ['ogg', 'audio/ogg'], ['oga', 'audio/ogg'], ['mp3', 'audio/mpeg'], ['wav', 'audio/wav'],
])

export function importAudio(file, now = Date.now()) {
  if (!file?.size) throw new Error('빈 파일은 올릴 수 없어요.')
  if (file.size > maxUploadBytes) throw new Error('25MB 이하의 녹음 파일을 선택해 주세요.')
  const ext = file.name.toLowerCase().match(/\.([a-z0-9]+)$/)?.[1]
  const type = fileTypes.get(ext)
  if (!type || file.type.startsWith('video/') && !['m4a', 'webm'].includes(ext)) {
    throw new Error('M4A, MP3, WAV, WebM, OGG 형식의 음성 파일을 선택해 주세요.')
  }
  // 이름을 전송하지 않고, 컨테이너와 원본 바이트를 그대로 유지한다.
  const audio = file.slice(0, file.size, type)
  const modified = file.lastModified
  const useModified = Number.isFinite(modified) && modified >= Date.UTC(2020, 0) && modified <= now
  return { audio, extension: ext, key: crypto.randomUUID(), imported: true, useModified,
    recordedAt: new Date(useModified ? modified : now).toISOString() }
}
