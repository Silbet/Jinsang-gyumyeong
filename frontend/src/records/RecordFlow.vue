<script setup>
import { computed, nextTick, onBeforeUnmount, ref } from 'vue'
import { Mic, FolderClock, User, ChevronRight, Download, SlidersHorizontal, ArrowLeft } from 'lucide-vue-next'
import { recordApi, states, verdicts, message, validId, historyQuery } from './api.js'
import { measurement } from './measurement.js'
import MeasurementPanel from './MeasurementPanel.vue'
import VoiceCapture from './VoiceCapture.vue'
import TranscriptReview from './TranscriptReview.vue'
import AnalysisResult from './AnalysisResult.vue'
import './records.css'

const props = defineProps({ memberId: { type: Number, required: true } })
const emit = defineEmits(['expired', 'logout'])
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
const draft = ref(null)
const supplementing = ref(false)
const id = ref(null)
const measured = computed(() => qa?.forRecord(id.value))
const removal = ref('')
const title = ref(null)
const path = computed(() => '/' + id.value)
const working = computed(() => ['TRANSCRIBING', 'PROCESSING'].includes(detail.value?.status))
const confirmed = computed(() => !!detail.value?.transcript)
const canAnalyse = computed(() => confirmed.value && ['FAILED', 'PENDING_REVIEW'].includes(detail.value.status))
const isSevereDetail = computed(() => {
  const r = detail.value?.result
  return r?.employeeLevel === 'SEVERE' || r?.customerLevel === 'SEVERE'
})
const flaggedTurnIds = computed(() => {
  const set = new Set()
  detail.value?.result?.findings?.forEach(f => f.evidenceIds?.forEach(eid => set.add(eid)))
  return set
})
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
  { key: 'history', label: '내 기록', icon: FolderClock },
  { key: 'account', label: '내 정보', icon: User },
]
const dates = new Intl.DateTimeFormat('ko-KR', { dateStyle: 'medium', timeStyle: 'short' })
let poll, attempts = 0
let completedAfterRetry = null

function focusPanel() {
  nextTick(() => title.value?.focus({ preventScroll: false }))
}

function clear() {
  clearTimeout(poll)
  attempts = 0
  error.value = removal.value = ''
  reloadSuggested.value = false
  supplementing.value = false
  detail.value = draft.value = id.value = before.value = null
  entries.value = []
}

async function perform(label, work) {
  if (waiting.value) return
  clearTimeout(poll)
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
  const data = await api(query)
  if (!Array.isArray(data.items) || data.items.some(item => !validId(item.id))) throw new Error('List')
  entries.value.push(...data.items)
  before.value = data.nextBefore
}

function navigate(tab) {
  if (waiting.value || active.value) return
  if ((draft.value || supplementing.value)
    && !window.confirm('수정 중인 내용은 사라져요. 저장된 원본과 대본은 내 기록에 남아요. 이동할까요?')) return
  qa?.reset()
  const fromDetail = screen.value === 'detail'
  clear()
  if (tab !== 'history' || !fromDetail) clearFilters()
  else syncFilterInputs()
  screen.value = tab
  if (tab === 'history') perform('기록을 불러오고 있어요', list)
  focusPanel()
}

async function refresh() {
  const data = await api(path.value)
  if (data.recordId !== id.value || !Object.hasOwn(states, data.status)) throw new Error('Detail')
  detail.value = data
  qa?.result(data)
  if (!data.transcript && ['PENDING_REVIEW', 'NEEDS_ROLE'].includes(data.status)) {
    const text = await api(path.value + '/transcript')
    if (text.recordId !== id.value || !text.utterances?.length || text.maskState === 'REVIEWED') {
      throw new Error('Review changed')
    }
    draft.value = text
  }
  if (working.value && attempts++ < 40 && !abort.signal.aborted) {
    poll = setTimeout(() => perform('진행 상태를 확인하고 있어요', refresh), 3000)
  }
}

async function transcribe() {
  completedAfterRetry = () => !!draft.value || !!detail.value?.transcript
  const request = () => api(path.value + '/stt', { method: 'POST', timeout: 150000 })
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
  perform(start ? '대화를 글로 옮기고 있어요' : '기록을 열고 있어요', start ? transcribe : refresh)
  focusPanel()
}

async function analyse(versionNo) {
  if (!validId(versionNo)) throw new Error('Invalid version')
  completedAfterRetry = () => detail.value?.transcript?.version === versionNo &&
    ['COMPLETED', 'NEEDS_INFO'].includes(detail.value.status)
  waiting.value = '양측 발언과 근거를 살피고 있어요'
  const request = () => api(path.value + '/analyses', { method: 'POST', body: { versionNo }, timeout: 75000 })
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
    await refresh()
    if (detail.value.status === 'PENDING_REVIEW' && detail.value.transcript?.version === response.versionNo) {
      await analyse(response.versionNo)
    } else focusPanel()
  })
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
      await list()
    }
    focusPanel()
  })
}

function leave() {
  return !(active.value || draft.value || supplementing.value)
    || window.confirm('저장하지 않은 녹음이나 수정 내용이 사라져요. 로그아웃할까요?')
}
defineExpose({ leave, goHome: () => navigate('record') })
onBeforeUnmount(() => { clearTimeout(poll); abort.abort() })
const player = ref(null)
async function listen(startMs) {
  const audio = player.value
  if (!audio) return
  try {
    audio.currentTime = Math.max(0, startMs / 1000 - 0.5)
    await audio.play()
  } catch {
    error.value = '원본 재생 버튼으로 다시 들어 주세요.'
  }
}
</script>

<template>
  <div class="app-shell">
    <!-- PC 좌측 슬림 사이드바 (1024px+) -->
    <aside class="pc-sidebar" aria-label="주 메뉴">
      <div>
        <button type="button" class="side-brand" @click="navigate('record')">
          <span class="brand-dot"></span>
          <span>진상규명</span>
        </button>

        <nav class="side-nav">
          <button
            v-for="tab in tabs"
            :key="tab.key"
            type="button"
            class="side-nav-btn"
            :disabled="active || !!waiting"
            :aria-current="(tab.key === screen || (screen === 'detail' && tab.key === 'history')) ? 'page' : undefined"
            @click="navigate(tab.key)"
          >
            <component :is="tab.icon" :size="18" aria-hidden="true" />
            <span>{{ tab.label }}</span>
          </button>
        </nav>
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

      <!-- 2. 내 정보 -->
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

          <!-- Empty State -->
          <div v-if="!waiting && !error && !entries.length" class="section-block" style="text-align: center; padding: 56px 0">
            <p class="page-desc" style="margin-bottom: 18px">
              {{ hasActiveFilter ? '조건에 맞는 기록이 없어요. 필터를 바꿔 보세요.' : '아직 살펴본 대화가 없어요.' }}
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
              class="history-row"
              :disabled="!!waiting"
              @click="open(item.id)"
            >
              <div class="history-meta">
                <span class="history-date">{{ dates.format(new Date(item.savedAtUtc + 'Z')) }}</span>
                <span class="history-sub">{{ item.hasAudio ? '원본 보관 중' : '녹음 원본 삭제됨' }}</span>
              </div>
              <div style="display: flex; align-items: center; gap: 8px">
                <span class="status-chip">{{ verdicts[item.finalVerdict] || states[item.status] }}</span>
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

      <!-- 4. 상세 (대본 검토 / 분석 결과 — PC 2단 확장) -->
      <div v-else-if="screen === 'detail' && detail" style="position: relative; flex: 1" :class="{ 'safety-mode': isSevereDetail }">
        <div class="aura-backdrop" :class="{ 'safety-mode': isSevereDetail }" aria-hidden="true"></div>
        <div class="page-wrap">
          <button
            type="button"
            class="btn-text"
            style="display: inline-flex; align-items: center; gap: 4px; text-decoration: none; margin-bottom: 12px"
            @click="navigate('history')"
          >
            <ArrowLeft :size="16" aria-hidden="true" /> 내 기록으로
          </button>

          <div :class="{ 'detail-two-col': (detail.result || detail.status === 'NEEDS_INFO') && !supplementDraft && !draft }">
            <!-- 좌측(모바일 메인) 컬럼 -->
            <div>
              <template v-if="!waiting">
                <template v-if="supplementDraft">
                  <span class="eyebrow-label"><span class="brand-dot"></span> 02 · 대본·상황 보완</span>
                  <h1 class="page-title">빠진 맥락을 보완해 주세요</h1>
                </template>
                <AnalysisResult
                  v-else-if="detail.result || detail.status === 'NEEDS_INFO'"
                  :detail="detail"
                  :busy="!!waiting || !!removal"
                  @supplement="removal = ''; supplementing = true; focusPanel()"
                />
                <template v-else-if="draft">
                  <span class="eyebrow-label"><span class="brand-dot"></span> 02 · 대본 검토</span>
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

              <template v-if="!waiting && !removal && !supplementDraft">
                <div v-if="working || canAnalyse || (!confirmed && ['STORED', 'FAILED'].includes(detail.status) && detail.hasAudio)" style="margin-top: 16px">
                  <button v-if="working" type="button" class="btn-outline" style="width: 100%" @click="perform('상태를 확인하고 있어요', refresh)">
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

              <TranscriptReview
                v-if="draft"
                v-show="!removal"
                :key="draft.revisionId"
                :has-audio="detail.hasAudio"
                :transcript="draft"
                :busy="!!waiting"
                @listen="listen"
                @confirm="confirmReview"
                @discard="removal = 'all'"
              />
              <TranscriptReview
                v-else-if="supplementDraft"
                :key="supplementDraft.revisionId"
                :has-audio="detail.hasAudio"
                :transcript="supplementDraft"
                mode="supplement"
                :busy="!!waiting"
                @listen="listen"
                @confirm="submitSupplement"
                @cancel="supplementing = false; focusPanel()"
              />
            </div>

            <!-- 우측(PC 2단 확장 시 대본·원본 관리 패널 / 모바일에서는 하단 흐름) -->
            <div>
              <div class="section-block" style="padding-top: 16px">
                <div class="section-kicker">
                  <span>녹음 정보 및 원본</span>
                  <span class="tabular-nums">{{ dates.format(new Date(detail.recordedAt)) }}</span>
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
                  <a
                    class="btn-outline"
                    :href="'/api/v1/records' + path + '/audio?download=true'"
                    download
                    @click="measured && (measured.downloadClicked = true)"
                  >
                    <Download :size="15" aria-hidden="true" /> 원본 다운로드
                  </a>
                </template>
                <p v-else class="page-desc" style="margin-bottom: 0">원본 녹음은 삭제되었어요. 대본과 결과는 계속 볼 수 있어요.</p>
              </div>

              <!-- 검토한 대본 (PC 2단에서는 바로 펼쳐져 근거 하이라이트 확인) -->
              <div v-if="confirmed && !supplementDraft" class="section-block">
                <div class="section-kicker">
                  <span>대화 대본 · 근거 하이라이트</span>
                  <span>v{{ detail.transcript.version }}</span>
                </div>
                <div class="transcript-pane">
                  <div
                    v-for="turn in detail.transcript.turns"
                    :key="turn.turnId"
                    class="transcript-turn"
                    :class="{ flagged: flaggedTurnIds.has(turn.turnId) }"
                  >
                    <div class="turn-head">
                      <strong>{{ turn.speaker === detail.transcript.employeeSpeaker ? '직원' : '고객' }}</strong>
                      <span v-if="flaggedTurnIds.has(turn.turnId)" style="color: var(--status-warn-ink); font-weight: 700">· 근거 발언</span>
                      <span v-if="turn.origin === 'MANUAL'">· 직접 추가</span>
                      <span v-else-if="turn.origin === 'CORRECTED'">· 수정됨</span>
                    </div>
                    <p style="margin: 0; font-size: 14px; line-height: 1.55">{{ turn.redactedText }}</p>
                  </div>
                  <p v-if="detail.transcript.contextRedacted" class="banner-notice" style="margin-top: 8px">
                    사용자 추가 상황 설명 (녹취 원문 아님): {{ detail.transcript.contextRedacted }}
                  </p>
                </div>
              </div>

              <div v-if="!waiting && !removal && !supplementDraft && !working && !draft" class="action-row">
                <button v-if="confirmed && detail.hasAudio" type="button" class="btn-text" @click="removal = 'audio'">
                  녹음만 삭제
                </button>
                <button type="button" class="btn-text" style="color: var(--status-danger-ink)" @click="removal = 'all'">
                  기록 전체 삭제
                </button>
              </div>

              <div v-if="removal" class="confirm-sheet">
                <strong>{{ removal === 'audio' ? '대본과 결과는 남기고 녹음만 삭제할까요?' : '녹음과 대본, 결과를 모두 삭제할까요?' }}</strong>
                <p>삭제하면 되돌릴 수 없어요.</p>
                <div class="action-row">
                  <button type="button" class="btn-outline" @click="removal = ''">취소</button>
                  <button type="button" class="btn-danger" @click="remove">삭제하기</button>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- 오브(Orb) 로딩 오버레이 -->
      <div v-if="waiting" class="orb-overlay" role="status">
        <div class="orb-visual"></div>
        <div class="orb-text">{{ waiting }}</div>
      </div>

      <!-- 전역 오류 배너 -->
      <div v-if="error" class="page-wrap" style="padding-top: 0">
        <div class="rec-alert" role="alert">
          <span>{{ error }}</span>
          <button v-if="id && !draft && (!supplementing || reloadSuggested)" type="button" class="btn-text" @click="open(id)">
            {{ reloadSuggested ? '최신 기록 다시 열기' : '기록 다시 열기' }}
          </button>
          <button v-if="screen === 'history'" type="button" class="btn-text" @click="reloadHistory">다시 확인</button>
        </div>
      </div>

      <MeasurementPanel v-if="qa" :runs="runs" :current="measured" @compare="qa.compare" />
    </main>

    <!-- 모바일 하단 미니멀 3탭바 (녹음 진행 중엔 몰입을 위해 숨김) -->
    <nav v-if="!active" class="mobile-bottom-nav" aria-label="나의 공간">
      <button
        v-for="tab in tabs"
        :key="tab.key"
        type="button"
        class="mobile-tab-btn"
        :disabled="!!waiting"
        :aria-current="(tab.key === screen || (screen === 'detail' && tab.key === 'history')) ? 'page' : undefined"
        @click="navigate(tab.key)"
      >
        <component :is="tab.icon" :size="20" aria-hidden="true" />
        <span>{{ tab.label }}</span>
      </button>
    </nav>
  </div>
</template>
