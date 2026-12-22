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
// Keep recording at 10 minutes. Compressed streams may include a final padded frame.
export function exceedsDuration(seconds, extension) {
  return Number.isFinite(seconds) && seconds * 1000 > limit + (extension === "wav" ? 0 : 500)
}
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
  const raw = (mime || chunks[0]?.type || '').split(';')[0].trim().toLowerCase()
  const type = raw === 'audio/x-m4a' ? 'audio/mp4' : raw
  const extension = { 'audio/webm': 'webm', 'audio/mp4': 'm4a', 'audio/ogg': 'ogg', 'audio/aac': 'aac' }[type]
  if (!extension) throw new Error('Unsupported recording')
  const audio = new Blob(chunks, { type })
  if (!audio.size) throw new Error('Empty recording')
  return { audio, extension, recordedAt, key: crypto.randomUUID() }
}

export function clock(ms) {
  const seconds = Math.floor((Number.isFinite(ms) ? Math.max(0, ms) : 0) / 1000)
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
  if (!type || file.type.startsWith('video/') && !['m4a', 'mp4', 'webm'].includes(ext)) {
    throw new Error('M4A, MP3, WAV, WebM, OGG 형식의 음성 파일을 선택해 주세요.')
  }
  // 이름을 전송하지 않고, 컨테이너와 원본 바이트를 그대로 유지한다.
  const audio = file.slice(0, file.size, type)
  const modified = file.lastModified
  const useModified = Number.isFinite(modified) && modified >= Date.UTC(2020, 0) && modified <= now
  return { audio, extension: ext, key: crypto.randomUUID(), imported: true, useModified,
    recordedAt: new Date(useModified ? modified : now).toISOString() }
}

// 일부 WebView는 MP4 안의 AAC와 원시 ADTS를 같은 MIME으로 보고한다.
export async function finalizeCapture(parts, mime, recordedAt) {
  if (!parts.length) throw new Error('Empty recording')
  const header = new Uint8Array(await new Blob(parts).slice(0, 32).arrayBuffer())
  const text = new TextDecoder().decode(header)
  if (text.startsWith('ftyp', 4)) mime = 'audio/mp4'
  else if (text.startsWith('OggS')) mime = 'audio/ogg'
  else if (header.length >= 4 && new DataView(header.buffer).getUint32(0) === 0x1a45dfa3) mime = 'audio/webm'
  else if (header[0] === 255 && (header[1] & 246) === 240) mime = 'audio/aac'
  return captureFrom(parts, mime, recordedAt)
}

// 디코더가 없는 기기에서도 단일 Opus/Vorbis 스트림인지 모든 페이지를 검사한다.
export async function singleOggAudio(blob) {
  const data = new Uint8Array(await blob.arrayBuffer())
  const view = new DataView(data.buffer)
  let offset = 0
  while (offset < data.length) {
    if (offset + 27 > data.length || view.getUint32(offset) !== 0x4f676753 || data[offset + 4] !== 0 ||
        view.getUint32(offset + 14) !== view.getUint32(14)) return false
    const count = data[offset + 26]
    const body = offset + 27 + count
    if (body > data.length || (offset > 0 && (data[offset + 5] & 2))) return false
    let end = body
    for (let i = offset + 27; i < body; i++) end += data[i]
    if (end > data.length) return false
    if (!offset) {
      const tag = new TextDecoder().decode(data.slice(body, Math.min(body + 8, end)))
      if (!(data[5] & 2) || !(tag === 'OpusHead' || tag.startsWith('\x01vorbis'))) return false
    }
    offset = end
  }
  return offset > 0
}
