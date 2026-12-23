<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Mic, Scale, Trophy, Gamepad2, Sparkles, BookOpen, FolderClock, User, ChevronRight, Download, SlidersHorizontal, ArrowLeft, Play } from 'lucide-vue-next'
import { recordJob } from './jobs.js'
import { route, activeJobs } from './router.js'
import { recordApi, states, verdicts, message, validId, historyQuery, historyTitle } from './api.js'
import { safetyFirst } from './nicknames.js'
import { unlockFromDetail } from './dexQuiz.js'
import { clock } from './capture.js'
import { buildTranscriptHighlights, isPlayableTurn, splitQuote, stopAtEnd } from './evidence.js'
import { measurement } from './measurement.js'
import MeasurementPanel from './MeasurementPanel.vue'
import VoiceCapture from './VoiceCapture.vue'
import TranscriptReview from './TranscriptReview.vue'
import AnalysisResult from './AnalysisResult.vue'
import ResultReveal from './ResultReveal.vue'
import WaitingQuiz from './WaitingQuiz.vue'
import DailyCase from './DailyCase.vue'
import WeeklyWorldcup from './WeeklyWorldcup.vue'
import SimulatorGame from './SimulatorGame.vue'
import ToneLaundry from './ToneLaundry.vue'
import BehaviorDex from './BehaviorDex.vue'
import IncidentReport from './IncidentReport.vue'
import RecordChat from './RecordChat.vue'
import './records.css'

const props = defineProps({ memberId: { type: Number, required: true } })
const emit = defineEmits(['expired', 'navigate', 'logout'])
const abort = new AbortController()
const api = recordApi(props.memberId, abort.signal)
const runs = ref([])
const qa = location.protocol === 'https:' && window.isSecureContext &&
  new URLSearchParams(location.search).get('qa') === '1' ? measurement(runs.value) : null
const screen = ref('record')
const active = ref(false)
const waiting = ref('')
const STT_MESSAGES = [
  '대화를 글로 옮기고 있어요',
  '화자를 분리하고 있어요',
  '대본을 정리하고 있어요',
]
const sttMessageIndex = ref(0)
let sttMessageTimer = null
const isSttWaiting = computed(() => waiting.value === '대화를 글로 옮기고 있어요')
const isAnalysisWaiting = computed(() =>
  waiting.value === '양측 발언과 근거를 살피고 있어요' ||
  waiting.value === '양측 발언을 살피고 있어요',
)
const displayedWaiting = computed(() =>
  isSttWaiting.value ? STT_MESSAGES[sttMessageIndex.value] : waiting.value,
)
watch(isSttWaiting, activeStt => {
  clearInterval(sttMessageTimer)
  sttMessageTimer = null
  sttMessageIndex.value = 0
  if (activeStt) {
    sttMessageTimer = setInterval(() => {
      sttMessageIndex.value = (sttMessageIndex.value + 1) % STT_MESSAGES.length
    }, 1800)
  }
})
const error = ref('')
const reloadSuggested = ref(false)
const entries = ref([])
const before = ref(null)
const showFilters = ref(false)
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
const isSevereDetail = computed(() => safetyFirst(detail.value?.result))
const detailTab = ref('summary')
const reviewStep = ref(1)
const showReveal = ref(false)
const isCompletedResult = computed(() =>
  !waiting.value && !job.value && !supplementDraft.value && !draft.value &&
  detail.value?.status === 'COMPLETED' && !!detail.value?.result,
)
const transcriptHighlights = computed(() => buildTranscriptHighlights(detail.value?.result?.findings))

function highlightLabel(hit) {
  if (!hit) return ''
  if (hit.kind === 'primary') return '핵심 근거'
  if (hit.kind === 'context') return '맥락'
  return hit.level === 'MILD' ? '아쉬운 표현' : '관련 근거'
}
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
const tabs = [
  { key: 'record', label: '녹음', icon: Mic },
  { key: 'daily', label: '오늘 사건', icon: Scale },
  { key: 'worldcup', label: '주간 월드컵', icon: Trophy },
  { key: 'simulator', label: '대응 연습', icon: Gamepad2 },
  { key: 'laundry', label: '말투 세탁소', icon: Sparkles },
  { key: 'dex', label: '진상 도감', icon: BookOpen },
  { key: 'history', label: '내 기록', icon: FolderClock },
  { key: 'account', label: '계정', icon: User },
]
const loungeTabs = [
  { key: 'daily', label: '오늘 사건' },
  { key: 'worldcup', label: '주간 월드컵' },
  { key: 'simulator', label: '대응 연습' },
  { key: 'laundry', label: '말투 세탁소' },
  { key: 'dex', label: '진상 도감' },
]
const lastLounge = ref('daily')
const isLoungeScreen = computed(() => loungeTabs.some(t => t.key === screen.value))
const mobileTabs = [
  { key: 'record', label: '녹음', icon: Mic },
  { key: 'lounge', label: '라운지', icon: Scale },
  { key: 'history', label: '내 기록', icon: FolderClock },
  { key: 'account', label: '계정', icon: User },
]
const dates = new Intl.DateTimeFormat('ko-KR', { dateStyle: 'medium', timeStyle: 'short' })
let poll, attempts = 0, generation = 0
const playbackError = ref('')
const chatBusy = ref(false)
const downloadError = ref('')
const downloading = ref(false)
let seek
let completedAfterRetry = null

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
  detailTab.value = 'summary'
  reviewStep.value = 1
  showReveal.value = false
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
  if (active.value || (draft.value && touched) || supplementing.value || chatBusy.value) {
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
  if (waiting.value || active.value || chatBusy.value) return
  if (((draft.value && touched) || supplementing.value)
    && !window.confirm('수정 중인 내용은 사라져요. 저장된 원본과 대본은 내 기록에 남아요. 이동할까요?')) return
  const target = recordId ? 'detail' : (tab === 'lounge' ? lastLounge.value : tab)
  emit('navigate', target)
  qa?.reset()
  const fromDetail = screen.value === 'detail'
  clear()
  if (tab !== 'history' || !fromDetail) clearFilters()
  else syncFilterInputs()
  if (recordId) return open(recordId)
  if (loungeTabs.some(t => t.key === target)) lastLounge.value = target
  screen.value = target
  syncAddress()
  if (target === 'history') perform('기록을 불러오고 있어요', list)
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
  if (data.status === 'COMPLETED' && data.result) {
    unlockFromDetail(props.memberId, data)
    if (new URLSearchParams(location.search).get('reveal') === '1') {
      showReveal.value = true
    }
  }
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
  if (detail.value?.status === 'COMPLETED' && detail.value?.result) {
    showReveal.value = true
  }
  focusPanel()
}

function open(recordId, start = false) {
  if (!validId(recordId) || waiting.value) return
  clear()
  active.value = false
  screen.value = 'detail'
  id.value = recordId
  syncAddress()
  perform(start ? '대화를 글로 옮기고 있어요' : '기록을 열고 있어요', start ? transcribe : refresh)
  focusPanel()
}

async function analyse(versionNo) {
  if (!validId(versionNo)) throw new Error('Invalid version')
  completedAfterRetry = () => detail.value?.transcript?.version === versionNo &&
    ['COMPLETED', 'NEEDS_INFO'].includes(detail.value.status)
  waiting.value = '양측 발언과 근거를 살피고 있어요'
  const request = () => recordJob(api, path.value, { phase: 'ANALYSIS', versionNo }, abort.signal)
  await (qa ? qa.measure('analysis', request) : request())
  await refresh()
  if (detail.value?.status === 'COMPLETED' && detail.value?.result) {
    showReveal.value = true
  }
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
  if (chatBusy.value) return false
  return !(active.value || draft.value || supplementing.value)
    || window.confirm('저장하지 않은 녹음이나 수정 내용이 사라져요. 로그아웃할까요?')
}

defineExpose({ focusPanel, leave, goHome: () => navigate('record') })
onBeforeUnmount(() => { clearInterval(sttMessageTimer); cancelPending(); abort.abort() })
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
  <div class="app-shell records">
    <!-- 모바일 미니 상단 바 (브랜드 홈 + 로그아웃) -->
    <header class="mobile-top-bar">
      <a href="/" class="brand" @click.prevent="navigate('record')">
        <span class="brand-dot"></span>
        <span>진상규명</span>
      </a>
      <button type="button" class="mobile-logout-btn" @click="emit('logout')">로그아웃</button>
    </header>

    <!-- PC 좌측 슬림 사이드바 (1024px+) -->
    <aside class="pc-sidebar" aria-label="주 메뉴">
      <div>
        <a href="/" class="side-brand" @click.prevent="navigate('record')">
          <span class="brand-dot"></span>
          <span>진상규명</span>
        </a>

        <div class="side-nav">
          <button
            v-for="tab in tabs"
            :key="tab.key"
            type="button"
            class="side-nav-btn"
            :disabled="active || !!waiting || chatBusy"
            :aria-current="(tab.key === screen || (screen === 'detail' && tab.key === 'history')) ? 'page' : undefined"
            @click="navigate(tab.key)"
          >
            <component :is="tab.icon" :size="18" aria-hidden="true" />
            <span>{{ tab.label }}</span>
          </button>
        </div>
      </div>

      <div class="side-footer">
        <p>양측 대화를 같은 기준으로 살피고 근거와 대응을 도와드려요.</p>
        <button type="button" class="side-logout" @click="emit('logout')">로그아웃</button>
      </div>
    </aside>

    <!-- 메인 캔버스 -->
    <main id="main-content" class="app-canvas" ref="title" tabindex="-1" :aria-busy="!!waiting">
      <!-- 1. 녹음 홈 -->
      <VoiceCapture
        v-if="screen === 'record'"
        :api="api"
        :qa="qa"
        @active="active = $event"
        @expired="emit('expired')"
        @stored="receipt => open(receipt.recordId, receipt.status === 'STORED')"
      />

      <!-- 모바일 라운지 서브 내비게이션 (오늘 사건 / 말투 세탁소 / 진상 도감) -->
      <div v-if="isLoungeScreen" class="lounge-mobile-bar" role="group" aria-label="라운지 메뉴">
        <button
          v-for="item in loungeTabs"
          :key="item.key"
          type="button"
          class="lounge-pill"
          :class="{ 'is-active': screen === item.key }"
          :aria-pressed="screen === item.key"
          @click="navigate(item.key)"
        >
          {{ item.label }}
        </button>
      </div>

      <!-- 2. 오늘의 진상 사건 (#99) -->
      <DailyCase
        v-if="screen === 'daily'"
        :member-id="props.memberId"
        @expired="emit('expired')"
      />

      <!-- 2-0. 주간 진상 월드컵 (#123) -->
      <WeeklyWorldcup
        v-else-if="screen === 'worldcup'"
        :member-id="props.memberId"
        @expired="emit('expired')"
      />

      <!-- 2-1. 진상 대응 시뮬레이터 (#122) -->
      <SimulatorGame
        v-else-if="screen === 'simulator'"
        :member-id="props.memberId"
        @expired="emit('expired')"
      />

      <!-- 2-2. AI 말투 세탁소 (#103) -->
      <ToneLaundry
        v-else-if="screen === 'laundry'"
        :member-id="props.memberId"
        @expired="emit('expired')"
      />

      <!-- 2-3. 진상 도감 (#104) -->
      <BehaviorDex
        v-else-if="screen === 'dex'"
        :member-id="props.memberId"
        @expired="emit('expired')"
      />

      <!-- 3. 내 정보 -->
      <div v-else-if="screen === 'account'" style="position: relative; flex: 1">
        <div class="aura-backdrop" aria-hidden="true"></div>
        <div style="position: relative; z-index: 1">
          <slot />
        </div>
      </div>

      <!-- 3. 내 기록 목록 -->
      <div v-else-if="screen === 'history'" style="position: relative; flex: 1">
        <div class="aura-backdrop" aria-hidden="true"></div>
        <div class="page-wrap animate-pop-in">
          <div style="display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; margin-bottom: 18px">
            <div>
              <span class="eyebrow-label"><span class="brand-dot"></span> 내 기록</span>
              <h1 class="page-title" style="margin-bottom: 0">살펴본 대화들</h1>
            </div>
            <button type="button" class="btn-outline" @click="showFilters = !showFilters">
              <SlidersHorizontal :size="15" aria-hidden="true" />
              <span>{{ hasActiveFilter ? '필터 적용 중' : '필터' }}</span>
            </button>
          </div>

          <form v-if="showFilters || hasActiveFilter" class="filter-bar" aria-label="기록 필터" @submit.prevent="applyFilters">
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
                <select
                  v-model="filterVerdict"
                  aria-label="최종 판정 필터"
                  :disabled="!!waiting || (!!filterStatus && filterStatus !== 'COMPLETED')"
                  @change="onVerdictFilterChange"
                >
                  <option value="">전체 판정</option>
                  <option v-for="(label, code) in verdicts" :key="code" :value="code">{{ label }}</option>
                </select>
              </label>
            </div>
            <p v-if="filterRangeInvalid" class="rec-alert" role="alert">종료일은 시작일과 같거나 이후여야 해요.</p>
            <div class="action-row" style="margin-top: 4px">
              <button type="submit" class="btn-dark" :disabled="!!waiting || filterRangeInvalid">필터 적용</button>
              <button
                v-if="hasFilterInput || hasActiveFilter"
                type="button"
                class="btn-text"
                :disabled="!!waiting"
                @click="resetFilters"
              >
                초기화
              </button>
            </div>
          </form>

          <div v-if="!waiting && !error && !entries.length" class="section-block" style="text-align: center; padding: 56px 0">
            <p class="page-desc" style="margin-bottom: 18px">
              {{ hasActiveFilter ? '조건에 맞는 기록이 없어요. 필터를 바꿔 보세요.' : '저장한 대화가 없어요. 첫 녹음을 시작해 볼까요?' }}
            </p>
            <button v-if="!hasActiveFilter" type="button" class="btn-dark" @click="navigate('record')">
              첫 녹음 시작하기
            </button>
          </div>

          <div v-else class="history-list">
            <button
              v-for="item in entries"
              :key="item.id"
              type="button"
              class="history-row entry"
              :disabled="!!waiting"
              @click="open(item.id)"
            >
              <div class="history-meta">
                <strong class="history-title">{{ historyTitle(item, jobs.get(item.id)) }}</strong>
                <div class="history-sub-row">
                  <span class="history-date">{{ dateLabel(item.savedAtUtc, true) }}</span>
                  <span aria-hidden="true">·</span>
                  <span class="history-sub">{{ item.hasAudio ? '원본 보관 중' : '녹음 원본 삭제됨' }}</span>
                </div>
              </div>
              <div class="history-trailing">
                <span class="status-chip">{{ jobs.get(item.id)?.label || verdicts[item.finalVerdict] || states[item.status] }}</span>
                <ChevronRight :size="16" style="color: var(--ink-muted)" aria-hidden="true" />
              </div>
            </button>
          </div>

          <div v-if="before" style="margin-top: 20px">
            <button type="button" class="btn-outline" style="width: 100%" :disabled="!!waiting" @click="perform('기록을 불러오고 있어요', list)">
              기록 더 보기
            </button>
          </div>
        </div>
      </div>

      <!-- 4. 상세 (대본 검토 / 분석 결과 / AI 추가 질문 — PC 2단 확장) -->
      <div v-else-if="screen === 'detail' && detail" style="position: relative; flex: 1" :class="{ 'safety-mode': isSevereDetail }">
        <div class="aura-backdrop" :class="{ 'safety-mode': isSevereDetail }" aria-hidden="true"></div>
        <div class="page-wrap">
          <button
            type="button"
            class="btn-text"
            style="display: inline-flex; align-items: center; gap: 4px; text-decoration: none; margin-bottom: 12px"
            :disabled="active || !!waiting || chatBusy"
            @click="navigate('history')"
          >
            <ArrowLeft :size="16" aria-hidden="true" /> 내 기록으로
          </button>

          <div :class="{ 'detail-single-col': detail.result || detail.status === 'NEEDS_INFO' }">
            <div class="detail-col-main">
              <template v-if="!waiting">
                <template v-if="job">
                  <span class="eyebrow-label"><span class="brand-dot"></span> {{ job.label }}</span>
                  <h1 class="page-title" role="status">{{ job.label }}</h1>
                  <p class="page-desc">이미 접수됐어요. 내 기록에서 다시 열어도 진행 상태를 확인할 수 있어요.</p>
                </template>
                <template v-else-if="supplementDraft">
                  <span class="eyebrow-label"><span class="brand-dot"></span> 대본·상황 보완</span>
                  <h1 class="page-title">빠진 맥락을 보완해 주세요</h1>
                </template>
                <template v-else-if="detail.result || detail.status === 'NEEDS_INFO'">
                  <AnalysisResult
                    section="hero"
                    :detail="detail"
                    :busy="!!waiting || !!removal"
                    @supplement="removal = ''; supplementing = true; focusPanel()"
                  />

                  <nav v-if="isCompletedResult" class="detail-tabs" role="tablist" aria-label="분석 결과 보기 전환">
                    <button
                      type="button"
                      role="tab"
                      class="detail-tab-btn"
                      :aria-selected="detailTab === 'summary'"
                      @click="detailTab = 'summary'"
                    >
                      요약
                    </button>
                    <button
                      type="button"
                      role="tab"
                      class="detail-tab-btn"
                      :aria-selected="detailTab === 'transcript'"
                      @click="detailTab = 'transcript'"
                    >
                      전체 대본
                    </button>
                    <button
                      type="button"
                      role="tab"
                      class="detail-tab-btn"
                      :aria-selected="detailTab === 'chat'"
                      @click="detailTab = 'chat'"
                    >
                      AI 질문
                    </button>
                  </nav>

                  <div v-if="detail.result" :class="{ 'is-tab-hidden': isCompletedResult && detailTab !== 'summary' }">
                    <AnalysisResult
                      section="body"
                      :detail="detail"
                      :busy="!!waiting || !!removal"
                      :playback-error="playbackError"
                      @listen="listen"
                    />
                  </div>
                </template>
                <template v-else-if="draft">
                  <span class="eyebrow-label"><span class="brand-dot"></span> 대본 검토</span>
                  <h1 class="page-title">대화 내용을 확인해 주세요</h1>
                </template>
                <template v-else>
                  <span class="eyebrow-label"><span class="brand-dot"></span> {{ states[detail.status] }}</span>
                  <h1 class="page-title">
                    {{ working ? '대화를 정리하고 있어요' : confirmed ? '검토한 대본이 있어요' : '원본을 저장했어요' }}
                  </h1>
                  <p v-if="working" class="page-desc">이 화면에서 결과를 확인하거나 내 기록에서 다시 열 수 있어요.</p>
                </template>
              </template>

              <!-- 고객 응대 사건 보고서 생성 및 PDF 다운로드 (#98) -->
              <div
                v-if="!waiting && !removal && !supplementDraft && !draft && ((detail.status === 'COMPLETED' && detail.result) || detail.status === 'NEEDS_INFO')"
                class="section-block"
                :class="{ 'is-tab-hidden': isCompletedResult && detailTab !== 'summary' }"
              >
                <IncidentReport
                  :key="`report-${id}-${detail.status}-${detail.hasAudio}-${detail.transcript?.version ?? 0}`"
                  :api="api"
                  :path="path"
                  :disabled="chatBusy"
                  @expired="emit('expired')"
                />
              </div>

              <template v-if="!waiting && !removal && !supplementDraft">
                <div v-if="working || canAnalyse || (!confirmed && ['STORED', 'FAILED'].includes(detail.status) && detail.hasAudio)" style="margin-top: 16px">
                  <button v-if="working" type="button" class="btn-outline" style="width: 100%" @click="attempts = 0; perform('상태를 확인하고 있어요', refresh)">
                    지금 상태 확인하기
                  </button>
                  <button v-else-if="canAnalyse" type="button" class="btn-grad" @click="perform('양측 발언을 살피고 있어요', () => analyse(detail.transcript.version))">
                    검토한 대본으로 분석하기
                  </button>
                  <button
                    v-else-if="!confirmed && ['STORED', 'FAILED'].includes(detail.status) && detail.hasAudio"
                    type="button"
                    class="btn-grad"
                    @click="perform('대화를 글로 옮기고 있어요', transcribe)"
                  >
                    대본 변환 다시 시도하기
                  </button>
                </div>
              </template>

              <!-- 대본 검토 2단계에서만 녹음 원본을 상단 컴팩트 바에 정리 (1단계 역할 지정에서는 숨김) -->
              <div v-if="(draft || supplementDraft) && reviewStep === 2 && detail.hasAudio && !removal" class="review-audio-bar">
                <div class="review-audio-head">
                  <strong>녹음 원본</strong>
                  <span class="tabular-nums">{{ dateLabel(detail.recordedAt) }}</span>
                  <button
                    type="button"
                    class="rv-audio-dl"
                    aria-label="원본 다운로드"
                    :disabled="downloading"
                    @click="downloadAudio"
                  >
                    <Download :size="13" aria-hidden="true" />
                    <span>{{ downloading ? '준비 중…' : '다운로드' }}</span>
                  </button>
                </div>
                <audio
                  ref="player"
                  :key="id"
                  controls
                  preload="none"
                  class="audio-native"
                  style="margin: 6px 0 0"
                  :src="'/api/v1/records' + path + '/audio'"
                  aria-label="녹음 원본"
                  @playing="measured && (measured.played = true)"
                />
                <p v-if="downloadError" class="rec-alert" role="alert">{{ downloadError }}</p>
              </div>

              <div v-if="draft" @input.capture="touched = true" @click.capture="onDraftClick" @change.capture="touched = true">
                <TranscriptReview
                  v-show="!removal"
                  :key="draft.revisionId"
                  :playback-error="playbackError"
                  :has-audio="detail.hasAudio"
                  :transcript="draft"
                  :busy="!!waiting"
                  @listen="listen"
                  @confirm="confirmReview"
                  @discard="removal = 'all'"
                  @step-change="reviewStep = $event"
                />
              </div>
              <TranscriptReview
                v-else-if="supplementDraft"
                :key="supplementDraft.revisionId"
                :playback-error="playbackError"
                :has-audio="detail.hasAudio"
                :transcript="supplementDraft"
                mode="supplement"
                :busy="!!waiting"
                @listen="listen"
                @confirm="submitSupplement"
                @cancel="supplementing = false; focusPanel()"
                @step-change="reviewStep = $event"
              />
            </div>

            <!-- 보조 패널 (모바일·PC 공통 3탭: 전체 대본 / AI 질문) -->
            <div class="detail-col-side" :class="{ 'is-tab-hidden': isCompletedResult && detailTab === 'summary' }">
              <!-- 원본 오디오 + 전체 대본 (대본 검토·보완 중에는 상단 바에서 표시하므로 중복 숨김) -->
              <div
                v-if="!draft && !supplementDraft"
                :class="{
                  'is-tab-hidden': isCompletedResult && detailTab !== 'transcript',
                }"
              >
                <div class="section-block first-side-section">
                  <div class="section-heading-row">
                    <h2 class="section-heading">녹음 원본</h2>
                    <span class="section-meta tabular-nums">{{ dateLabel(detail.recordedAt) }}</span>
                  </div>

                  <template v-if="detail.hasAudio">
                    <audio
                      ref="player"
                      :key="id"
                      controls
                      preload="none"
                      class="audio-native"
                      :src="'/api/v1/records' + path + '/audio'"
                      aria-label="녹음 원본"
                      @playing="measured && (measured.played = true)"
                    />
                    <button type="button" class="btn-text" style="display: inline-flex; align-items: center; gap: 6px" :disabled="downloading" @click="downloadAudio">
                      <Download :size="14" aria-hidden="true" />
                      <span>{{ downloading ? '다운로드 준비 중…' : '원본 다운로드' }}</span>
                    </button>
                    <p v-if="downloadError" class="rec-alert" role="alert">{{ downloadError }}</p>
                  </template>
                  <p v-else class="page-desc" style="margin-bottom: 0">녹음 없음 · 대본과 결과는 계속 볼 수 있어요.</p>
                </div>

                <div v-if="confirmed && !supplementDraft" class="section-block">
                  <div class="section-heading-row">
                    <h2 class="section-heading">대화 대본</h2>
                    <span class="section-meta">v{{ detail.transcript.version }} · {{ detail.transcript.turns.length }}개 발언</span>
                  </div>
                  <div class="transcript-pane">
                    <div
                      v-for="turn in detail.transcript.turns"
                      :key="turn.turnId"
                      class="transcript-turn"
                      :class="[
                        transcriptHighlights.get(turn.turnId) ? 'is-' + transcriptHighlights.get(turn.turnId).kind : '',
                        transcriptHighlights.get(turn.turnId)?.level || '',
                      ]"
                    >
                      <div class="turn-head">
                        <strong class="turn-speaker">{{ turn.speaker === detail.transcript.employeeSpeaker ? '직원' : '고객' }}</strong>
                        <span
                          v-if="transcriptHighlights.get(turn.turnId)"
                          class="turn-mark-label"
                          :class="['is-' + transcriptHighlights.get(turn.turnId).kind, transcriptHighlights.get(turn.turnId).level]"
                        >
                          · {{ highlightLabel(transcriptHighlights.get(turn.turnId)) }}
                        </span>
                        <span v-if="turn.origin === 'MANUAL'">· 직접 추가</span>
                        <span v-else-if="turn.origin === 'CORRECTED'">· 수정됨</span>
                        <button
                          v-if="isPlayableTurn(turn, detail.hasAudio)"
                          type="button"
                          class="turn-play-btn tabular-nums"
                          @click="listen(turn.startMs, turn.endMs)"
                        >
                          <Play :size="11" aria-hidden="true" />
                          <span>{{ clock(turn.startMs) }}</span>
                        </button>
                      </div>
                      <p class="turn-body">
                        <template v-if="splitQuote(turn.redactedText, transcriptHighlights.get(turn.turnId)?.quote).match">{{ splitQuote(turn.redactedText, transcriptHighlights.get(turn.turnId)?.quote).before }}<mark class="quote-mark">{{ splitQuote(turn.redactedText, transcriptHighlights.get(turn.turnId)?.quote).match }}</mark>{{ splitQuote(turn.redactedText, transcriptHighlights.get(turn.turnId)?.quote).after }}</template><template v-else>{{ turn.redactedText }}</template>
                      </p>
                    </div>
                    <div v-if="detail.transcript.contextRedacted" class="context-note-box">
                      <div class="context-note-head">
                        <strong>직접 적은 상황 설명</strong>
                        <span class="context-note-tag">녹취 원문 아님</span>
                      </div>
                      <p class="context-note-body">{{ detail.transcript.contextRedacted }}</p>
                    </div>
                  </div>
                </div>
              </div>

              <!-- 완료 기록 AI 추가 질문 챗봇 (#58, #79, #87) -->
              <div
                v-if="detail.status === 'COMPLETED' && detail.result"
                class="section-block chat-side-section"
                :class="{
                  'is-tab-hidden': isCompletedResult && detailTab !== 'chat',
                }"
              >
                <p v-if="chatBusy" class="page-desc" role="status">답변을 저장한 뒤 화면 이동과 삭제가 가능해요.</p>
                <RecordChat
                  v-show="!removal"
                  embedded
                  :blocked="!!removal"
                  :key="id"
                  :api="api"
                  :path="path"
                  @sending="chatBusy = $event"
                />
              </div>

              <div
                v-if="!waiting && !removal && !supplementDraft && !working && !draft && !chatBusy"
                class="action-row"
                :class="{ 'is-tab-hidden': isCompletedResult && detailTab !== 'transcript' }"
              >
                <button v-if="confirmed && detail.hasAudio" type="button" class="btn-text" @click="removal = 'audio'">
                  녹음만 삭제
                </button>
                <button type="button" class="btn-text" style="color: var(--status-danger-ink)" @click="removal = 'all'">
                  기록 전체 삭제
                </button>
              </div>

              <div v-if="removal" class="confirm-sheet" role="group" aria-label="삭제 확인">
                <strong>{{ removal === 'audio' ? '대본과 결과는 남기고 녹음만 삭제할까요?' : '녹음과 대본, 결과를 모두 삭제할까요?' }}</strong>
                <p>삭제하면 되돌릴 수 없어요.</p>
                <p v-if="detail.hasAudio">삭제 후에는 원음을 열 수 없어요. 외부 저장소를 쓰는 경우 파일 정리까지 시간이 걸릴 수 있어요.</p>
                <div class="action-row">
                  <button type="button" class="btn-outline" @vue:mounted="event => event.el.focus()" @click="removal = ''; focusPanel()">취소</button>
                  <button type="button" class="btn-danger" @click="remove">삭제하기</button>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- 분석 직후 풀스크린 요약 리빌 (부드러운 페이드아웃 전환) -->
      <Transition name="reveal-fade">
        <ResultReveal
          v-if="showReveal && detail?.status === 'COMPLETED' && detail?.result"
          :detail="detail"
          @done="showReveal = false"
        />
      </Transition>

      <!-- 오브(Orb) 로딩 오버레이 (AI 분석 대기 중에는 진상도감 퀴즈, STT는 단계별 문구 표시) -->
      <div v-if="waiting" class="orb-overlay" role="status">
        <WaitingQuiz v-if="isAnalysisWaiting" :member-id="props.memberId" :status-text="waiting" />
        <template v-else>
          <div class="orb-visual"></div>
          <div class="orb-text">{{ displayedWaiting }}</div>
        </template>
      </div>

      <!-- 전역 오류 배너 -->
      <div v-if="error" class="page-wrap" style="padding-top: 0">
        <div class="rec-alert" role="alert">
          <span>{{ error }}</span>
          <button v-if="id && ((!draft && !supplementing) || reloadSuggested)" type="button" class="btn-text" @click="(!draft || confirmReload()) && open(id)">
            {{ reloadSuggested ? '최신 기록 다시 열기' : '기록 다시 열기' }}
          </button>
          <button v-if="screen === 'history'" type="button" class="btn-text" @click="reloadHistory">다시 확인</button>
        </div>
      </div>

      <MeasurementPanel v-if="qa" :runs="runs" :current="measured" :draft="draft" @compare="qa.compare" />
    </main>

    <!-- 모바일 하단 미니멀 4탭바 -->
    <nav class="mobile-bottom-nav" aria-label="나의 공간">
      <button
        v-for="tab in mobileTabs"
        :key="tab.key"
        type="button"
        class="mobile-tab-btn"
        :disabled="active || !!waiting || chatBusy"
        :aria-current="(tab.key === screen || (tab.key === 'lounge' && isLoungeScreen) || (screen === 'detail' && tab.key === 'history')) ? 'page' : undefined"
        @click="navigate(tab.key)"
      >
        <component :is="tab.icon" :size="20" aria-hidden="true" />
        <span>{{ tab.label }}</span>
      </button>
    </nav>
  </div>
</template>
