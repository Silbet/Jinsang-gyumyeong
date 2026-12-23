<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ArrowLeft, ArrowRight, ChevronDown, ChevronUp, Lock } from 'lucide-vue-next'
import { verdicts } from './api.js'
import {
  VERDICT_CHOICES, buildTallyRows, canOpenStep2, dailyApi, dailyMessage, fetchDailyCase,
  formatCaseDate, initialActiveStep, shortDatePill, speakerLabel, submitDailyVote, verdictClass,
} from './daily.js'

const props = defineProps({ memberId: { type: Number, required: true } })
const emit = defineEmits(['expired'])

const abort = new AbortController()
const api = dailyApi(props.memberId, abort.signal)

const loading = ref(true)
const submitting = ref(false)
const error = ref('')
const item = ref(null)
const selectedDate = ref('')
const activeStep = ref(1)
const showRecap = ref(false)
const stepAnchor = ref(null)
const step1TabEl = ref(null)
const step2TabEl = ref(null)
let requestGen = 0

const step2Unlocked = computed(() => canOpenStep2(item.value))
const myVerdictChanged = computed(() =>
  Boolean(
    item.value?.myStage1Verdict
    && item.value?.myStage2Verdict
    && item.value.myStage1Verdict !== item.value.myStage2Verdict
  )
)
const stage1Rows = computed(() =>
  buildTallyRows(item.value?.stage1Reveal?.tally, item.value?.myStage1Verdict)
)
const stage2Rows = computed(() =>
  buildTallyRows(item.value?.stage2Reveal?.tally, item.value?.myStage2Verdict, item.value?.stage1Reveal?.tally)
)
const stage1Segments = computed(() => stage1Rows.value.filter(row => row.percent > 0))
const stage2Segments = computed(() => stage2Rows.value.filter(row => row.percent > 0))

function prefersReducedMotion() {
  return typeof window !== 'undefined' && window.matchMedia?.('(prefers-reduced-motion: reduce)').matches
}

function switchStep(step, scroll = false) {
  if (step === 2 && !step2Unlocked.value) return
  activeStep.value = step
  if (step === 1) showRecap.value = false
  if (scroll) {
    nextTick(() => stepAnchor.value?.scrollIntoView?.({
      behavior: prefersReducedMotion() ? 'auto' : 'smooth',
      block: 'start',
    }))
  }
}

function onTabKeydown(event) {
  if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return
  if (!step2Unlocked.value) return
  event.preventDefault()
  const nextStep = activeStep.value === 1 ? 2 : 1
  switchStep(nextStep)
  nextTick(() => {
    const target = nextStep === 1 ? step1TabEl.value : step2TabEl.value
    target?.focus?.()
  })
}

async function load(date = '') {
  const gen = ++requestGen
  loading.value = true
  error.value = ''
  try {
    const data = await fetchDailyCase(api, date)
    if (gen !== requestGen || abort.signal.aborted) return
    item.value = data
    selectedDate.value = data.caseDate
    activeStep.value = initialActiveStep(data)
    showRecap.value = false
  } catch (err) {
    if (gen !== requestGen || abort.signal.aborted) return
    if (err?.status === 401) {
      emit('expired')
      return
    }
    error.value = dailyMessage(err)
  } finally {
    if (gen === requestGen) loading.value = false
  }
}

async function castVote(stage, verdict) {
  if (!item.value || loading.value || submitting.value) return
  const gen = ++requestGen
  submitting.value = true
  error.value = ''
  try {
    const updated = await submitDailyVote(api, {
      caseDate: item.value.caseDate,
      caseCode: item.value.caseCode,
      stage,
      verdict,
    })
    if (gen !== requestGen || abort.signal.aborted) return
    item.value = updated
    activeStep.value = stage
  } catch (err) {
    if (gen !== requestGen || abort.signal.aborted) return
    if (err?.status === 401) {
      emit('expired')
      return
    }
    error.value = dailyMessage(err)
  } finally {
    if (gen === requestGen) submitting.value = false
  }
}

onMounted(() => load(''))
onBeforeUnmount(() => abort.abort())
</script>

<template>
  <div class="daily-root">
    <div class="aura-backdrop" aria-hidden="true"></div>
    <div class="page-wrap animate-pop-in">
      <header class="daily-head">
        <span class="daily-kicker">오늘의 진상 사건</span>
        <h1 class="page-title daily-title">같은 상황, 당신의 판정은?</h1>
        <p class="daily-sub">1차 판정을 마치면 숨겨진 반전 상황이 열려요.</p>
      </header>

      <div v-if="item?.availableDates?.length" class="date-strip" role="group" aria-label="최근 7일 사건 날짜 선택">
        <button
          v-for="d in item.availableDates"
          :key="d"
          type="button"
          class="date-tab tabular-nums"
          :class="{ 'is-active': d === item.caseDate }"
          :aria-pressed="d === item.caseDate"
          :disabled="loading || submitting"
          @click="load(d)"
        >
          {{ shortDatePill(d, item.todayDate) }}
        </button>
      </div>

      <p v-if="loading && !item" class="page-desc" role="status">오늘의 사건을 불러오고 있어요.</p>

      <div v-else-if="error && !item" class="rec-alert" role="alert">
        <span>{{ error }}</span>
        <button type="button" class="btn-text" @click="load(selectedDate)">다시 불러오기</button>
      </div>

      <article v-else-if="item" class="case-sheet" :aria-busy="loading || submitting">
        <p v-if="error" class="rec-alert" role="alert">{{ error }}</p>

        <!-- 사건 헤더 + STEP 1/2 판정 도장 탭 -->
        <header ref="stepAnchor" class="case-header">
          <div class="case-meta">
            <span class="case-cat">{{ item.category }}</span>
            <span class="case-date tabular-nums">{{ formatCaseDate(item.caseDate, item.todayDate) }}</span>
          </div>
          <h2 class="case-title">{{ item.title }}</h2>

          <div class="step-docket" role="tablist" aria-label="판정 단계 전환" @keydown="onTabKeydown">
            <button
              id="daily-tab-step1"
              ref="step1TabEl"
              type="button"
              role="tab"
              class="step-tab"
              :class="{ 'is-active': activeStep === 1, 'is-done': Boolean(item.myStage1Verdict) }"
              :aria-selected="activeStep === 1"
              aria-controls="daily-panel-step1"
              :tabindex="activeStep === 1 ? 0 : -1"
              @click="switchStep(1)"
            >
              <span class="step-meta">
                <span class="step-num">STEP 1</span>
                <span class="step-name">1차 판정</span>
              </span>
              <span
                v-if="item.myStage1Verdict && verdicts[item.myStage1Verdict]"
                :key="`s1-${item.caseDate}-${item.myStage1Verdict}`"
                class="verdict-stamp is-step1"
                :class="verdictClass('tone', item.myStage1Verdict)"
              >
                {{ verdicts[item.myStage1Verdict] }}
              </span>
              <span v-else class="step-status">판정 전</span>
            </button>

            <button
              id="daily-tab-step2"
              ref="step2TabEl"
              type="button"
              role="tab"
              class="step-tab"
              :class="{
                'is-active': activeStep === 2,
                'is-done': Boolean(item.myStage2Verdict),
                'is-locked': !step2Unlocked,
              }"
              :aria-selected="activeStep === 2"
              aria-controls="daily-panel-step2"
              :tabindex="activeStep === 2 ? 0 : -1"
              :disabled="!step2Unlocked"
              @click="switchStep(2)"
            >
              <span class="step-meta">
                <span class="step-num">
                  <Lock v-if="!step2Unlocked" :size="11" aria-hidden="true" />
                  STEP 2
                </span>
                <span class="step-name">반전 재판정</span>
              </span>
              <span
                v-if="item.myStage2Verdict && verdicts[item.myStage2Verdict]"
                :key="`s2-${item.caseDate}-${item.myStage2Verdict}`"
                class="verdict-stamp is-step2"
                :class="verdictClass('tone', item.myStage2Verdict)"
              >
                {{ verdicts[item.myStage2Verdict] }}
              </span>
              <span v-else-if="!step2Unlocked" class="step-status">1차 후 공개</span>
              <span v-else class="step-status is-ready">열어보기</span>
            </button>
          </div>
        </header>

        <!-- ==================== STEP 1 ==================== -->
        <section
          v-if="activeStep === 1"
          id="daily-panel-step1"
          class="step-body animate-pop-in"
          role="tabpanel"
          aria-labelledby="daily-tab-step1"
        >
          <div class="scenario-block">
            <p class="case-scenario">{{ item.initialScenario }}</p>
            <div class="transcript-list">
              <div
                v-for="(line, idx) in item.initialDialogue"
                :key="idx"
                class="transcript-line"
                :class="line.speaker === 'EMPLOYEE' ? 'is-emp' : 'is-cust'"
              >
                <span class="speaker-label">{{ speakerLabel(line.speaker) }}</span>
                <p class="speech-text">“{{ line.text }}”</p>
              </div>
            </div>
          </div>

          <!-- 1차 투표 전 -->
          <div v-if="!item.myStage1Verdict" class="vote-section">
            <div class="vote-head">
              <strong>지금까지의 상황만 보면 어떤 쪽인가요?</strong>
              <span>선택하면 AI 근거와 투표 결과가 열려요</span>
            </div>
            <div class="choice-grid">
              <button
                v-for="choice in VERDICT_CHOICES"
                :key="choice.code"
                type="button"
                class="choice-btn"
                :disabled="loading || submitting"
                @click="castVote(1, choice.code)"
              >
                <span class="choice-label">{{ choice.label }}</span>
                <span class="choice-hint">{{ choice.hint }}</span>
              </button>
            </div>
          </div>

          <!-- 1차 투표 완료 결과 -->
          <div v-else-if="item.stage1Reveal" class="result-section animate-pop-in">
            <div class="verdict-strip">
              <div class="verdict-col">
                <span class="verdict-kicker">내 1차 판정</span>
                <strong
                  class="verdict-value"
                  :class="verdictClass('tone', item.myStage1Verdict)"
                >
                  {{ verdicts[item.myStage1Verdict] ?? '' }}
                </strong>
              </div>
              <div class="verdict-col">
                <span class="verdict-kicker">AI 참고 판정</span>
                <strong
                  class="verdict-value"
                  :class="verdictClass('tone', item.stage1Reveal.judgment?.verdict)"
                >
                  {{ verdicts[item.stage1Reveal.judgment?.verdict] ?? '' }}
                </strong>
              </div>
            </div>

            <div class="result-columns">
              <div class="insight-col">
                <h3 class="col-heading">AI 판정 근거</h3>
                <p class="insight-summary">{{ item.stage1Reveal.judgment?.summary }}</p>
                <ul class="reason-list">
                  <li v-for="(reason, idx) in item.stage1Reveal.judgment?.reasons ?? []" :key="idx">{{ reason }}</li>
                </ul>
              </div>

              <div class="tally-col">
                <div class="col-heading-row">
                  <h3 class="col-heading">1차 투표</h3>
                  <span class="total-votes tabular-nums">{{ item.stage1Reveal.tally?.totalVotes ?? 0 }}명 참여</span>
                </div>

                <div class="stacked-bar" role="img" :aria-label="`총 ${item.stage1Reveal.tally?.totalVotes ?? 0}명 1차 투표 분포`">
                  <div
                    v-for="row in stage1Segments"
                    :key="row.code"
                    class="stacked-seg"
                    :class="verdictClass('seg', row.code)"
                    :style="{ width: row.percent + '%' }"
                  ></div>
                </div>

                <ul class="tally-list">
                  <li v-for="row in stage1Rows" :key="row.code" class="tally-row" :class="{ 'is-mine': row.isMine }">
                    <span class="tally-name">
                      <span class="tally-swatch" :class="verdictClass('seg', row.code)" aria-hidden="true"></span>
                      <span>{{ row.label }}</span>
                      <span v-if="row.isMine" class="mine-marker">내 선택</span>
                    </span>
                    <span class="tally-stat tabular-nums">
                      <strong>{{ row.percent }}%</strong>
                    </span>
                  </li>
                </ul>
              </div>
            </div>

            <div v-if="step2Unlocked" class="step-next-row">
              <p class="step-next-copy">
                {{ item.myStage2Verdict ? '반전 추가 상황과 2차 최종 결과를 확인해 보세요.' : '아직 공개되지 않은 반전 추가 상황이 있어요.' }}
              </p>
              <button type="button" class="step-next-btn" @click="switchStep(2, true)">
                <span>{{ item.myStage2Verdict ? '2차 최종 결과 보기' : '반전 상황 보고 재판정하기' }}</span>
                <ArrowRight :size="15" aria-hidden="true" />
              </button>
            </div>
          </div>
        </section>

        <!-- ==================== STEP 2 ==================== -->
        <section
          v-else-if="activeStep === 2 && item.extraContext"
          id="daily-panel-step2"
          class="step-body animate-pop-in"
          role="tabpanel"
          aria-labelledby="daily-tab-step2"
        >
          <!-- 접이식 1차 상황 다시 보기 -->
          <div class="recap-section">
            <button
              type="button"
              class="recap-toggle"
              :aria-expanded="showRecap"
              aria-controls="daily-recap-panel"
              @click="showRecap = !showRecap"
            >
              <span>1차 상황 다시 보기</span>
              <ChevronUp v-if="showRecap" :size="16" aria-hidden="true" />
              <ChevronDown v-else :size="16" aria-hidden="true" />
            </button>
            <div v-if="showRecap" id="daily-recap-panel" class="recap-body">
              <p class="case-scenario is-muted">{{ item.initialScenario }}</p>
              <div class="transcript-list">
                <div
                  v-for="(line, idx) in item.initialDialogue"
                  :key="idx"
                  class="transcript-line is-compact"
                  :class="line.speaker === 'EMPLOYEE' ? 'is-emp' : 'is-cust'"
                >
                  <span class="speaker-label">{{ speakerLabel(line.speaker) }}</span>
                  <p class="speech-text">“{{ line.text }}”</p>
                </div>
              </div>
            </div>
          </div>

          <!-- 반전 추가 상황 -->
          <div class="scenario-block is-twist">
            <span class="twist-kicker">반전 · 추가 공개된 상황</span>
            <p class="case-scenario">{{ item.extraContext.summary }}</p>
            <div class="transcript-list">
              <div
                v-for="(line, idx) in item.extraContext.dialogue"
                :key="idx"
                class="transcript-line"
                :class="line.speaker === 'EMPLOYEE' ? 'is-emp' : 'is-cust'"
              >
                <span class="speaker-label">{{ speakerLabel(line.speaker) }}</span>
                <p class="speech-text">“{{ line.text }}”</p>
              </div>
            </div>
          </div>

          <!-- 2차 재판정 투표 전 -->
          <div v-if="!item.myStage2Verdict" class="vote-section">
            <div class="vote-head">
              <strong>추가 상황을 본 지금, 최종 판정은 어떤 쪽인가요?</strong>
            </div>
            <div class="choice-grid">
              <button
                v-for="choice in VERDICT_CHOICES"
                :key="choice.code"
                type="button"
                class="choice-btn"
                :class="{ 'was-stage1': item.myStage1Verdict === choice.code }"
                :disabled="loading || submitting"
                @click="castVote(2, choice.code)"
              >
                <span class="choice-label-row">
                  <span class="choice-label">{{ choice.label }}</span>
                  <span v-if="item.myStage1Verdict === choice.code" class="prev-marker">1차 선택</span>
                </span>
                <span class="choice-hint">{{ choice.hint }}</span>
              </button>
            </div>
          </div>

          <!-- 2차 최종 결과 -->
          <div v-else-if="item.stage2Reveal" class="result-section animate-pop-in">
            <div class="verdict-strip">
              <div class="verdict-col">
                <span class="verdict-kicker">내 판정 변화</span>
                <div class="verdict-flow">
                  <template v-if="myVerdictChanged">
                    <span class="verdict-prev">{{ verdicts[item.myStage1Verdict] ?? '' }}</span>
                    <ArrowRight :size="15" class="inline-arrow" aria-hidden="true" />
                    <strong
                      class="verdict-value"
                      :class="verdictClass('tone', item.myStage2Verdict)"
                    >
                      {{ verdicts[item.myStage2Verdict] ?? '' }}
                    </strong>
                  </template>
                  <template v-else>
                    <strong
                      class="verdict-value"
                      :class="verdictClass('tone', item.myStage2Verdict)"
                    >
                      {{ verdicts[item.myStage2Verdict] ?? '' }}
                    </strong>
                    <span class="verdict-keep">판정 유지</span>
                  </template>
                </div>
              </div>

              <div class="verdict-col">
                <span class="verdict-kicker">AI 최종 판정</span>
                <strong
                  class="verdict-value"
                  :class="verdictClass('tone', item.stage2Reveal.judgment?.verdict)"
                >
                  {{ verdicts[item.stage2Reveal.judgment?.verdict] ?? '' }}
                </strong>
              </div>
            </div>

            <div class="result-columns">
              <div class="insight-col">
                <h3 class="col-heading">AI 최종 근거</h3>
                <p class="insight-summary">{{ item.stage2Reveal.judgment?.summary }}</p>
                <div v-if="item.stage2Reveal.judgment?.changeNote" class="change-note">
                  <strong>판정이 바뀐 이유</strong>
                  <p>{{ item.stage2Reveal.judgment.changeNote }}</p>
                </div>
                <ul class="reason-list">
                  <li v-for="(reason, idx) in item.stage2Reveal.judgment?.reasons ?? []" :key="idx">{{ reason }}</li>
                </ul>
              </div>

              <div class="tally-col">
                <div class="col-heading-row">
                  <h3 class="col-heading">2차 최종 투표</h3>
                  <span class="total-votes tabular-nums">{{ item.stage2Reveal.tally?.totalVotes ?? 0 }}명 참여</span>
                </div>

                <div class="stacked-bar" role="img" :aria-label="`총 ${item.stage2Reveal.tally?.totalVotes ?? 0}명 2차 투표 분포`">
                  <div
                    v-for="row in stage2Segments"
                    :key="row.code"
                    class="stacked-seg"
                    :class="verdictClass('seg', row.code)"
                    :style="{ width: row.percent + '%' }"
                  ></div>
                </div>

                <ul class="tally-list">
                  <li v-for="row in stage2Rows" :key="row.code" class="tally-row" :class="{ 'is-mine': row.isMine }">
                    <span class="tally-name">
                      <span class="tally-swatch" :class="verdictClass('seg', row.code)" aria-hidden="true"></span>
                      <span>{{ row.label }}</span>
                      <span v-if="row.isMine" class="mine-marker">내 선택</span>
                    </span>
                    <span class="tally-stat tabular-nums">
                      <strong>{{ row.percent }}%</strong>
                      <span
                        class="delta-text"
                        :class="row.diff > 0 ? 'is-up' : row.diff < 0 ? 'is-down' : 'is-flat'"
                      >
                        <template v-if="row.diff === 0">
                          <span aria-hidden="true">—</span>
                          <span class="sr-only">{{ row.deltaText }}</span>
                        </template>
                        <template v-else>{{ row.deltaText }}</template>
                      </span>
                    </span>
                  </li>
                </ul>
              </div>
            </div>

            <div class="step-back-row">
              <button type="button" class="step-back-link" @click="switchStep(1, true)">
                <ArrowLeft :size="14" aria-hidden="true" />
                <span>1차 판정 결과 다시 보기</span>
              </button>
            </div>
          </div>
        </section>

        <p class="daily-disclaimer">{{ item.disclaimer }}</p>
      </article>
    </div>
  </div>
</template>

<style scoped>
.daily-root {
  --tone-customer-ink: #C83228;
  --tone-employee-ink: #1E4DB7;
  --tone-both-ink: #6D3FC7;
  --tone-neither-ink: #0E7C66;
  --ink-subtle: #666670;
  position: relative;
  flex: 1;
}

.daily-head {
  margin-bottom: 18px;
}

.daily-kicker {
  display: inline-block;
  margin-bottom: 6px;
  font-size: 12px;
  font-weight: 800;
  letter-spacing: 0.02em;
  color: var(--tone-customer-ink);
}

.daily-title {
  margin-bottom: 6px;
}

.daily-sub {
  margin: 0;
  font-size: 14.5px;
  line-height: 1.55;
  color: var(--ink-secondary);
}

/* 평면 1줄 날짜 탭 스트립 (360px 모바일 가로 스크롤 허용으로 밑줄 유지) */
.date-strip {
  display: flex;
  flex-wrap: nowrap;
  gap: 18px;
  margin-bottom: 24px;
  border-bottom: 1px solid var(--hairline);
  overflow-x: auto;
  scrollbar-width: none;
}

.date-strip::-webkit-scrollbar {
  display: none;
}

.date-tab {
  flex-shrink: 0;
  white-space: nowrap;
  padding: 9px 2px 10px;
  margin-bottom: -1px;
  border: none;
  border-bottom: 2px solid transparent;
  background: transparent;
  font-family: inherit;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink-subtle);
  cursor: pointer;
  transition: color 0.15s ease, border-color 0.15s ease;
}

.date-tab:hover:not(:disabled) {
  color: var(--ink-primary);
}

.date-tab.is-active {
  color: var(--ink-primary);
  font-weight: 800;
  border-bottom-color: var(--ink-primary);
}

.date-tab:disabled {
  opacity: 0.45;
  cursor: default;
}

/* 사건 조서 본문 컨테이너 (중첩 카드 없이 구분선과 여백 중심) */
.case-sheet {
  display: flex;
  flex-direction: column;
}

.case-header {
  display: flex;
  flex-direction: column;
}

.case-meta {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
}

.case-cat {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-secondary);
}

.case-date {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-subtle);
}

.case-title {
  margin: 0 0 18px;
  font-size: 22px;
  font-weight: 800;
  letter-spacing: -0.03em;
  line-height: 1.32;
  color: var(--ink-primary);
}

@media (min-width: 640px) {
  .case-title {
    font-size: 25px;
  }
}

/* 2단계 도장 스텝 바 */
.step-docket {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  border-top: 2px solid var(--ink-primary);
  border-bottom: 1px solid rgba(20, 20, 22, 0.14);
}

.step-tab {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  min-width: 0;
  min-height: 68px;
  padding: 13px 16px;
  border: none;
  background: #F7F7F8;
  font-family: inherit;
  text-align: left;
  cursor: pointer;
  transition: background 0.15s ease;
}

.step-tab:first-child {
  border-right: 1px solid rgba(20, 20, 22, 0.1);
}

.step-tab:focus-visible {
  z-index: 1;
  outline-offset: -2px;
}

.step-tab:hover:not(:disabled):not(.is-active) {
  background: #F1F1F3;
}

.step-tab.is-active {
  background: #FFFFFF;
  box-shadow: inset 0 -2.5px 0 var(--ink-primary);
}

.step-tab.is-locked {
  opacity: 0.52;
  cursor: not-allowed;
}

.step-meta {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.step-num {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  font-weight: 800;
  letter-spacing: 0.06em;
  color: var(--ink-subtle);
}

.step-tab.is-active .step-num {
  color: var(--tone-customer-ink);
}

.step-name {
  font-size: 15px;
  font-weight: 800;
  letter-spacing: -0.02em;
  color: var(--ink-secondary);
  white-space: nowrap;
}

.step-tab.is-active .step-name {
  color: var(--ink-primary);
}

.step-status {
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-subtle);
  white-space: nowrap;
}

.step-status.is-ready {
  color: var(--tone-customer-ink);
  font-weight: 800;
}

/* 인주 판정 도장 */
.verdict-stamp {
  --stamp-rot: -4.5deg;
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  padding: 5px 10px;
  border: 2px solid currentColor;
  border-radius: 3px;
  background: color-mix(in srgb, currentColor 5%, transparent);
  font-size: 12.5px;
  font-weight: 900;
  letter-spacing: 0.04em;
  line-height: 1.1;
  white-space: nowrap;
  transform: rotate(var(--stamp-rot));
  animation: stampHit 0.28s cubic-bezier(0.2, 0.9, 0.3, 1.05) both;
  user-select: none;
}

.verdict-stamp::before {
  content: '';
  position: absolute;
  inset: 2px;
  border: 1px solid currentColor;
  border-radius: 1px;
  opacity: 0.32;
  pointer-events: none;
}

.verdict-stamp.is-step2 {
  --stamp-rot: -3deg;
}

.step-tab:not(.is-active) .verdict-stamp {
  background: transparent;
}

@keyframes stampHit {
  0% {
    opacity: 0;
    transform: scale(1.42) rotate(calc(var(--stamp-rot) - 5deg));
  }
  70% {
    opacity: 1;
    transform: scale(0.95) rotate(var(--stamp-rot));
  }
  100% {
    opacity: 1;
    transform: scale(1) rotate(var(--stamp-rot));
  }
}

@media (prefers-reduced-motion: reduce) {
  .verdict-stamp {
    animation: none;
  }
}

@media (max-width: 560px) {
  .step-tab {
    flex-direction: column;
    align-items: flex-start;
    justify-content: center;
    gap: 8px;
    padding: 12px;
    min-height: 76px;
  }

  .step-name {
    font-size: 14px;
  }

  .verdict-stamp {
    padding: 4px 8px;
    font-size: 11.5px;
  }
}

/* 판정 톤 컬러 (도장 · 판정 텍스트 · 투표 그래프 100% 통일) */
.tone-customer { color: var(--tone-customer-ink); }
.tone-employee { color: var(--tone-employee-ink); }
.tone-both { color: var(--tone-both-ink); }
.tone-neither { color: var(--tone-neither-ink); }

.seg-customer { background: var(--tone-customer-ink); }
.seg-employee { background: var(--tone-employee-ink); }
.seg-both { background: var(--tone-both-ink); }
.seg-neither { background: var(--tone-neither-ink); }

/* 스텝 본문 */
.step-body {
  display: flex;
  flex-direction: column;
}

/* 접이식 1차 상황 다시 보기 */
.recap-section {
  border-bottom: 1px solid var(--hairline);
}

.recap-toggle {
  width: 100%;
  padding: 13px 2px;
  border: none;
  background: transparent;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-family: inherit;
  font-size: 13.5px;
  font-weight: 700;
  color: var(--ink-secondary);
  cursor: pointer;
  transition: color 0.15s ease;
}

.recap-toggle:hover {
  color: var(--ink-primary);
}

.recap-body {
  padding: 4px 0 20px 14px;
  border-left: 2px solid var(--hairline);
  margin-bottom: 6px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

/* 사건 상황 + 대사 녹취록 */
.scenario-block {
  padding: 24px 0 26px;
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.scenario-block.is-twist {
  margin-top: 22px;
  margin-bottom: 26px;
  padding: 2px 0 2px 18px;
  border-left: 3px solid var(--tone-customer-ink);
  gap: 14px;
}

.twist-kicker {
  font-size: 12.5px;
  font-weight: 800;
  letter-spacing: 0.01em;
  color: var(--tone-customer-ink);
}

.case-scenario {
  margin: 0;
  font-size: 15.5px;
  font-weight: 500;
  line-height: 1.72;
  color: var(--ink-primary);
}

.case-scenario.is-muted {
  font-size: 14.5px;
  color: var(--ink-secondary);
}

.transcript-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.transcript-line {
  display: grid;
  grid-template-columns: 36px 1fr;
  align-items: baseline;
  gap: 12px;
  padding: 2px 0 2px 12px;
  border-left: 2px solid rgba(20, 20, 22, 0.16);
}

.transcript-line.is-cust {
  border-left-color: rgba(200, 50, 40, 0.42);
}

.transcript-line.is-compact {
  gap: 10px;
}

.speaker-label {
  font-size: 13px;
  font-weight: 800;
  color: var(--ink-secondary);
}

.transcript-line.is-cust .speaker-label {
  color: var(--tone-customer-ink);
}

.speech-text {
  margin: 0;
  font-size: 15px;
  font-weight: 500;
  line-height: 1.62;
  color: var(--ink-primary);
}

.transcript-line.is-compact .speech-text {
  font-size: 14px;
  color: var(--ink-secondary);
}

/* 투표 영역 */
.vote-section {
  padding-top: 22px;
  border-top: 1px solid rgba(20, 20, 22, 0.12);
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.vote-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 4px 12px;
}

.vote-head strong {
  font-size: 16px;
  font-weight: 800;
  letter-spacing: -0.02em;
  color: var(--ink-primary);
}

.vote-head span {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-subtle);
}

.choice-grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 10px;
}

@media (min-width: 560px) {
  .choice-grid {
    grid-template-columns: 1fr 1fr;
  }
}

.choice-btn {
  min-height: 64px;
  padding: 14px 16px;
  border-radius: 6px;
  border: 1px solid rgba(20, 20, 22, 0.16);
  background: var(--surface-white);
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  text-align: left;
  font-family: inherit;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.choice-btn:hover:not(:disabled) {
  border-color: var(--ink-primary);
  background: #FAFAFB;
}

.choice-btn.was-stage1 {
  border-color: rgba(200, 50, 40, 0.45);
  background: #FFFBF9;
}

.choice-btn:disabled {
  opacity: 0.5;
  cursor: default;
}

.choice-label-row {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.choice-label {
  font-size: 15px;
  font-weight: 800;
  color: var(--ink-primary);
}

.prev-marker {
  font-size: 11.5px;
  font-weight: 800;
  color: var(--tone-customer-ink);
}

.choice-hint {
  font-size: 12.5px;
  font-weight: 500;
  line-height: 1.45;
  color: var(--ink-subtle);
}

/* 결과 섹션 */
.result-section {
  border-top: 1px solid rgba(20, 20, 22, 0.14);
  display: flex;
  flex-direction: column;
}

/* 판정 비교 요약 행 */
.verdict-strip {
  display: grid;
  grid-template-columns: 1fr;
  gap: 16px;
  padding: 22px 0;
  border-bottom: 1px solid var(--hairline);
}

@media (min-width: 560px) {
  .verdict-strip {
    grid-template-columns: 1fr 1fr;
    gap: 0;
  }

  .verdict-col:first-child {
    padding-right: 24px;
    border-right: 1px solid var(--hairline);
  }

  .verdict-col:last-child {
    padding-left: 28px;
  }
}

.verdict-col {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.verdict-kicker {
  font-size: 12px;
  font-weight: 700;
  color: var(--ink-subtle);
}

.verdict-flow {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.verdict-prev {
  font-size: 17px;
  font-weight: 700;
  color: var(--ink-secondary);
}

.verdict-value {
  font-size: 19px;
  font-weight: 800;
  letter-spacing: -0.025em;
  line-height: 1.25;
}

.verdict-keep {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-subtle);
  margin-left: 4px;
}

.inline-arrow {
  color: var(--ink-subtle);
  flex-shrink: 0;
}

/* PC 2단 분할 결과 본문 (둥근 카드 없이 깔끔한 2컬럼 그리드) */
.result-columns {
  display: grid;
  grid-template-columns: 1fr;
  gap: 28px;
  padding: 24px 0 20px;
}

@media (min-width: 720px) {
  .result-columns {
    grid-template-columns: 1.2fr 1fr;
    gap: 0;
    align-items: start;
  }

  .insight-col {
    padding-right: 28px;
  }

  .tally-col {
    padding-left: 28px;
    border-left: 1px solid var(--hairline);
  }
}

@media (max-width: 719px) {
  .tally-col {
    padding-top: 22px;
    border-top: 1px solid var(--hairline);
  }
}

.insight-col,
.tally-col {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.col-heading-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.col-heading {
  margin: 0;
  font-size: 12.5px;
  font-weight: 800;
  letter-spacing: 0.01em;
  color: var(--ink-subtle);
}

.total-votes {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-subtle);
}

.insight-summary {
  margin: 0;
  font-size: 15.5px;
  font-weight: 700;
  line-height: 1.62;
  color: var(--ink-primary);
}

.change-note {
  padding-left: 13px;
  border-left: 2px solid var(--tone-customer-ink);
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.change-note strong {
  font-size: 12px;
  font-weight: 800;
  color: var(--tone-customer-ink);
}

.change-note p {
  margin: 0;
  font-size: 14px;
  line-height: 1.6;
  color: var(--ink-secondary);
}

.reason-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.reason-list li {
  position: relative;
  padding-left: 13px;
  font-size: 14px;
  line-height: 1.62;
  color: var(--ink-secondary);
}

.reason-list li::before {
  content: '·';
  position: absolute;
  left: 0;
  font-weight: 900;
  color: var(--ink-primary);
}

/* 직선 누적 분포 바 + 깔끔한 표 형태 투표 리스트 */
.stacked-bar {
  display: flex;
  width: 100%;
  height: 7px;
  border-radius: 2px;
  overflow: hidden;
  background: var(--surface-subtle);
  gap: 2px;
}

.stacked-seg {
  height: 100%;
  transition: width 0.35s ease;
}

.tally-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
}

.tally-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 0;
  border-bottom: 1px solid rgba(20, 20, 22, 0.06);
  font-size: 14px;
  color: var(--ink-secondary);
}

.tally-row:last-child {
  border-bottom: none;
}

.tally-row.is-mine {
  color: var(--ink-primary);
}

.tally-name {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
}

.tally-row.is-mine .tally-name {
  font-weight: 800;
}

.tally-swatch {
  width: 8px;
  height: 8px;
  border-radius: 2px;
  flex-shrink: 0;
}

.mine-marker {
  font-size: 11.5px;
  font-weight: 800;
  color: var(--tone-customer-ink);
}

.tally-stat {
  display: inline-flex;
  align-items: baseline;
  gap: 10px;
  font-size: 14px;
}

.tally-stat strong {
  font-weight: 800;
  color: var(--ink-primary);
  min-width: 34px;
  text-align: right;
}

.delta-text {
  min-width: 48px;
  text-align: right;
  font-size: 12.5px;
  font-weight: 700;
}

.delta-text.is-up {
  color: var(--tone-customer-ink);
}

.delta-text.is-down {
  color: var(--tone-employee-ink);
}

.delta-text.is-flat {
  color: var(--ink-subtle);
  font-weight: 500;
}

/* 1차 완료 후 2차 이동 바 */
.step-next-row {
  padding-top: 20px;
  border-top: 1px solid var(--hairline);
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.step-next-copy {
  margin: 0;
  font-size: 14.5px;
  font-weight: 700;
  color: var(--ink-primary);
}

.step-next-btn {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  min-height: 42px;
  padding: 0 18px;
  border: none;
  border-radius: 6px;
  background: var(--ink-primary);
  color: #FFFFFF;
  font-family: inherit;
  font-size: 14px;
  font-weight: 700;
  cursor: pointer;
  transition: opacity 0.15s ease;
}

.step-next-btn:hover {
  opacity: 0.88;
}

/* 2차 하단 1차 돌아가기 링크 */
.step-back-row {
  padding-top: 8px;
  display: flex;
  justify-content: flex-start;
}

.step-back-link {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 0;
  border: none;
  background: transparent;
  font-family: inherit;
  font-size: 13.5px;
  font-weight: 700;
  color: var(--ink-secondary);
  cursor: pointer;
  transition: color 0.15s ease;
}

.step-back-link:hover {
  color: var(--ink-primary);
  text-decoration: underline;
  text-underline-offset: 4px;
}

.daily-disclaimer {
  margin: 24px 0 0;
  padding-top: 14px;
  border-top: 1px solid var(--hairline);
  font-size: 12px;
  line-height: 1.55;
  color: var(--ink-subtle);
}
</style>
