<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  ArrowLeft, ArrowRight, CheckCircle2, ChevronDown, ChevronUp, Lock, Scale, Sparkles,
} from 'lucide-vue-next'
import { levels, verdicts } from './api.js'
import {
  VERDICT_CHOICES, buildTallyRows, canOpenStep2, dailyApi, dailyMessage, fetchDailyCase,
  formatCaseDate, initialActiveStep, shortDatePill, speakerLabel, submitDailyVote,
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
let requestGen = 0

const step2Unlocked = computed(() => canOpenStep2(item.value))
const isSameAsAi1 = computed(() =>
  item.value?.myStage1Verdict && item.value?.stage1Reveal?.judgment?.verdict === item.value.myStage1Verdict
)
const isSameAsAi2 = computed(() =>
  item.value?.myStage2Verdict && item.value?.stage2Reveal?.judgment?.verdict === item.value.myStage2Verdict
)
const myVerdictChanged = computed(() =>
  item.value?.myStage1Verdict && item.value?.myStage2Verdict && item.value.myStage1Verdict !== item.value.myStage2Verdict
)
const stage1Rows = computed(() =>
  buildTallyRows(item.value?.stage1Reveal?.tally, item.value?.myStage1Verdict)
)
const stage2Rows = computed(() =>
  buildTallyRows(item.value?.stage2Reveal?.tally, item.value?.myStage2Verdict, item.value?.stage1Reveal?.tally)
)

function switchStep(step, scroll = false) {
  if (step === 2 && !step2Unlocked.value) return
  activeStep.value = step
  if (step === 1) showRecap.value = false
  if (scroll) {
    nextTick(() => stepAnchor.value?.scrollIntoView?.({ behavior: 'smooth', block: 'start' }))
  }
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
  if (!item.value || submitting.value) return
  submitting.value = true
  error.value = ''
  try {
    const updated = await submitDailyVote(api, {
      caseDate: item.value.caseDate,
      caseCode: item.value.caseCode,
      stage,
      verdict,
    })
    if (abort.signal.aborted) return
    item.value = updated
    activeStep.value = stage
  } catch (err) {
    if (abort.signal.aborted) return
    if (err?.status === 401) {
      emit('expired')
      return
    }
    error.value = dailyMessage(err)
  } finally {
    submitting.value = false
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
        <span class="eyebrow-label">
          <Scale :size="14" style="color: var(--accent-coral)" aria-hidden="true" />
          오늘의 진상 사건 · 가상 시나리오
        </span>
        <h1 class="page-title daily-title">같은 상황, 당신의 판정은?</h1>
        <p class="daily-sub">1차 판정을 고르면 AI 근거·투표 비율과 함께 반전 추가 상황이 열려요.</p>
      </header>

      <div v-if="item?.availableDates?.length" class="date-strip" role="group" aria-label="최근 7일 사건 날짜 선택">
        <button
          v-for="d in item.availableDates"
          :key="d"
          type="button"
          class="date-pill tabular-nums"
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

      <article v-else-if="item" class="daily-article" :aria-busy="loading || submitting">
        <p v-if="error" class="rec-alert" role="alert">{{ error }}</p>

        <!-- 공통 사건 제목 헤더 + 2단계 전환 스텝 탭 -->
        <div ref="stepAnchor" class="case-banner">
          <div class="case-banner-meta">
            <span class="cat-chip">{{ item.category }}</span>
            <span class="date-tag tabular-nums">{{ formatCaseDate(item.caseDate, item.todayDate) }}</span>
          </div>
          <h2 class="case-title">{{ item.title }}</h2>

          <nav class="step-switcher" role="tablist" aria-label="판정 단계 전환">
            <button
              type="button"
              role="tab"
              class="step-tab"
              :class="{ 'is-active': activeStep === 1, 'is-done': Boolean(item.myStage1Verdict) }"
              :aria-selected="activeStep === 1"
              @click="switchStep(1)"
            >
              <span class="step-num">STEP 1</span>
              <span class="step-name">1차 판정</span>
              <span class="step-badge">{{ item.myStage1Verdict ? verdicts[item.myStage1Verdict] : '투표 전' }}</span>
            </button>

            <button
              type="button"
              role="tab"
              class="step-tab"
              :class="{ 'is-active': activeStep === 2, 'is-done': Boolean(item.myStage2Verdict), 'is-locked': !step2Unlocked }"
              :aria-selected="activeStep === 2"
              :disabled="!step2Unlocked"
              @click="switchStep(2)"
            >
              <span class="step-num">
                <Lock v-if="!step2Unlocked" :size="11" aria-hidden="true" />
                STEP 2
              </span>
              <span class="step-name">반전 재판정</span>
              <span class="step-badge">
                {{ !step2Unlocked ? '1차 후 공개' : item.myStage2Verdict ? verdicts[item.myStage2Verdict] : '열어보기' }}
              </span>
            </button>
          </nav>
        </div>

        <!-- ==================== STEP 1 ==================== -->
        <section v-if="activeStep === 1" class="step-panel animate-pop-in" role="tabpanel" aria-label="1차 판정">
          <div class="scenario-card">
            <p class="case-scenario">{{ item.initialScenario }}</p>
            <div class="chat-lines">
              <div
                v-for="(line, idx) in item.initialDialogue"
                :key="idx"
                class="chat-line"
                :class="line.speaker === 'EMPLOYEE' ? 'is-emp' : 'is-cust'"
              >
                <span class="speaker-tag">{{ speakerLabel(line.speaker) }}</span>
                <p class="speech-text">“{{ line.text }}”</p>
              </div>
            </div>
          </div>

          <!-- 1차 투표 전 -->
          <div v-if="!item.myStage1Verdict" class="vote-card">
            <div class="vote-head">
              <strong>지금까지의 상황만 보면 어떤 쪽인가요?</strong>
              <span>선택 후 AI 근거와 투표 비율 공개</span>
            </div>
            <div class="choice-grid">
              <button
                v-for="choice in VERDICT_CHOICES"
                :key="choice.code"
                type="button"
                class="choice-btn"
                :disabled="submitting"
                @click="castVote(1, choice.code)"
              >
                <span class="choice-label">{{ choice.label }}</span>
                <span class="choice-hint">{{ choice.hint }}</span>
              </button>
            </div>
          </div>

          <!-- 1차 투표 완료 결과 대시보드 -->
          <div v-else-if="item.stage1Reveal" class="result-board animate-pop-in">
            <div class="verdict-hero">
              <div class="verdict-pair">
                <div class="v-cell">
                  <span class="v-kicker">내 1차 선택</span>
                  <strong class="v-val">{{ verdicts[item.myStage1Verdict] }}</strong>
                </div>
                <div class="v-divider" aria-hidden="true"></div>
                <div class="v-cell">
                  <span class="v-kicker">AI 1차 참고 판정</span>
                  <strong class="v-val is-ai">{{ verdicts[item.stage1Reveal.judgment.verdict] }}</strong>
                </div>
              </div>
              <div class="verdict-meta-row">
                <span class="match-pill" :class="isSameAsAi1 ? 'is-match' : 'is-diff'">
                  <CheckCircle2 :size="13" aria-hidden="true" />
                  {{ isSameAsAi1 ? 'AI와 같은 시각' : 'AI와 다른 시각' }}
                </span>
                <div class="level-chips">
                  <span class="lvl-chip" :class="{ 'is-severe': item.stage1Reveal.judgment.employeeLevel === 'SEVERE' }">
                    직원 · {{ levels[item.stage1Reveal.judgment.employeeLevel] }}
                  </span>
                  <span class="lvl-chip" :class="{ 'is-severe': item.stage1Reveal.judgment.customerLevel === 'SEVERE' }">
                    고객 · {{ levels[item.stage1Reveal.judgment.customerLevel] }}
                  </span>
                </div>
              </div>
            </div>

            <div class="result-grid">
              <!-- 좌: AI 핵심 근거 -->
              <div class="insight-card">
                <div class="card-kicker">AI 1차 핵심 근거</div>
                <p class="insight-summary">{{ item.stage1Reveal.judgment.summary }}</p>
                <ul class="reason-list">
                  <li v-for="(reason, idx) in item.stage1Reveal.judgment.reasons" :key="idx">{{ reason }}</li>
                </ul>
              </div>

              <!-- 우: 다른 이용자 1차 투표 비율 -->
              <div class="tally-card">
                <div class="card-kicker-row">
                  <span class="card-kicker">1차 이용자 투표</span>
                  <span class="total-votes tabular-nums">총 {{ item.stage1Reveal.tally.totalVotes }}명</span>
                </div>

                <div class="stacked-bar" role="img" :aria-label="`총 ${item.stage1Reveal.tally.totalVotes}명 1차 투표 분포`">
                  <div
                    v-for="row in stage1Rows"
                    :key="row.code"
                    class="stacked-seg"
                    :class="`seg-${row.code.toLowerCase()}`"
                    :style="{ width: row.percent + '%' }"
                  ></div>
                </div>

                <div class="compact-tally-list">
                  <div v-for="row in stage1Rows" :key="row.code" class="ct-row" :class="{ 'is-mine': row.isMine }">
                    <span class="ct-name">
                      <span class="ct-dot" :class="`seg-${row.code.toLowerCase()}`" aria-hidden="true"></span>
                      <span>{{ row.label }}</span>
                      <em v-if="row.isMine" class="mine-tag">내 선택</em>
                    </span>
                    <span class="ct-stat tabular-nums">
                      <strong>{{ row.percent }}%</strong>
                      <small>({{ row.count }}명)</small>
                    </span>
                  </div>
                </div>
              </div>
            </div>

            <div v-if="step2Unlocked" class="step-cta-bar">
              <div class="step-cta-copy">
                <Sparkles :size="15" style="color: var(--accent-coral); flex-shrink: 0" aria-hidden="true" />
                <span>
                  {{ item.myStage2Verdict ? '반전 추가 상황과 2차 최종 판정 결과를 확인해 보세요.' : '아직 공개되지 않은 반전 추가 상황이 있어요!' }}
                </span>
              </div>
              <button type="button" class="btn-grad step-cta-btn" @click="switchStep(2, true)">
                <span>{{ item.myStage2Verdict ? '2차 최종 결과 보기' : '반전 상황 보고 2차 판정하기' }}</span>
                <ArrowRight :size="15" aria-hidden="true" />
              </button>
            </div>
          </div>
        </section>

        <!-- ==================== STEP 2 ==================== -->
        <section v-else-if="activeStep === 2 && item.extraContext" class="step-panel animate-pop-in" role="tabpanel" aria-label="2차 반전 재판정">
          <!-- 접이식 1차 상황 요약 -->
          <div class="recap-wrap">
            <button
              type="button"
              class="recap-toggle"
              :aria-expanded="showRecap"
              @click="showRecap = !showRecap"
            >
              <span>1차 상황 다시 보기 (내 1차 선택: {{ verdicts[item.myStage1Verdict] }})</span>
              <ChevronUp v-if="showRecap" :size="15" aria-hidden="true" />
              <ChevronDown v-else :size="15" aria-hidden="true" />
            </button>
            <div v-if="showRecap" class="recap-body">
              <p class="case-scenario is-sm">{{ item.initialScenario }}</p>
              <div class="chat-lines">
                <div
                  v-for="(line, idx) in item.initialDialogue"
                  :key="idx"
                  class="chat-line is-sm"
                  :class="line.speaker === 'EMPLOYEE' ? 'is-emp' : 'is-cust'"
                >
                  <span class="speaker-tag">{{ speakerLabel(line.speaker) }}</span>
                  <p class="speech-text">“{{ line.text }}”</p>
                </div>
              </div>
            </div>
          </div>

          <!-- 반전 추가 상황 카드 -->
          <div class="scenario-card is-twist">
            <span class="extra-badge"><Sparkles :size="13" aria-hidden="true" /> 반전 · 추가 공개된 상황</span>
            <p class="case-scenario">{{ item.extraContext.summary }}</p>
            <div class="chat-lines">
              <div
                v-for="(line, idx) in item.extraContext.dialogue"
                :key="idx"
                class="chat-line"
                :class="line.speaker === 'EMPLOYEE' ? 'is-emp' : 'is-cust'"
              >
                <span class="speaker-tag">{{ speakerLabel(line.speaker) }}</span>
                <p class="speech-text">“{{ line.text }}”</p>
              </div>
            </div>
          </div>

          <!-- 2차 재판정 투표 전 -->
          <div v-if="!item.myStage2Verdict" class="vote-card">
            <div class="vote-head">
              <strong>추가 상황을 본 지금, 최종 판정은 어떤 쪽인가요?</strong>
              <span>1차 선택: {{ verdicts[item.myStage1Verdict] }}</span>
            </div>
            <div class="choice-grid">
              <button
                v-for="choice in VERDICT_CHOICES"
                :key="choice.code"
                type="button"
                class="choice-btn"
                :class="{ 'was-stage1': item.myStage1Verdict === choice.code }"
                :disabled="submitting"
                @click="castVote(2, choice.code)"
              >
                <span class="choice-label-row">
                  <span class="choice-label">{{ choice.label }}</span>
                  <span v-if="item.myStage1Verdict === choice.code" class="prev-tag">1차 선택</span>
                </span>
                <span class="choice-hint">{{ choice.hint }}</span>
              </button>
            </div>
          </div>

          <!-- 2차 최종 결과 대시보드 -->
          <div v-else-if="item.stage2Reveal" class="result-board animate-pop-in">
            <div class="verdict-hero">
              <div class="verdict-pair">
                <div class="v-cell">
                  <span class="v-kicker">내 판정 변화</span>
                  <strong class="v-val">
                    {{ verdicts[item.myStage1Verdict] }}
                    <ArrowRight :size="14" class="inline-arrow" aria-hidden="true" />
                    {{ verdicts[item.myStage2Verdict] }}
                  </strong>
                </div>
                <div class="v-divider" aria-hidden="true"></div>
                <div class="v-cell">
                  <span class="v-kicker">AI 최종 참고 판정</span>
                  <strong class="v-val is-ai">{{ verdicts[item.stage2Reveal.judgment.verdict] }}</strong>
                </div>
              </div>
              <div class="verdict-meta-row">
                <span class="match-pill" :class="isSameAsAi2 ? 'is-match' : 'is-diff'">
                  <CheckCircle2 :size="13" aria-hidden="true" />
                  {{ myVerdictChanged ? '판정 변경' : '판정 유지' }}
                  · {{ isSameAsAi2 ? 'AI 최종 일치' : 'AI와 다른 시각' }}
                </span>
                <div class="level-chips">
                  <span class="lvl-chip" :class="{ 'is-severe': item.stage2Reveal.judgment.employeeLevel === 'SEVERE' }">
                    직원 최종 · {{ levels[item.stage2Reveal.judgment.employeeLevel] }}
                  </span>
                  <span class="lvl-chip" :class="{ 'is-severe': item.stage2Reveal.judgment.customerLevel === 'SEVERE' }">
                    고객 최종 · {{ levels[item.stage2Reveal.judgment.customerLevel] }}
                  </span>
                </div>
              </div>
            </div>

            <div class="result-grid">
              <!-- 좌: AI 최종 근거 + 변화 포인트 -->
              <div class="insight-card">
                <div class="card-kicker">AI 최종 근거 및 변화 포인트</div>
                <p class="insight-summary">{{ item.stage2Reveal.judgment.summary }}</p>
                <p class="change-callout">
                  <strong>판정 변화 포인트</strong>
                  <span>{{ item.stage2Reveal.judgment.changeNote }}</span>
                </p>
                <ul class="reason-list">
                  <li v-for="(reason, idx) in item.stage2Reveal.judgment.reasons" :key="idx">{{ reason }}</li>
                </ul>
              </div>

              <!-- 우: 2차 최종 투표 비율 + 1차 대비 변동 -->
              <div class="tally-card">
                <div class="card-kicker-row">
                  <span class="card-kicker">2차 최종 투표</span>
                  <span class="total-votes tabular-nums">총 {{ item.stage2Reveal.tally.totalVotes }}명</span>
                </div>

                <div class="stacked-bar" role="img" :aria-label="`총 ${item.stage2Reveal.tally.totalVotes}명 2차 투표 분포`">
                  <div
                    v-for="row in stage2Rows"
                    :key="row.code"
                    class="stacked-seg"
                    :class="`seg-${row.code.toLowerCase()}`"
                    :style="{ width: row.percent + '%' }"
                  ></div>
                </div>

                <div class="compact-tally-list">
                  <div v-for="row in stage2Rows" :key="row.code" class="ct-row" :class="{ 'is-mine': row.isMine }">
                    <span class="ct-name">
                      <span class="ct-dot" :class="`seg-${row.code.toLowerCase()}`" aria-hidden="true"></span>
                      <span>{{ row.label }}</span>
                      <em v-if="row.isMine" class="mine-tag">내 최종</em>
                    </span>
                    <span class="ct-stat tabular-nums">
                      <strong>{{ row.percent }}%</strong>
                      <small>({{ row.count }}명)</small>
                      <span
                        class="delta-chip"
                        :class="row.diff > 0 ? 'is-up' : row.diff < 0 ? 'is-down' : 'is-flat'"
                      >
                        {{ row.deltaText }}
                      </span>
                    </span>
                  </div>
                </div>
              </div>
            </div>

            <div class="step-footer-nav">
              <button type="button" class="btn-outline step-back-btn" @click="switchStep(1, true)">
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
.daily-root { position: relative; flex: 1; }
.daily-head { margin-bottom: 14px; }
.daily-title { margin-bottom: 6px; }
.daily-sub { margin: 0; font-size: 14px; line-height: 1.5; color: var(--ink-secondary); }

.date-strip { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 16px; }
.date-pill {
  min-height: 34px; padding: 0 12px; border-radius: 999px;
  border: 1px solid var(--hairline); background: var(--surface-white);
  font-family: inherit; font-size: 12.5px; font-weight: 700; color: var(--ink-secondary);
  cursor: pointer; transition: background 0.15s ease, color 0.15s ease, border-color 0.15s ease;
}
.date-pill.is-active { background: var(--ink-primary); border-color: var(--ink-primary); color: #FFFFFF; }
.date-pill:disabled { opacity: 0.5; cursor: default; }

.daily-article { display: flex; flex-direction: column; gap: 14px; }

/* 공통 사건 헤더 + 2단계 스텝 바 */
.case-banner {
  padding: 16px 18px; border-radius: 20px; background: var(--surface-white);
  border: 1px solid var(--hairline); display: flex; flex-direction: column; gap: 10px;
}
.case-banner-meta { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.cat-chip {
  padding: 3px 10px; border-radius: 999px; background: var(--surface-subtle);
  font-size: 12px; font-weight: 700; color: var(--ink-secondary);
}
.date-tag { font-size: 12px; font-weight: 700; color: var(--ink-muted); }
.case-title {
  margin: 0; font-size: 19px; font-weight: 800; letter-spacing: -0.025em;
  line-height: 1.35; color: var(--ink-primary);
}

.step-switcher {
  display: grid; grid-template-columns: 1fr 1fr; gap: 8px;
  padding: 5px; border-radius: 14px; background: var(--surface-subtle);
}
.step-tab {
  display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 4px 8px;
  padding: 9px 12px; border-radius: 10px; border: 1px solid transparent;
  background: transparent; font-family: inherit; cursor: pointer; text-align: left;
  transition: background 0.15s ease, border-color 0.15s ease, box-shadow 0.15s ease;
}
.step-tab.is-active {
  background: #FFFFFF; border-color: rgba(20, 20, 22, 0.12);
  box-shadow: 0 2px 8px rgba(20, 20, 22, 0.06);
}
.step-tab.is-locked { opacity: 0.52; cursor: not-allowed; }
.step-num {
  display: inline-flex; align-items: center; gap: 4px;
  font-size: 11px; font-weight: 800; color: var(--accent-coral); letter-spacing: 0.02em;
}
.step-tab.is-locked .step-num { color: var(--ink-muted); }
.step-name { font-size: 13.5px; font-weight: 800; color: var(--ink-primary); margin-right: auto; }
.step-badge {
  padding: 2px 8px; border-radius: 999px; background: var(--surface-subtle);
  font-size: 11px; font-weight: 700; color: var(--ink-secondary);
}
.step-tab.is-done .step-badge { background: rgba(16, 185, 129, 0.12); color: #047857; }
.step-tab.is-active:not(.is-done) .step-badge { background: var(--status-warn-bg); color: var(--status-warn-ink); }

/* 스텝 본문 */
.step-panel { display: flex; flex-direction: column; gap: 14px; }

.scenario-card {
  padding: 16px 18px; border-radius: 18px; background: var(--surface-white);
  border: 1px solid var(--hairline); display: flex; flex-direction: column; gap: 12px;
}
.scenario-card.is-twist {
  background: #FFF9F5; border-color: rgba(234, 88, 12, 0.24);
}
.extra-badge {
  display: inline-flex; align-items: center; gap: 5px; align-self: flex-start;
  padding: 3px 10px; border-radius: 999px; background: var(--status-warn-bg);
  font-size: 12px; font-weight: 800; color: var(--status-warn-ink);
}
.case-scenario { margin: 0; font-size: 14.5px; font-weight: 600; line-height: 1.58; color: var(--ink-primary); }
.case-scenario.is-sm { font-size: 13.5px; color: var(--ink-secondary); }

/* 콤팩트 메신저형 대화 */
.chat-lines { display: flex; flex-direction: column; gap: 8px; }
.chat-line {
  display: flex; align-items: flex-start; gap: 10px;
  padding: 10px 12px; border-radius: 13px; background: var(--surface-subtle);
}
.chat-line.is-cust { background: #FFF4EE; }
.chat-line.is-sm { padding: 8px 10px; }
.speaker-tag {
  flex-shrink: 0; margin-top: 2px; padding: 2px 8px; border-radius: 999px;
  font-size: 11.5px; font-weight: 800; background: #FFFFFF; color: var(--ink-primary);
  border: 1px solid var(--hairline);
}
.chat-line.is-cust .speaker-tag { background: #FFFFFF; color: var(--status-warn-ink); border-color: rgba(234, 88, 12, 0.22); }
.speech-text { margin: 0; font-size: 14px; font-weight: 600; line-height: 1.5; color: var(--ink-primary); }

/* 접이식 1차 상황 다시 보기 */
.recap-wrap {
  border-radius: 14px; border: 1px solid var(--hairline); background: var(--surface-white); overflow: hidden;
}
.recap-toggle {
  width: 100%; padding: 11px 14px; border: none; background: transparent;
  display: flex; align-items: center; justify-content: space-between; gap: 8px;
  font-family: inherit; font-size: 13px; font-weight: 700; color: var(--ink-secondary); cursor: pointer;
}
.recap-toggle:hover { background: var(--surface-subtle); color: var(--ink-primary); }
.recap-body {
  padding: 0 14px 14px; display: flex; flex-direction: column; gap: 10px;
  border-top: 1px solid var(--hairline); padding-top: 12px;
}

/* 투표 카드 */
.vote-card {
  padding: 16px 18px; border-radius: 18px; background: var(--surface-white);
  border: 1px solid var(--hairline); display: flex; flex-direction: column; gap: 12px;
}
.vote-head {
  display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: 4px 10px;
}
.vote-head strong { font-size: 15px; font-weight: 800; color: var(--ink-primary); }
.vote-head span { font-size: 12px; font-weight: 600; color: var(--ink-muted); }

.choice-grid { display: grid; grid-template-columns: 1fr; gap: 8px; }
@media (min-width: 560px) { .choice-grid { grid-template-columns: 1fr 1fr; } }
.choice-btn {
  min-height: 58px; padding: 12px 14px; border-radius: 14px;
  border: 1px solid var(--hairline); background: var(--surface-white);
  display: flex; flex-direction: column; align-items: flex-start; gap: 3px;
  text-align: left; font-family: inherit; cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease, transform 0.15s ease;
}
.choice-btn:hover:not(:disabled) { border-color: var(--ink-primary); background: var(--surface-subtle); transform: translateY(-1px); }
.choice-btn.was-stage1 { border-color: rgba(234, 88, 12, 0.35); background: #FFFBF8; }
.choice-btn:disabled { opacity: 0.55; cursor: default; }
.choice-label-row { display: flex; align-items: center; gap: 6px; }
.choice-label { font-size: 14.5px; font-weight: 800; color: var(--ink-primary); }
.prev-tag {
  padding: 1px 7px; border-radius: 999px; background: var(--status-warn-bg);
  color: var(--status-warn-ink); font-size: 11px; font-weight: 700;
}
.choice-hint { font-size: 12px; font-weight: 500; line-height: 1.38; color: var(--ink-muted); }

/* 통합 결과 대시보드 */
.result-board { display: flex; flex-direction: column; gap: 12px; }
.verdict-hero {
  padding: 14px 16px; border-radius: 18px; background: var(--surface-subtle);
  border: 1px solid var(--hairline); display: flex; flex-direction: column; gap: 10px;
}
.verdict-pair { display: grid; grid-template-columns: 1fr auto 1fr; align-items: center; gap: 12px; }
.v-divider { width: 1px; height: 34px; background: var(--hairline); }
.v-cell { display: flex; flex-direction: column; gap: 2px; }
.v-kicker { font-size: 11.5px; font-weight: 700; color: var(--ink-muted); }
.v-val { font-size: 16.5px; font-weight: 800; letter-spacing: -0.02em; color: var(--ink-primary); }
.v-val.is-ai { color: var(--status-warn-ink); }
.inline-arrow { display: inline; vertical-align: -2px; margin: 0 2px; color: var(--ink-muted); }

.verdict-meta-row {
  display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px;
  padding-top: 9px; border-top: 1px solid var(--hairline);
}
.match-pill {
  display: inline-flex; align-items: center; gap: 5px; padding: 3px 10px; border-radius: 999px;
  font-size: 12px; font-weight: 700;
}
.match-pill.is-match { background: rgba(16, 185, 129, 0.12); color: #047857; }
.match-pill.is-diff { background: #FFFFFF; color: var(--ink-secondary); border: 1px solid var(--hairline); }
.level-chips { display: flex; flex-wrap: wrap; gap: 6px; }
.lvl-chip {
  padding: 3px 9px; border-radius: 999px; background: #FFFFFF; border: 1px solid var(--hairline);
  font-size: 11.5px; font-weight: 700; color: var(--ink-secondary);
}
.lvl-chip.is-severe { background: var(--status-danger-bg); border-color: transparent; color: var(--status-danger-ink); }

/* PC 2단 분할 결과 그리드 */
.result-grid { display: grid; grid-template-columns: 1fr; gap: 12px; }
@media (min-width: 720px) { .result-grid { grid-template-columns: 1.15fr 1fr; align-items: start; } }

.insight-card, .tally-card {
  padding: 15px 16px; border-radius: 18px; background: var(--surface-white);
  border: 1px solid var(--hairline); display: flex; flex-direction: column; gap: 10px;
}
.card-kicker-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.card-kicker { font-size: 12px; font-weight: 800; color: var(--ink-muted); }
.total-votes { font-size: 12px; font-weight: 700; color: var(--ink-secondary); }

.insight-summary { margin: 0; font-size: 14px; font-weight: 700; line-height: 1.55; color: var(--ink-primary); }
.change-callout {
  margin: 0; padding: 9px 11px; border-radius: 12px; background: #FFF7ED;
  display: flex; flex-direction: column; gap: 2px; font-size: 12.5px; line-height: 1.48; color: var(--ink-secondary);
}
.change-callout strong { font-size: 11.5px; font-weight: 800; color: var(--status-warn-ink); }
.reason-list { margin: 0; padding: 0; list-style: none; display: flex; flex-direction: column; gap: 6px; }
.reason-list li { position: relative; padding-left: 12px; font-size: 13px; line-height: 1.5; color: var(--ink-secondary); }
.reason-list li::before { content: '·'; position: absolute; left: 0; font-weight: 800; color: var(--ink-primary); }

/* 단일 누적 분포 바 + 콤팩트 비율 리스트 */
.stacked-bar {
  display: flex; width: 100%; height: 10px; border-radius: 999px; overflow: hidden;
  background: var(--surface-subtle); gap: 2px;
}
.stacked-seg { height: 100%; transition: width 0.35s ease; }
.seg-customer { background: #F97316; }
.seg-employee { background: #2563EB; }
.seg-both { background: #8B5CF6; }
.seg-neither { background: #10B981; }

.compact-tally-list { display: flex; flex-direction: column; gap: 6px; }
.ct-row {
  display: flex; align-items: center; justify-content: space-between; gap: 8px;
  padding: 6px 8px; border-radius: 10px; font-size: 13px; color: var(--ink-secondary);
}
.ct-row.is-mine { background: var(--surface-subtle); color: var(--ink-primary); }
.ct-name { display: inline-flex; align-items: center; gap: 7px; font-weight: 700; }
.ct-dot { width: 8px; height: 8px; border-radius: 999px; flex-shrink: 0; }
.mine-tag {
  font-style: normal; padding: 1px 6px; border-radius: 999px;
  background: var(--status-warn-bg); color: var(--status-warn-ink); font-size: 10.5px; font-weight: 800;
}
.ct-stat { display: inline-flex; align-items: center; gap: 5px; font-size: 12.5px; }
.ct-stat strong { font-weight: 800; color: var(--ink-primary); }
.ct-stat small { color: var(--ink-muted); font-weight: 600; }
.delta-chip {
  padding: 1px 6px; border-radius: 999px; font-size: 10.5px; font-weight: 700;
}
.delta-chip.is-up { background: rgba(234, 88, 12, 0.12); color: #C2410C; }
.delta-chip.is-down { background: rgba(37, 99, 235, 0.1); color: #1D4ED8; }
.delta-chip.is-flat { background: var(--surface-subtle); color: var(--ink-muted); }

/* 2단계 전환 CTA */
.step-cta-bar {
  padding: 14px 16px; border-radius: 18px; background: #FFF9F5;
  border: 1px solid rgba(234, 88, 12, 0.24);
  display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px;
}
.step-cta-copy {
  display: flex; align-items: center; gap: 7px;
  font-size: 13.5px; font-weight: 700; color: var(--ink-primary);
}
.step-cta-btn { width: auto; min-height: 42px; padding: 0 18px; font-size: 13.5px; }

.step-footer-nav { display: flex; justify-content: flex-start; }
.step-back-btn { min-height: 38px; padding: 0 14px; font-size: 13px; }

.daily-disclaimer { margin: 4px 0 0; font-size: 12px; line-height: 1.5; color: var(--ink-muted); }
</style>
