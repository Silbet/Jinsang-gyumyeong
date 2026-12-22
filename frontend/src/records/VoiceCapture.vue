<script setup>
import { Mic, Square, FileAudio2 } from 'lucide-vue-next'
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import {
  acceptCaptureStream, captureFrom, importAudio, clock, formatBytes, limit, makeRecorder, maxUploadBytes, releaseAudio,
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
let stopProbe
let recorder, stream, timer, unsubscribe

const denied = ref(false)
const quiet = ref(false)
const bars = ref(Array(31).fill(0))
let context, frame

function monitor(media) {
  if (!window.AudioContext) return
  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)')
  try {
    context = new AudioContext()
    const analyser = context.createAnalyser()
    context.createMediaStreamSource(media).connect(analyser)
    const samples = new Float32Array(analyser.fftSize)
    let lastSound = performance.now(), lastFrame = 0
    function draw(now) {
      if (now - lastFrame >= 55) {
        lastFrame = now
        analyser.getFloatTimeDomainData(samples)
        const rms = Math.sqrt(samples.reduce((sum, x) => sum + x * x, 0) / samples.length)
        if (rms > .008) lastSound = now
        quiet.value = now - lastSound > 3000
        if (!reduced.matches) bars.value = [...bars.value.slice(1), Math.min(1, rms * 11)]
      }
      frame = requestAnimationFrame(draw)
    }
    frame = requestAnimationFrame(draw)
  } catch { stopMonitor() }
}

function stopMonitor() {
  cancelAnimationFrame(frame)
  context?.close().catch(() => {})
  context = null
  quiet.value = false
  bars.value.fill(0)
}

function release() {
  stopMonitor()
  clearInterval(timer)
  releaseAudio(recorder, stream)
  recorder = stream = null
}

function reset(reason = '') {
  revision++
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
  try { recorder.stop() } catch { reset('마이크가 중단되어 녹음을 마치지 못했어요.') }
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
    const invalid = () => reset('음성을 확인할 수 없어요. 이 브라우저에서 재생 가능한 녹음 파일을 선택해 주세요.')
    const timeout = setTimeout(invalid, 15000)
    stopProbe = () => {
      clearTimeout(timeout)
      probe.onerror = probe.onloadedmetadata = null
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
      props.qa?.begin(draft.value, probe.duration * 1000)
      stopProbe()
      phase.value = 'consent'
    }
    probe.src = playback.value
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
    const interrupted = () => {
      if (current === revision) reset('녹음이 중단됐어요. 전송된 내용은 없어요.')
    }
    stream.getAudioTracks().forEach(track => track.addEventListener('ended', interrupted, { once: true }))
    recorder.ondataavailable = event => {
      if (current === revision && event.data.size) parts.push(event.data)
    }
    recorder.onerror = interrupted
    recorder.onstop = () => {
      if (current !== revision) return
      if (phase.value !== 'finishing') return interrupted()
      try {
        elapsed.value = Math.min(limit, performance.now() - started)
        draft.value = captureFrom(parts, recorder.mimeType, recordedAt)
        props.qa?.begin(draft.value, elapsed.value)
        playback.value = URL.createObjectURL(draft.value.audio)
        phase.value = 'consent'
        revision++
        release()
      } catch {
        reset('녹음된 소리를 읽을 수 없어요. 다른 브라우저에서 다시 시도해 주세요.')
      }
    }
    recorder.start(1000)
    monitor(media)
    phase.value = 'recording'
    timer = setInterval(() => {
      elapsed.value = performance.now() - started
      if (elapsed.value >= limit) finish(true)
    }, 200)
  } catch (err) {
    if (revision !== current) return
    denied.value = err.name === 'NotAllowedError'
    reset(err.name === 'NotAllowedError'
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
    error.value = err.code ? message(err) : '녹음을 보냈는지 확인하지 못했어요. 같은 녹음으로 다시 시도해 주세요.'
  }
}

onMounted(() => {
  unsubscribe = watchCaptureVisibility(document, window, () => {
    if (['recording', 'requesting'].includes(phase.value)) reset('화면을 벗어나 녹음을 중단했어요. 전송된 내용은 없어요.')
  })
})
onBeforeUnmount(() => { unsubscribe?.(); reset() })
</script>

<template>
  <div class="capture">
    <section v-if="['idle', 'recording', 'finishing'].includes(phase)" class="horizon" :class="{ recording: phase !== 'idle' }">
      <svg class="waves" viewBox="0 0 400 680" preserveAspectRatio="none" aria-hidden="true">
        <path d="M-100 193 Q15 90 195 160 T500 111 V800 H-100Z"/>
        <path d="M-100 315 C115 400 220 140 500 274 V800 H-100Z"/>
        <path d="M-100 403 C110 310 225 569 500 358 V800 H-100Z"/>
      </svg>
      <div class="record-copy">
        <template v-if="phase === 'idle'">
          <h1>대화를 바로<br>녹음해 볼까요?</h1>
          <p>최대 10분 · 전송은 녹음 후에 결정해요</p>
        </template>
        <template v-else>
          <strong role="status" class="live">{{ phase === 'finishing' ? '녹음을 마치고 있어요' : quiet ? '소리가 잘 들리지 않아요' : '녹음 중이에요' }}</strong>
          <div class="time" role="timer">{{ clock(elapsed) }}</div>
          <div class="waveform" aria-hidden="true"><i v-for="(level,i) in bars" :key="i" :style="{ height: 4 + 34 * level + 'px' }" /></div>
        </template>
      </div>
      <button v-if="phase === 'idle'" class="mic" :disabled="denied" @click="start"><Mic :size="46" />녹음 시작</button>
      <button v-else class="mic" :disabled="discard || phase !== 'recording'" @click="finish()">
        <Square :size="38" fill="currentColor" />녹음 완료
      </button>
      <div v-if="phase === 'idle'" class="record-actions">
        <p v-if="error" role="alert">{{ error }}</p>
        <button v-if="denied" class="text-action" @click="denied = false; start()">권한 다시 확인</button>
        <label class="file-choice">
          <FileAudio2 :size="19" />녹음 파일 올리기
          <input type="file" aria-label="녹음 파일 올리기"
            accept=".m4a,.mp3,.wav,.webm,.ogg,.oga,.mp4,audio/mp4,audio/mpeg,audio/wav,audio/webm,audio/ogg"
            @change="pickFile" />
        </label>
        <small>M4A · MP3 · WAV · WebM · OGG · 최대 25MB</small>
      </div>
      <div v-else-if="phase === 'recording'" class="record-actions">
        <button class="text-action" @click="discard = true">녹음 취소</button>
        <small>화면을 열어 두세요. 10분이 되면 자동으로 멈춰요.</small>
      </div>
    </section>
    <div v-else-if="phase === 'checking'" class="centered">
      <p role="status">기기에서 녹음 파일을 확인하고 있어요.</p>
      <button class="secondary" @click="reset()">파일 확인 취소</button>
    </div>
    <div v-else-if="phase === 'requesting'" class="centered">
      <h1>마이크 권한을 확인하고 있어요</h1>
      <button class="secondary" @click="reset()">취소</button>
    </div>
    <section v-else class="consent">
      <span class="marker">01 &nbsp; 전송 확인</span>
      <h1 v-if="phase === 'expired'">로그인 상태가 바뀌었어요</h1>
      <h1 v-else>{{ phase === 'uploading' ? '녹음을 전송하고 있어요' : sent ? '전송 상태를 확인해 주세요' : '아직 전송하지 않았어요' }}</h1>
      <p v-if="draft?.imported">선택한 녹음 파일 · {{ formatBytes(draft.audio.size) }}
        <br>{{ draft.useModified ? '파일 수정 시각' : '선택 시각' }}을 기록 시각으로 사용해요.
        {{ new Date(draft.recordedAt).toLocaleString('ko-KR') }}</p>
      <p v-else>{{ clock(elapsed) }}<template v-if="draft"> · {{ formatBytes(draft.audio.size) }}</template> · 이 기기에서 녹음한 원본</p>
      <p v-if="timedOut && phase === 'consent'" role="status">최대 10분에 도달해 녹음을 마쳤어요. 전송 여부를 직접 선택해 주세요.</p>
      <audio controls :src="playback" preload="metadata" aria-label="녹음 미리 듣기" />
      <div v-if="phase === 'expired'">
        <p role="alert">전송을 멈췄어요. 로그인 화면으로 돌아가면 임시 녹음이 사라져요. 필요하면 먼저 기기에 저장해 주세요.</p>
        <div class="actions">
          <a :href="playback" :download="'recording.' + draft.extension">기기에 파일 저장</a>
          <button class="secondary" @click="emit('expired')">임시본 닫고 로그인</button>
        </div>
      </div>
      <div v-else-if="phase === 'retired' && !discard" class="actions">
        <a :href="playback" :download="'recording.' + draft.extension">기기에 파일 저장</a>
        <button class="text-action" @click="discard = true">기기 임시본 닫기</button>
      </div>
      <div v-else-if="phase === 'consent' && !discard">
        <p v-if="tooLarge" class="rec-alert" role="alert">25MB를 넘어 서버로 전송할 수 없어요. 기기에 저장한 뒤 조금 짧게 녹음해 주세요.</p>
        <p v-if="!sent">대화를 글로 옮기기 위해 외부 음성 인식 서비스를 사용해요. 원본 음성은 비공개로 보관되며, 검토를 마치면 녹음만 따로 지울 수 있어요. 동의하지 않으면 지금 기기에 파일로 저장하거나 바로 지울 수 있어요.</p>
        <details><summary>녹음 보관과 삭제 안내</summary><p>변환 후 AssemblyAI에 자료 삭제를 요청해요. 서비스에는 직접 삭제하거나 탈퇴할 때까지 가리지 않은 원본을 보관해요. 대본을 검토하기 전에는 기록 전체를, 검토한 뒤에는 녹음만 따로 삭제할 수 있어요.</p></details>
        <label class="check"><input type="checkbox" v-model="consent" :disabled="tooLarge"> 원본 보관과 AssemblyAI 음성 전송에 동의해요.</label>
        <button class="wide" :disabled="!consent || tooLarge" @click="send">{{ sent ? '다시 보내기' : '동의하고 글로 옮기기' }}</button>
        <div class="actions">
          <a :href="playback" :download="'recording.' + draft.extension">기기에 파일 저장</a>
          <button class="text-action" @click="discard = true">{{ sent ? '기기 임시본 닫기' : draft.imported ? '파일 선택 취소' : '녹음 폐기' }}</button>
        </div>
      </div>
      <p v-if="error" role="alert">{{ error }}</p>
    </section>
    <dialog v-if="discard" @vue:mounted="$event.el.showModal()" @cancel="discard = false" aria-label="폐기 확인" class="prompt">
      <strong>{{ draft?.imported ? '파일 선택을 취소할까요? 기기의 원본은 그대로 남아요.' : '지금 녹음을 지울까요?' }}</strong>
      <p v-if="sent">기기에 남은 임시본만 지워요. 서버 접수 여부는 내 기록에서 확인해 주세요.</p>
      <div class="actions">
        <button class="secondary" @click="discard = false">{{ phase === 'recording' ? '계속 녹음하기' : '돌아가기' }}</button>
        <button class="danger" @click="reset()">{{ draft?.imported ? '선택 취소하기' : '녹음 버리기' }}</button>
      </div>
    </dialog>
  </div>
</template>
