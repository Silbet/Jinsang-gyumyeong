<script setup>
import { recordJob } from './jobs.js'
import { route, activeJobs } from './router.js'
import { onMounted, computed, nextTick, onBeforeUnmount, ref } from 'vue'
import { recordApi, states, verdicts, message, validId, historyQuery } from './api.js'
import { measurement } from './measurement.js'
import MeasurementPanel from './MeasurementPanel.vue'
import VoiceCapture from './VoiceCapture.vue'
import TranscriptReview from './TranscriptReview.vue'
import AnalysisResult from './AnalysisResult.vue'
import ResultActions from './ResultActions.vue'
import { stopAtEnd } from './evidence.js'
import RecordChat from './RecordChat.vue'
import './records.css'

const props = defineProps({ memberId: { type: Number, required: true } })
const emit = defineEmits(['expired', 'navigate'])
const abort = new AbortController()
const api = recordApi(props.memberId, abort.signal)
const runs = ref([])
const qa = location.protocol === 'https:' && window.isSecureContext &&
  new URLSearchParams(location.search).get('qa') === '1' ? measurement(runs.value) : null
const screen = ref('record')
const active = ref(false)
const waiting = ref('')
const error = ref('')
const reloadSuggested = ref(false)
const entries = ref([])
const before = ref(null)
const emptyFilters = () => ({ fromDate: '', untilDate: '', status: '', verdict: '' })
const filterFrom = ref('')
const filterUntil = ref('')
const filterStatus = ref('')
const filterVerdict = ref('')
const appliedFilters = ref(emptyFilters())
const filterStatuses = ['STORED', 'TRANSCRIBING', 'PENDING_REVIEW', 'PROCESSING', 'COMPLETED', 'NEEDS_INFO', 'FAILED']
const hasActiveFilter = computed(() => Object.values(appliedFilters.value).some(Boolean))
const hasFilterInput = computed(() => !!(filterFrom.value || filterUntil.value || filterStatus.value || filterVerdict.value))
const filterRangeInvalid = computed(() => !!(filterFrom.value && filterUntil.value && filterFrom.value > filterUntil.value))
const detail = ref(null)
let touched = false
const draft = ref(null)
const supplementing = ref(false)
const id = ref(null)
const measured = computed(() => qa?.forRecord(id.value))
const removal = ref('')
const title = ref(null)
const path = computed(() => '/' + id.value)
const jobs = ref(new Map())
const job = computed(() => jobs.value.get(id.value))
const trackedJobId = ref('')
const working = computed(() => !!job.value || ['TRANSCRIBING', 'PROCESSING'].includes(detail.value?.status))
const confirmed = computed(() => !!detail.value?.transcript)
const canAnalyse = computed(() => confirmed.value && ['FAILED', 'PENDING_REVIEW'].includes(detail.value.status))
const supplementDraft = computed(() => {
  if (!supplementing.value || !detail.value?.transcript) return null
  const t = detail.value.transcript
  return {
    revisionId: 'supplement-' + t.version,
    baseVersion: t.version,
    employeeSpeaker: t.employeeSpeaker,
    userSpeaker: t.userSpeaker,
    contextRedacted: t.contextRedacted,
    utterances: t.turns,
  }
})
const tabs = { record: '녹음', history: '내 기록', account: '계정' }
const dates = new Intl.DateTimeFormat('ko-KR', { dateStyle: 'medium', timeStyle: 'short' })
let poll, attempts = 0, generation = 0
const playbackError = ref('')
const downloadError = ref('')
const downloading = ref(false)
let seek
function dateLabel(value, utc = false) {
  if (typeof value !== 'string' || !value) return '시각 정보 없음'
  const hasZone = /(?:Z|[+-]\d\d:\d\d)$/.test(value)
  const date = new Date(utc && !hasZone ? value + 'Z' : value)
  return Number.isFinite(date.getTime()) ? dates.format(date) : '시각 정보 없음'
}
function cancelPending() {
  generation++
  clearTimeout(poll)
  seek?.abort()
  playbackError.value = downloadError.value = ''
}
let completedAfterRetry = null

function focusPanel() {
  nextTick(() => title.value?.focus({ preventScroll: false }))
}

function clear() {
  cancelPending()
  touched = false
  trackedJobId.value = ''
  attempts = 0
  error.value = removal.value = ''
  reloadSuggested.value = false
  supplementing.value = false
  detail.value = draft.value = id.value = before.value = null
  entries.value = []
}

async function perform(label, work) {
  if (waiting.value) return
  cancelPending()
  error.value = ''
  reloadSuggested.value = false
  waiting.value = label
  try {
    await work()
  } catch (err) {
    if (abort.signal.aborted) return
    if (err.status === 401) return emit('expired')
    error.value = message(err)
    reloadSuggested.value = ['SUPPLEMENT_VERSION_MISMATCH', 'SUPPLEMENT_CONFLICT',
      'SUPPLEMENT_LIMIT_REACHED', 'SUPPLEMENT_NOT_ALLOWED', 'ANALYSIS_VERSION_MISMATCH'].includes(err.code)
    if (id.value && draft.value && (err.code === 'TRANSCRIPT_LOCKED' || !err.status || err.status >= 500 || err.status === 200)) {
      reloadSuggested.value = true
      try {
        const latest = await api(path.value)
        if (latest.recordId === id.value && latest.transcript && Object.hasOwn(states, latest.status)) {
          draft.value = null
          await refresh(latest)
          error.value = ''
          focusPanel()
        }
      } catch (again) {
        if (again.status === 401) emit('expired')
      }
      return
    }
    if (id.value && !draft.value && !supplementing.value && err.status !== 404) {
      // 전사나 분석의 응답을 잃어도 동일한 건의 서버 상태부터 확인한다.
      try {
        await refresh()
        if ((!err.status || err.status >= 500) && completedAfterRetry?.()) error.value = ''
      } catch (again) {
        if (again.status === 401) emit('expired')
      }
    }
  } finally {
    completedAfterRetry = null
    waiting.value = ''
  }
}

function syncFilterInputs() {
  filterFrom.value = appliedFilters.value.fromDate
  filterUntil.value = appliedFilters.value.untilDate
  filterStatus.value = appliedFilters.value.status
  filterVerdict.value = appliedFilters.value.verdict
}

function clearFilters() {
  appliedFilters.value = emptyFilters()
  syncFilterInputs()
}

function onStatusFilterChange() {
  if (filterStatus.value && filterStatus.value !== 'COMPLETED') {
    filterVerdict.value = ''
  }
}

function onVerdictFilterChange() {
  if (filterVerdict.value && filterStatus.value && filterStatus.value !== 'COMPLETED') {
    filterStatus.value = 'COMPLETED'
  }
}

function applyFilters() {
  if (waiting.value || filterRangeInvalid.value) return
  appliedFilters.value = {
    fromDate: filterFrom.value,
    untilDate: filterUntil.value,
    status: filterStatus.value,
    verdict: filterVerdict.value,
  }
  entries.value = []
  before.value = null
  perform('기록을 불러오고 있어요', list)
}

function resetFilters() {
  if (waiting.value) return
  clearFilters()
  entries.value = []
  before.value = null
  perform('기록을 불러오고 있어요', list)
}

function reloadHistory() {
  if (waiting.value) return
  entries.value = []
  before.value = null
  perform('기록을 불러오고 있어요', list)
}

async function list() {
  const query = historyQuery({ ...appliedFilters.value, before: before.value })
  if (query === null) throw Object.assign(new Error('Invalid filter'), { code: 'INVALID_FILTER' })
  jobs.value = activeJobs(await api('/jobs/active'))
  const data = await api(query)
  if (!Array.isArray(data.items) || data.items.some(item => !validId(item.id))) throw new Error('List')
  entries.value.push(...data.items)
  before.value = data.nextBefore
}

function syncAddress(replace = false) {
  const hash = screen.value === 'detail' ? '#history/' + id.value : '#' + screen.value
  if (location.hash !== hash) history[replace ? 'replaceState' : 'pushState'](null, '', hash)
}

function restoreRoute() {
  const target = route(location.hash)
  if (target.tab !== screen.value || (target.id && target.id !== id.value)) {
    navigate(target.tab, target.id)
  }
  syncAddress(true)
}

function warnUnload(event) {
  if (active.value || (draft.value && touched) || supplementing.value) {
    event.preventDefault()
    event.returnValue = ''
  }
}

function onDraftClick(event) {
  const button = event.target?.closest?.('button')
  if (button && /듣기|들어보기/.test(button.textContent || '')) return
  touched = true
}

onMounted(() => {
  restoreRoute()
  window.addEventListener('hashchange', restoreRoute)
  window.addEventListener('beforeunload', warnUnload)
})
onBeforeUnmount(() => {
  window.removeEventListener('hashchange', restoreRoute)
  window.removeEventListener('beforeunload', warnUnload)
})

function navigate(tab, recordId) {
  if (waiting.value || active.value) return
  if (((draft.value && touched) || supplementing.value)
    && !window.confirm('수정 중인 내용은 사라져요. 저장된 원본과 대본은 내 기록에 남아요. 이동할까요?')) return
  emit('navigate')
  qa?.reset()
  const fromDetail = screen.value === 'detail'
  clear()
  if (tab !== 'history' || !fromDetail) clearFilters()
  else syncFilterInputs()
  if (recordId) return open(recordId)
  screen.value = tab
  syncAddress()
  if (tab === 'history') perform('기록을 불러오고 있어요', list)
  focusPanel()
}

async function refresh(snapshot = null) {
  const token = generation
  const current = activeJobs(await api('/jobs/active'))
  if (token !== generation) return
  const activeJob = current.get(id.value)
  const finishedJobId = !activeJob && trackedJobId.value ? trackedJobId.value : ''
  if (activeJob) trackedJobId.value = activeJob.jobId
  else if (finishedJobId) trackedJobId.value = ''
  const data = snapshot ?? await api(path.value)
  if (token !== generation) return
  if (data.recordId !== id.value || !Object.hasOwn(states, data.status)) throw new Error('Detail')
  jobs.value = current
  detail.value = data
  qa?.result(data)
  if (finishedJobId && !error.value) {
    try {
      const receipt = await api(path.value + '/jobs/' + finishedJobId)
      if (token !== generation) return
      if (receipt.status === 'FAILED') error.value = message({ code: receipt.code })
    } catch (receiptErr) {
      if (receiptErr.status === 401) return emit('expired')
    }
  }
  if (!working.value && !data.transcript && ['PENDING_REVIEW', 'NEEDS_ROLE'].includes(data.status)) {
    const text = await api(path.value + '/transcript')
    if (token !== generation) return
    if (text.recordId !== id.value || !text.utterances?.length || text.maskState === 'REVIEWED') {
      throw new Error('Review changed')
    }
    draft.value = text
  }
  if (working.value && attempts++ < 400 && !abort.signal.aborted) {
    poll = setTimeout(async () => {
      if (token !== generation) return
      try {
        await refresh()
      } catch (err) {
        if (token !== generation) return
        if (err.status === 401) emit('expired')
        else error.value = message(err)
      }
    }, 3000)
  }
}

async function transcribe() {
  completedAfterRetry = () => !!draft.value || !!detail.value?.transcript
  const request = () => recordJob(api, path.value, { phase: 'STT' }, abort.signal)
  const text = await (qa ? qa.measure('stt', request) : request())
  if (text.recordId !== id.value) throw new Error('Wrong transcript')
  await refresh()
  focusPanel()
}

function open(recordId, start = false) {
  if (!validId(recordId) || waiting.value) return
  clear()
  active.value = false
  screen.value = 'detail'
  id.value = recordId
  syncAddress()
  perform(start ? '녹음을 대본으로 바꾸고 있어요' : '기록을 열고 있어요', start ? transcribe : refresh)
  focusPanel()
}

async function analyse(versionNo) {
  if (!validId(versionNo)) throw new Error('Invalid version')
  completedAfterRetry = () => detail.value?.transcript?.version === versionNo &&
    ['COMPLETED', 'NEEDS_INFO'].includes(detail.value.status)
  waiting.value = '양쪽의 발언과 근거를 확인하고 있어요'
  const request = () => recordJob(api, path.value, { phase: 'ANALYSIS', versionNo }, abort.signal)
  await (qa ? qa.measure('analysis', request) : request())
  await refresh()
  focusPanel()
}

function confirmReview(body) {
  perform('검토한 대본을 저장하고 있어요', async () => {
    const response = await api(path.value + '/transcript/review', { method: 'PUT', body })
    if (response.recordId !== id.value || response.maskState !== 'REVIEWED' || !validId(response.versionNo)) {
      throw new Error('Not reviewed')
    }
    draft.value = null
    await analyse(response.versionNo)
  })
}

function submitSupplement({ body, key }) {
  perform('보완한 대본을 저장하고 있어요', async () => {
    const response = await api(path.value + '/supplements', { method: 'POST', body, key })
    if (response.recordId !== id.value || response.maskState !== 'REVIEWED' || !validId(response.versionNo)) {
      throw new Error('Not reviewed')
    }
    supplementing.value = false
    // 같은 키 재시도는 이전 보완본을 반환할 수 있다. 사용자가 확인한 현재 버전만 분석한다.
    await refresh()
    if (detail.value.status === 'PENDING_REVIEW' && detail.value.transcript?.version === response.versionNo) {
      await analyse(response.versionNo)
    } else focusPanel()
  })
}

function confirmReload() {
  return window.confirm('저장되지 않은 편집 내용이 사라질 수 있어요. 최신 기록을 열까요?')
}
function remove() {
  const audioOnly = removal.value === 'audio'
  removal.value = ''
  perform('삭제하고 있어요', async () => {
    await api(path.value + (audioOnly ? '/audio' : ''), { method: 'DELETE' })
    if (audioOnly) await refresh()
    else {
      clear()
      syncFilterInputs()
      screen.value = 'history'
      syncAddress(true)
      await list()
    }
    focusPanel()
  })
}

function leave() {
  return !(active.value || draft.value || supplementing.value)
    || window.confirm('저장하지 않은 녹음이나 수정 내용이 사라져요. 로그아웃할까요?')
}
defineExpose({ focusPanel, leave, goHome: () => navigate('record') })
onBeforeUnmount(() => { cancelPending(); abort.abort() })
const player = ref(null)
async function listen(startMs, endMs) {
  const audio = player.value
  if (!audio) return
  seek?.abort()
  const controller = seek = new AbortController()
  const { signal } = controller
  playbackError.value = ''
  try {
    if (audio.readyState < 1) {
      await new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error('Metadata timeout')), 15000)
        const done = callback => () => { clearTimeout(timer); callback() }
        audio.addEventListener('loadedmetadata', done(resolve), { once: true, signal })
        audio.addEventListener('error', done(reject), { once: true, signal })
        signal.addEventListener('abort', done(reject), { once: true })
        audio.load()
      })
    }
    if (signal.aborted || audio !== player.value) return
    if (endMs != null) {
      audio.currentTime = startMs / 1000
      stopAtEnd(audio, endMs, signal)
    } else audio.currentTime = Math.max(0, startMs / 1000 - 0.5)
    await audio.play()
  } catch {
    if (!signal.aborted) playbackError.value = '원본 재생 버튼으로 다시 들어 주세요.'
    controller.abort()
  } finally {
    if (endMs == null) controller.abort()
  }
}

async function downloadAudio() {
  if (downloading.value) return
  const record = id.value
  downloading.value = true
  downloadError.value = ''
  try {
    const { blob, name } = await api(path.value + '/audio?download=true', { download: true, timeout: 90000 })
    if (record !== id.value || abort.signal.aborted) return
    const link = document.createElement('a')
    link.href = URL.createObjectURL(blob)
    link.download = name
    document.body.append(link)
    link.click()
    link.remove()
    setTimeout(() => URL.revokeObjectURL(link.href), 60000)
    if (measured.value) measured.value.downloadClicked = true
  } catch (err) {
    if (record !== id.value || abort.signal.aborted) return
    if (err.status === 401) emit('expired')
    else downloadError.value = message(err)
  } finally {
    downloading.value = false
  }
}
</script>

<template>
  <div class="records">
    <nav aria-label="나의 공간">
      <button v-for="(name, tab) in tabs" :key="tab" :disabled="active || !!waiting"
        :aria-current="(tab === screen || (screen === 'detail' && tab === 'history')) ? 'page' : undefined"
        @click="navigate(tab)">{{ name }}</button>
    </nav>
    <div class="rec-panel" ref="title" tabindex="-1" :aria-busy="!!waiting">
      <VoiceCapture v-if="screen === 'record'" :api="api" :qa="qa" @active="active = $event" @expired="emit('expired')"
        @stored="receipt => open(receipt.recordId, receipt.status === 'STORED')" />
      <slot v-else-if="screen === 'account'" />
      <template v-else-if="screen === 'history'">
        <span class="marker">내 기록</span>
        <h1>저장한 대화</h1>
        <form class="history-filters" aria-label="기록 필터" @submit.prevent="applyFilters">
          <div class="filter-grid">
            <label>시작일
              <input type="date" v-model="filterFrom" aria-label="시작일" min="2020-01-01" max="9999-12-30" :disabled="!!waiting" />
            </label>
            <label>종료일
              <input type="date" v-model="filterUntil" aria-label="종료일" min="2020-01-01" max="9999-12-30" :disabled="!!waiting" />
            </label>
            <label>상태
              <select v-model="filterStatus" aria-label="상태 필터" :disabled="!!waiting" @change="onStatusFilterChange">
                <option value="">전체 상태</option>
                <option v-for="code in filterStatuses" :key="code" :value="code">{{ states[code] }}</option>
              </select>
            </label>
            <label>최종 판정
              <select v-model="filterVerdict" aria-label="최종 판정 필터"
                :disabled="!!waiting || (!!filterStatus && filterStatus !== 'COMPLETED')" @change="onVerdictFilterChange">
                <option value="">전체 판정</option>
                <option v-for="(label, code) in verdicts" :key="code" :value="code">{{ label }}</option>
              </select>
            </label>
          </div>
          <p v-if="filterRangeInvalid" class="rec-alert" role="alert">종료일은 시작일과 같거나 이후여야 해요.</p>
          <div class="filter-actions">
            <button type="submit" class="secondary" :disabled="!!waiting || filterRangeInvalid">필터 적용</button>
            <button v-if="hasFilterInput || hasActiveFilter" type="button" class="text-action"
              :disabled="!!waiting" @click="resetFilters">필터 초기화</button>
          </div>
        </form>
        <p v-if="!waiting && !error && !entries.length">
          {{ hasActiveFilter ? '조건에 맞는 기록이 없어요. 기간이나 상태 필터를 바꿔 보세요.' : '저장한 대화가 없어요. 전송에 동의한 녹음만 이곳에 남아요.' }}
        </p>
        <button class="entry" v-for="item in entries" :key="item.id" :disabled="!!waiting" @click="open(item.id)">
          <span>{{ dateLabel(item.savedAtUtc, true) }}
            <small>{{ item.hasAudio ? '원본 보관 중' : '녹음 없음' }}</small>
          </span>
          <span>{{ jobs.get(item.id)?.label || verdicts[item.finalVerdict] || states[item.status] }}　›</span>
        </button>
        <button v-if="before" class="secondary wide" :disabled="!!waiting" @click="perform('기록을 불러오고 있어요', list)">더 보기</button>
      </template>
      <template v-else-if="screen === 'detail' && detail">
        <template v-if="!waiting">
          <template v-if="job">
            <h1 role="status">{{ job.label }}</h1>
            <p>이미 접수됐어요. 내 기록에서 다시 열어도 진행 상태를 확인할 수 있어요.</p>
          </template>
          <template v-else-if="supplementDraft">
            <span class="marker">02 &nbsp; 대본·상황 보완</span>
            <h1>빠진 맥락을 보완해 주세요</h1>
            <div v-if="detail.missing" class="comfort">
              <strong>AI가 추가로 확인하고 싶은 내용</strong>
              <p>{{ detail.missing.reason }}</p>
              <p v-for="(q, index) in detail.missing.questions" :key="index">{{ q }}</p>
            </div>
          </template>
          <AnalysisResult v-else-if="detail.result || detail.status === 'NEEDS_INFO'" :detail="detail"
            :busy="!!waiting || !!removal" @supplement="removal = ''; supplementing = true; focusPanel()" />
          <template v-else-if="draft">
            <span class="marker">02 &nbsp; 대본 검토</span>
            <h1>대화 내용을 확인해 주세요</h1>
          </template>
          <template v-else>
            <span class="marker">{{ states[detail.status] }}</span>
            <h1>{{ detail.status === 'FAILED' ? (confirmed ? '대본 분석에 실패했어요' : '음성 변환에 실패했어요') : working ? '대화를 정리하고 있어요' : confirmed ? '검토한 대본이 있어요' : '원본을 저장했어요' }}</h1>
            <p v-if="working">이 화면에서 결과를 확인하거나 내 기록에서 다시 열 수 있어요.</p>
          </template>
        </template>
        <ResultActions v-if="!waiting && !removal && detail.status === 'COMPLETED' && detail.result"
          :key="'actions-' + id" :detail="detail" :playback-error="playbackError" @listen="listen" />
        <RecordChat v-if="detail.status === 'COMPLETED' && detail.result" :key="id" :api="api" :path="path" />
        <p class="metadata">{{ dateLabel(detail.recordedAt) }} · {{ detail.hasAudio ? '원본 보관 중' : '녹음 없음' }}</p>
        <template v-if="detail.hasAudio">
          <audio ref="player" @playing="measured && (measured.played = true)" :key="id" controls preload="none" :src="'/api/v1/records' + path + '/audio'" aria-label="녹음 원본" />
          <button type="button" class="text-action" :disabled="downloading" @click="downloadAudio">
            {{ downloading ? '다운로드 준비 중…' : '원본 다운로드' }}
          </button>
          <p v-if="downloadError" class="rec-alert" role="alert">{{ downloadError }}</p>
        </template>
        <details v-if="confirmed && !supplementDraft" class="reviewed">
          <summary>검토한 대본 보기 (v{{ detail.transcript.version }})</summary>
          <p v-for="turn in detail.transcript.turns" :key="turn.turnId">
            <strong>{{ turn.speaker === detail.transcript.employeeSpeaker ? '직원' : '고객' }}</strong>
            {{ turn.redactedText }}
            <small v-if="turn.origin === 'MANUAL'"> (직접 추가)</small>
            <small v-else-if="turn.origin === 'CORRECTED'"> (수정됨)</small>
          </p>
          <p v-if="detail.transcript.contextRedacted">사용자 추가 상황 설명 (녹취 원문 아님) · {{ detail.transcript.contextRedacted }}</p>
        </details>
        <template v-if="!waiting && !removal && !supplementDraft">
          <button v-if="working" class="secondary wide" @click="attempts = 0; perform('상태를 확인하고 있어요', refresh)">지금 상태 확인</button>
          <button v-else-if="canAnalyse" class="wide" @click="perform('분석하고 있어요', () => analyse(detail.transcript.version))">검토한 대본으로 분석하기</button>
          <button v-else-if="!confirmed && ['STORED', 'FAILED'].includes(detail.status) && detail.hasAudio" class="wide"
            @click="perform('녹음을 대본으로 바꾸고 있어요', transcribe)">대본 변환 재시도</button>
          <div v-if="!working && !draft" class="actions">
            <button v-if="confirmed && detail.hasAudio" class="text-action" @click="removal = 'audio'">녹음만 삭제</button>
            <button class="text-action" @click="removal = 'all'">기록 전체 삭제</button>
          </div>
        </template>
        <div v-if="draft" @input.capture="touched = true" @click.capture="onDraftClick" @change.capture="touched = true">
        <TranscriptReview :playback-error="playbackError" :has-audio="detail.hasAudio" @listen="listen" v-show="!removal" :key="draft.revisionId" :transcript="draft"
          :busy="!!waiting" @confirm="confirmReview" @discard="removal = 'all'" />
        </div>
        <TranscriptReview :playback-error="playbackError" :has-audio="detail.hasAudio" @listen="listen" v-else-if="supplementDraft" :key="supplementDraft.revisionId" :transcript="supplementDraft"
          mode="supplement" :busy="!!waiting" @confirm="submitSupplement" @cancel="supplementing = false; focusPanel()" />
        <div v-if="removal" class="prompt" role="group" aria-label="삭제 확인">
          <strong>{{ removal === 'audio' ? '대본과 결과는 남기고 녹음만 삭제할까요?' : '녹음과 대본, 결과를 모두 삭제할까요?' }}</strong>
          <p>삭제하면 되돌릴 수 없어요.</p>
          <p v-if="detail.hasAudio">삭제 후에는 원음을 열 수 없어요. 외부 저장소를 쓰는 경우 파일 정리까지 시간이 걸릴 수 있어요.</p>
          <div class="actions">
            <button class="secondary" @vue:mounted="event => event.el.focus()" @click="removal = ''; focusPanel()">취소</button>
            <button class="danger" @click="remove">삭제하기</button>
          </div>
        </div>
      </template>
      <div v-if="waiting" class="progress-note" role="status">{{ waiting }}</div>
      <div v-if="error" class="rec-alert" role="alert">
        {{ error }}
        <button v-if="id && ((!draft && !supplementing) || reloadSuggested)" class="text-action" @click="(!draft || confirmReload()) && open(id)">
          {{ reloadSuggested ? '최신 기록 다시 열기' : '기록 다시 열기' }}
        </button>
        <button v-if="screen === 'history'" class="text-action" @click="reloadHistory">다시 확인</button>
      </div>
    </div>
    <MeasurementPanel v-if="qa" :runs="runs" :current="measured" :draft="draft" @compare="qa.compare" />
  </div>
</template>
