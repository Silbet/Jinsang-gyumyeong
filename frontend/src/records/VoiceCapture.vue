<script setup>
import { monitor } from './level.js'
const quiet = ref(false)
let stopMonitor
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import {
  acceptCaptureStream, finalizeCapture, singleOggAudio, importAudio, exceedsDuration, clock, formatBytes, limit, makeRecorder, maxUploadBytes, releaseAudio,
  watchCaptureVisibility,
} from './capture.js'
import { message, uploadRecording } from './api.js'

const props = defineProps({ qa: Object, api: { type: Function, required: true } })
const emit = defineEmits(['stored', 'expired', 'active'])
const phase = ref('idle')
const error = ref('')
const elapsed = ref(0)
const timedOut = ref(false)
const discard = ref(false)
const consent = ref(false)
const sent = ref(false)
const draft = shallowRef(null)
const playback = ref('')
const tooLarge = computed(() => (draft.value?.audio?.size ?? 0) > maxUploadBytes)
let revision = 0
let lock, stopFallback
const interrupted = ref(false)
const previewUnavailable = ref(false)
async function keepAwake(current) {
  try {
    const handle = await navigator.wakeLock?.request('screen')
    if (current !== revision || phase.value !== 'recording') await handle?.release()
    else lock = handle
  } catch { /* 절전 모드 등에서 거절돼도 녹음은 가능하다. */ }
}
let stopProbe
let recorder, stream, timer, unsubscribe

function release() {
  stopMonitor?.()
  stopMonitor = null
  clearTimeout(stopFallback)
  lock?.release().catch(() => {})
  lock = null
  clearInterval(timer)
  releaseAudio(recorder, stream)
  recorder = stream = null
}

function reset(reason = '') {
  revision++
  interrupted.value = previewUnavailable.value = false
  stopProbe?.()
  release()
  if (playback.value) URL.revokeObjectURL(playback.value)
  draft.value = null
  playback.value = ''
  phase.value = 'idle'
  error.value = reason
  elapsed.value = 0
  timedOut.value = discard.value = consent.value = sent.value = false
  emit('active', false)
}

function finish(expired = false) {
  if (phase.value !== 'recording') return
  timedOut.value = expired === true
  discard.value = false
  phase.value = 'finishing'
  clearInterval(timer)
  const ending = recorder
  stopFallback = setTimeout(() => ending.onstop?.(), 2500)
  try {
    if (ending.state !== 'inactive') ending.stop()
  } catch {
    interrupted.value = true
    ending.onstop?.()
  }
}

function pickFile(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (phase.value !== 'idle' || !file) return
  try {
    draft.value = importAudio(file)
    playback.value = URL.createObjectURL(draft.value.audio)
    error.value = ''
    phase.value = 'checking'
    emit('active', true)
    // 같은 확장자에도 영상이 들어갈 수 있다. 로컬 URL에서만 트랙을 확인한다.
    const probe = document.createElement('video')
    const chosen = draft.value
    let checkingOgg = false
    const invalid = async () => {
      if (checkingOgg || draft.value !== chosen || phase.value !== 'checking') return
      if (chosen.audio.type === 'audio/ogg') {
        checkingOgg = true
        stopProbe()
        const ok = await singleOggAudio(chosen.audio).catch(() => false)
        if (draft.value !== chosen) return
        if (ok) {
          props.qa?.begin(chosen, null)
          previewUnavailable.value = true
          phase.value = 'consent'
          return
        }
      }
      reset('음성을 확인할 수 없어요. 이 브라우저에서 재생 가능한 녹음 파일을 선택해 주세요.')
    }
    let timeout = setTimeout(invalid, 15000)
    stopProbe = () => {
      clearTimeout(timeout)
      probe.onerror = probe.onloadedmetadata = probe.ondurationchange = probe.onseeked = null
      probe.remove()
      probe.removeAttribute('src')
      probe.load()
      stopProbe = null
    }
    probe.preload = 'metadata'
    probe.muted = true
    probe.playsInline = true
    probe.onerror = invalid
    probe.onloadedmetadata = () => {
      if (probe.videoWidth || probe.videoHeight || probe.videoTracks?.length) {
        reset('영상이 포함된 파일이에요. 음성만 있는 녹음 파일을 선택해 주세요.')
        return
      }
      const ready = () => {
        if (phase.value !== 'checking' || draft.value !== chosen) return
        if (exceedsDuration(probe.duration, chosen.extension)) return reset('10분 이내의 녹음 파일을 선택해 주세요.')
        props.qa?.begin(chosen, probe.duration * 1000)
        stopProbe()
        phase.value = 'consent'
      }
      if (props.qa && !Number.isFinite(probe.duration) && chosen.extension === 'webm') {
        clearTimeout(timeout)
        timeout = setTimeout(ready, 3000)
        probe.ondurationchange = () => { if (Number.isFinite(probe.duration)) ready() }
        probe.onseeked = probe.ondurationchange
        try { probe.currentTime = 1e9 } catch { ready() }
      } else ready()
    }
    probe.hidden = true
    document.body.append(probe)
    probe.src = playback.value
    probe.load()
  } catch (err) {
    reset(err.message)
  }
}

async function start() {
  if (phase.value !== 'idle' || document.hidden) return
  if (!globalThis.isSecureContext) return reset('휴대폰에서 마이크를 쓰려면 신뢰할 수 있는 HTTPS 주소로 열어 주세요.')
  if (!navigator.mediaDevices?.getUserMedia || !globalThis.MediaRecorder || !crypto.randomUUID) {
    return reset('이 브라우저에서는 녹음할 수 없어요. 최신 Safari나 Chrome에서 열어 주세요.')
  }
  const current = ++revision
  error.value = ''
  phase.value = 'requesting'
  emit('active', true)
  try {
    const media = await navigator.mediaDevices.getUserMedia({ audio: true })
    if (!acceptCaptureStream(media, current === revision && !document.hidden)) {
      if (current === revision) reset()
      return
    }
    stream = media
    recorder = makeRecorder(stream)
    const parts = []
    const recordedAt = new Date().toISOString()
    const started = performance.now()
    const interrupt = () => {
      if (current !== revision || phase.value !== 'recording') return
      interrupted.value = true
      finish()
    }
    stream.getAudioTracks().forEach(track => track.addEventListener('ended', interrupt, { once: true }))
    recorder.ondataavailable = event => {
      if (current === revision && event.data.size) parts.push(event.data)
    }
    recorder.onerror = interrupt
    recorder.onstop = async () => {
      if (current !== revision || !recorder) return
      if (phase.value === 'recording') interrupted.value = true
      phase.value = 'finishing'
      discard.value = false
      const mime = recorder.mimeType
      release()
      try {
        elapsed.value = Math.min(limit, performance.now() - started)
        const captured = await finalizeCapture(parts, mime, recordedAt)
        if (current !== revision) return
        draft.value = captured
        props.qa?.begin(draft.value, elapsed.value)
        playback.value = URL.createObjectURL(draft.value.audio)
        phase.value = 'consent'
        revision++
      } catch {
        if (current !== revision) return
        reset('녹음된 소리를 읽을 수 없어요. 다른 브라우저에서 다시 시도해 주세요.')
      }
    }
    recorder.start(1000)
    stopMonitor = monitor(stream, value => { quiet.value = value })
    phase.value = 'recording'
    keepAwake(current)
    timer = setInterval(() => {
      elapsed.value = performance.now() - started
      if (elapsed.value >= limit) finish(true)
    }, 200)
  } catch (err) {
    if (revision === current) reset(err.name === 'NotAllowedError'
      ? '마이크 접근을 허용한 뒤 다시 눌러 주세요.' : '마이크를 열지 못했어요. 기기 설정을 확인해 주세요.')
  }
}

async function send() {
  if (phase.value !== 'consent' || !consent.value || !draft.value || discard.value || tooLarge.value) return
  const current = revision
  phase.value = 'uploading'
  sent.value = true
  error.value = ''
  try {
    const request = () => uploadRecording(props.api, draft.value, consent.value)
    const receipt = await (props.qa ? props.qa.measure('upload', request) : request())
    if (current === revision) emit('stored', receipt)
  } catch (err) {
    if (current !== revision) return
    if (err.status === 401) {
      // 세션이 바뀌었을 때는 이전 녹음을 다른 회원에게 다시 보내지 않는다.
      phase.value = 'expired'
      return
    }
    phase.value = err.code === 'UPLOAD_RETIRED' ? 'retired' : 'consent'
    error.value = message(err)
  }
}

onMounted(() => {
  unsubscribe = watchCaptureVisibility(document, window, () => {
    if (phase.value === 'recording') {
      interrupted.value = true
      finish()
    } else if (phase.value === 'requesting') reset('화면을 벗어나 녹음을 중단했어요. 전송된 내용은 없어요.')
  })
})
onBeforeUnmount(() => { unsubscribe?.(); reset() })
</script>

<template>
  <div class="capture">
    <div v-if="phase === 'idle'" class="rec-intro">
      <div class="rec-copy">
        <span class="marker">새 녹음</span>
        <h1>대화를 차분히<br>돌아볼까요?</h1>
        <p>녹음을 마친 뒤 전송 여부를 정할 수 있어요.<br>화면을 열어 둔 채 최대 10분간 녹음해 주세요.</p>
      </div>
      <div class="input-options">
        <button class="mic" @click="start">
          <svg width="42" height="48" viewBox="0 0 40 46" fill="none" aria-hidden="true">
            <rect x="13" y="3" width="14" height="25" rx="7" fill="currentColor" />
            <path d="M7 20a13 13 0 0 0 26 0M20 34v8m-6 0h12" stroke="currentColor" stroke-width="3" stroke-linecap="round" />
          </svg>
          녹음 시작
        </button>
        <label class="file-choice">
          녹음 파일 올리기
          <input type="file" aria-label="녹음 파일 올리기"
            accept=".m4a,.mp3,.wav,.webm,.ogg,.oga,.mp4,audio/mp4,audio/mpeg,audio/wav,audio/webm,audio/ogg"
            @change="pickFile" />
        </label>
        <small>M4A · MP3 · WAV · WebM · OGG<br>최대 10분 · 25MiB</small>
      </div>
    </div>
    <div v-else-if="phase === 'checking'" class="centered">
      <p role="status">기기에서 녹음 파일을 확인하고 있어요.</p>
      <button class="secondary" @click="reset()">파일 확인 취소</button>
    </div>
    <div v-else-if="phase === 'requesting'" class="centered">
      <h1>마이크 권한을 확인하고 있어요</h1>
      <button class="secondary" @click="reset()">취소</button>
    </div>
    <div v-else-if="phase === 'recording' || phase === 'finishing'" class="centered">
      <strong class="live" role="status">{{ phase === 'recording' ? (quiet ? '소리가 잘 들리지 않아요' : '녹음 중') : '녹음을 마치고 있어요' }}</strong>
      <div class="time" role="timer">{{ clock(elapsed) }}</div>
      <progress :value="elapsed" :max="limit" aria-label="녹음 경과 시간" />
      <div v-if="!discard && phase === 'recording'" class="actions">
        <button class="secondary" @click="discard = true">녹음 취소</button>
        <button @click="finish(false)">녹음 완료</button>
      </div>
    </div>
    <div v-else>
      <span class="marker">01 &nbsp; 전송 확인</span>
      <h1 v-if="phase === 'expired'">로그인 상태가 바뀌었어요</h1>
      <h1 v-else>{{ phase === 'uploading' ? '녹음을 전송하고 있어요' : sent ? '전송 상태를 확인해 주세요' : '아직 전송하지 않았어요' }}</h1>
      <p v-if="draft?.imported">선택한 녹음 파일 · {{ formatBytes(draft.audio.size) }}
        <br>{{ draft.useModified ? '파일 수정 시각' : '선택 시각' }}을 기록 시각으로 사용해요.
        {{ new Date(draft.recordedAt).toLocaleString('ko-KR') }}</p>
      <p v-else>{{ clock(elapsed) }}<template v-if="draft"> · {{ formatBytes(draft.audio.size) }}</template> · 이 기기에서 녹음한 원본</p>
      <p v-if="timedOut && phase === 'consent'" role="status">최대 10분에 도달해 녹음을 마쳤어요. 전송 여부를 직접 선택해 주세요.</p>
      <p v-if="interrupted" role="status">녹음이 중단되어 지금까지 받은 음성만 남겼어요. 먼저 들어 보고 기기에 저장해 주세요.</p>
      <p v-if="previewUnavailable" role="status">이 기기에서는 Ogg 미리 듣기를 지원하지 않아요. 원본 파일을 확인한 뒤 전송해 주세요.</p>
      <audio v-else controls :src="playback" preload="metadata" aria-label="녹음 미리 듣기" />
      <div v-if="phase === 'expired'">
        <p role="alert">전송을 멈췄어요. 로그인 화면으로 돌아가면 임시 녹음이 사라져요. 필요하면 먼저 기기에 저장해 주세요.</p>
        <div class="actions">
          <a :href="playback" :download="'recording.' + draft.extension">기기에 저장</a>
          <button class="secondary" @click="emit('expired')">임시본 닫고 로그인</button>
        </div>
      </div>
      <div v-else-if="phase === 'retired' && !discard" class="actions">
        <a :href="playback" :download="'recording.' + draft.extension">기기에 저장</a>
        <button class="text-action" @click="discard = true">기기 임시본 닫기</button>
      </div>
      <div v-else-if="phase === 'consent' && !discard">
        <p v-if="tooLarge" class="rec-alert" role="alert">25MB를 넘어 서버로 전송할 수 없어요. 기기에 저장한 뒤 조금 짧게 녹음해 주세요.</p>
        <p>전송하면 직접 삭제하거나 탈퇴할 때까지 원본을 비공개로 보관하고 AssemblyAI에서 대본을 만들어요. 변환 후 외부 자료 삭제를 요청해요.</p>
        <p>원본 음성은 가려지지 않아요. 대본을 검토하기 전에는 기록 전체를, 검토한 뒤에는 녹음만 따로 삭제할 수 있어요.</p>
        <label class="check"><input type="checkbox" v-model="consent" :disabled="tooLarge"> 원본 보관과 AssemblyAI 음성 전송에 동의해요.</label>
        <button class="wide" :disabled="!consent || tooLarge" @click="send">{{ sent ? '같은 녹음 다시 전송' : '전송하고 대본 만들기' }}</button>
        <div class="actions">
          <a :href="playback" :download="'recording.' + draft.extension">기기에 저장</a>
          <button class="text-action" @click="discard = true">{{ sent ? '기기 임시본 닫기' : draft.imported ? '파일 선택 취소' : '녹음 폐기' }}</button>
        </div>
      </div>
    </div>
    <div v-if="discard" role="group" aria-label="폐기 확인" class="prompt">
      <strong>{{ draft?.imported ? '파일 선택을 취소할까요? 기기의 원본은 그대로 남아요.' : '녹음을 폐기할까요?' }}</strong>
      <p v-if="sent">기기에 남은 임시본만 지워요. 서버 접수 여부는 내 기록에서 확인해 주세요.</p>
      <div class="actions">
        <button class="secondary" @vue:mounted="event => event.el.focus()" @click="discard = false">{{ phase === 'recording' ? '계속 녹음' : '돌아가기' }}</button>
        <button class="danger" @click="reset()">{{ draft?.imported ? '선택 취소하기' : '폐기하기' }}</button>
      </div>
    </div>
    <p v-if="error" class="rec-alert" role="alert">{{ error }}</p>
  </div>
</template>
