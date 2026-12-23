<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ArrowRight, CheckCircle2, Eye, Scale, Sparkles } from 'lucide-vue-next'
import { levels, verdicts } from './api.js'
import {
  VERDICT_CHOICES, dailyApi, dailyMessage, fetchDailyCase, formatCaseDate, shortDatePill, speakerLabel, submitDailyVote,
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
const extraOpened = ref(false)
let requestGen = 0

const isSameAsAi1 = computed(() =>
  item.value?.myStage1Verdict && item.value?.stage1Reveal?.judgment?.verdict === item.value.myStage1Verdict
)
const isSameAsAi2 = computed(() =>
  item.value?.myStage2Verdict && item.value?.stage2Reveal?.judgment?.verdict === item.value.myStage2Verdict
)
const myVerdictChanged = computed(() =>
  item.value?.myStage1Verdict && item.value?.myStage2Verdict && item.value.myStage1Verdict !== item.value.myStage2Verdict
)

async function load(date = '') {
  const gen = ++requestGen
  loading.value = true
  error.value = ''
  try {
    const data = await fetchDailyCase(api, date)
    if (gen !== requestGen || abort.signal.aborted) return
    item.value = data
    selectedDate.value = data.caseDate
    extraOpened.value = Boolean(data.myStage2Verdict)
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
    if (stage === 2) extraOpened.value = true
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

function deltaLabel(code) {
  const p1 = item.value?.stage1Reveal?.tally?.percents?.[code] ?? 0
  const p2 = item.value?.stage2Reveal?.tally?.percents?.[code] ?? 0
  const diff = p2 - p1
  if (diff === 0) return '변동 없음'
  return diff > 0 ? `+${diff}%p` : `${diff}%p`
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
        <h1 class="page-title">같은 상황, 당신의 판정은?</h1>
        <p class="page-desc">
          매일 새로운 가상 사건이 올라와요. 먼저 내 생각을 고르면 AI 판정과 다른 이용자들의 선택 비율, 그리고 반전 추가 상황이 열려요.
        </p>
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

        <!-- 사건 카드리스 헤더 + 1차 상황 -->
        <section class="section-block daily-first-section">
          <div class="section-kicker">
            <span>{{ item.category }}</span>
            <span class="tabular-nums">{{ formatCaseDate(item.caseDate, item.todayDate) }}</span>
          </div>
          <h2 class="case-title">{{ item.title }}</h2>
          <p class="case-scenario">{{ item.initialScenario }}</p>

          <div class="dialogue-list">
            <div v-for="(line, idx) in item.initialDialogue" :key="idx" class="dialogue-line">
              <span class="speaker-pill" :class="line.speaker === 'EMPLOYEE' ? 'is-emp' : 'is-cust'">
                {{ speakerLabel(line.speaker) }}
              </span>
              <blockquote class="evidence-quote">
                <p>“{{ line.text }}”</p>
              </blockquote>
            </div>
          </div>
        </section>

        <!-- 1차 선택 (스포일러 비공개 단계) -->
        <section class="section-block">
          <div class="section-kicker">
            <span>STEP 1 · 내 1차 판정</span>
            <span>{{ item.myStage1Verdict ? '선택 완료' : '선택 전 · 결과 비공개' }}</span>
          </div>

          <template v-if="!item.myStage1Verdict">
            <p class="vote-prompt">지금까지의 상황만 봤을 때, 어떤 쪽에 더 가까워 보이나요?</p>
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
          </template>

          <!-- 1차 공개: AI 판정 + 근거 + 이용자 비율 -->
          <div v-else-if="item.stage1Reveal" class="reveal-stack animate-pop-in">
            <div class="compare-row">
              <div class="compare-item">
                <span class="compare-kicker">내 1차 선택</span>
                <strong class="compare-verdict">{{ verdicts[item.myStage1Verdict] }}</strong>
              </div>
              <div class="compare-item">
                <span class="compare-kicker">AI 1차 참고 판정</span>
                <strong class="compare-verdict is-ai">{{ verdicts[item.stage1Reveal.judgment.verdict] }}</strong>
              </div>
            </div>

            <p class="match-note">
              <CheckCircle2 :size="15" aria-hidden="true" />
              <span>{{ isSameAsAi1 ? 'AI 1차 참고 판정과 같은 선택이에요.' : 'AI 1차 참고 판정과는 다른 시각이에요. 근거를 함께 살펴보세요.' }}</span>
            </p>

            <div class="level-row">
              <span
                class="status-chip"
                :class="{ 'is-severe': item.stage1Reveal.judgment.employeeLevel === 'SEVERE' }"
              >직원 수준 · {{ levels[item.stage1Reveal.judgment.employeeLevel] }}</span>
              <span
                class="status-chip"
                :class="{ 'is-severe': item.stage1Reveal.judgment.customerLevel === 'SEVERE' }"
              >고객 수준 · {{ levels[item.stage1Reveal.judgment.customerLevel] }}</span>
            </div>

            <p class="ai-summary-box">{{ item.stage1Reveal.judgment.summary }}</p>

            <ul class="reason-list">
              <li v-for="(reason, idx) in item.stage1Reveal.judgment.reasons" :key="idx">{{ reason }}</li>
            </ul>

            <div class="tally-block">
              <div class="section-kicker">
                <span>다른 이용자들의 1차 선택 비율</span>
                <span class="tabular-nums">총 {{ item.stage1Reveal.tally.totalVotes }}명 참여</span>
              </div>
              <div class="tally-bars">
                <div
                  v-for="choice in VERDICT_CHOICES"
                  :key="choice.code"
                  class="tally-row"
                  :class="{ 'is-mine': item.myStage1Verdict === choice.code }"
                >
                  <div class="tally-label-row">
                    <span>
                      {{ choice.label }}
                      <em v-if="item.myStage1Verdict === choice.code" class="mine-tag">내 선택</em>
                    </span>
                    <span class="tabular-nums">
                      {{ item.stage1Reveal.tally.percents[choice.code] ?? 0 }}%
                      ({{ item.stage1Reveal.tally.counts[choice.code] ?? 0 }}명)
                    </span>
                  </div>
                  <div class="tally-track" aria-hidden="true">
                    <div
                      class="tally-fill"
                      :style="{ width: (item.stage1Reveal.tally.percents[choice.code] ?? 0) + '%' }"
                    ></div>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </section>

        <!-- STEP 2: 추가 상황 공개 및 재판정 -->
        <section v-if="item.extraContext" class="section-block">
          <div class="section-kicker">
            <span>STEP 2 · 추가 상황 공개</span>
            <span>{{ item.myStage2Verdict ? '재판정 완료' : extraOpened ? '재판정 대기' : '숨겨진 맥락 있음' }}</span>
          </div>

          <div v-if="!extraOpened && !item.myStage2Verdict" class="extra-gate">
            <p class="vote-prompt">사실 이 대화 앞뒤에는 아직 공개되지 않은 추가 상황이 있어요. 확인하고 다시 판정해 볼까요?</p>
            <button type="button" class="btn-grad" @click="extraOpened = true">
              <Eye :size="16" aria-hidden="true" />
              <span>추가 상황 열어보기</span>
            </button>
          </div>

          <div v-else class="reveal-stack animate-pop-in">
            <div class="extra-box">
              <span class="extra-badge"><Sparkles :size="13" aria-hidden="true" /> 추가 공개된 맥락</span>
              <p class="case-scenario" style="margin: 0">{{ item.extraContext.summary }}</p>
            </div>

            <div class="dialogue-list">
              <div v-for="(line, idx) in item.extraContext.dialogue" :key="idx" class="dialogue-line">
                <span class="speaker-pill" :class="line.speaker === 'EMPLOYEE' ? 'is-emp' : 'is-cust'">
                  {{ speakerLabel(line.speaker) }}
                </span>
                <blockquote class="evidence-quote">
                  <p>“{{ line.text }}”</p>
                </blockquote>
              </div>
            </div>

            <template v-if="!item.myStage2Verdict">
              <p class="vote-prompt">추가 상황을 알고 난 뒤, 지금 다시 판정한다면 어떤 쪽인가요?</p>
              <div class="choice-grid">
                <button
                  v-for="choice in VERDICT_CHOICES"
                  :key="choice.code"
                  type="button"
                  class="choice-btn"
                  :disabled="submitting"
                  @click="castVote(2, choice.code)"
                >
                  <span class="choice-label">{{ choice.label }}</span>
                  <span class="choice-hint">{{ choice.hint }}</span>
                </button>
              </div>
            </template>

            <div v-else-if="item.stage2Reveal" class="reveal-stack animate-pop-in">
              <div class="compare-row">
                <div class="compare-item">
                  <span class="compare-kicker">내 판정 변화</span>
                  <strong class="compare-verdict">
                    {{ verdicts[item.myStage1Verdict] }}
                    <ArrowRight :size="15" style="display: inline; vertical-align: -2px" aria-hidden="true" />
                    {{ verdicts[item.myStage2Verdict] }}
                  </strong>
                </div>
                <div class="compare-item">
                  <span class="compare-kicker">AI 최종 참고 판정</span>
                  <strong class="compare-verdict is-ai">{{ verdicts[item.stage2Reveal.judgment.verdict] }}</strong>
                </div>
              </div>

              <p class="match-note">
                <CheckCircle2 :size="15" aria-hidden="true" />
                <span>
                  {{ myVerdictChanged ? '추가 상황을 보고 판단이 바뀌었어요.' : '추가 상황을 보고도 처음 판단을 유지했어요.' }}
                  {{ isSameAsAi2 ? ' AI 최종 참고 판정과 일치해요.' : '' }}
                </span>
              </p>

              <div class="level-row">
                <span
                  class="status-chip"
                  :class="{ 'is-severe': item.stage2Reveal.judgment.employeeLevel === 'SEVERE' }"
                >직원 최종 수준 · {{ levels[item.stage2Reveal.judgment.employeeLevel] }}</span>
                <span
                  class="status-chip"
                  :class="{ 'is-severe': item.stage2Reveal.judgment.customerLevel === 'SEVERE' }"
                >고객 최종 수준 · {{ levels[item.stage2Reveal.judgment.customerLevel] }}</span>
              </div>

              <p class="ai-summary-box">{{ item.stage2Reveal.judgment.summary }}</p>
              <p class="change-note"><strong>판정 변화 포인트</strong> · {{ item.stage2Reveal.judgment.changeNote }}</p>

              <ul class="reason-list">
                <li v-for="(reason, idx) in item.stage2Reveal.judgment.reasons" :key="idx">{{ reason }}</li>
              </ul>

              <div class="tally-block">
                <div class="section-kicker">
                  <span>추가 상황 공개 후 2차 선택 비율</span>
                  <span class="tabular-nums">총 {{ item.stage2Reveal.tally.totalVotes }}명 재판정</span>
                </div>
                <div class="tally-bars">
                  <div
                    v-for="choice in VERDICT_CHOICES"
                    :key="choice.code"
                    class="tally-row"
                    :class="{ 'is-mine': item.myStage2Verdict === choice.code }"
                  >
                    <div class="tally-label-row">
                      <span>
                        {{ choice.label }}
                        <em v-if="item.myStage2Verdict === choice.code" class="mine-tag">내 최종</em>
                      </span>
                      <span class="tabular-nums">
                        {{ item.stage2Reveal.tally.percents[choice.code] ?? 0 }}%
                        ({{ item.stage2Reveal.tally.counts[choice.code] ?? 0 }}명 · 1차 대비 {{ deltaLabel(choice.code) }})
                      </span>
                    </div>
                    <div class="tally-track" aria-hidden="true">
                      <div
                        class="tally-fill is-stage2"
                        :style="{ width: (item.stage2Reveal.tally.percents[choice.code] ?? 0) + '%' }"
                      ></div>
                    </div>
                  </div>
                </div>
              </div>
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
  position: relative;
  flex: 1;
}
.daily-head {
  margin-bottom: 18px;
}
.date-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 20px;
}
.date-pill {
  min-height: 36px;
  padding: 0 13px;
  border-radius: 999px;
  border: 1px solid var(--hairline);
  background: var(--surface-white);
  font-family: inherit;
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-secondary);
  cursor: pointer;
  transition: background 0.15s ease, color 0.15s ease, border-color 0.15s ease;
}
.date-pill.is-active {
  background: var(--ink-primary);
  border-color: var(--ink-primary);
  color: #FFFFFF;
}
.date-pill:disabled {
  opacity: 0.5;
  cursor: default;
}
.daily-article {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.daily-first-section {
  padding-top: 20px;
}
.case-title {
  margin: 0 0 10px;
  font-size: 21px;
  font-weight: 800;
  letter-spacing: -0.025em;
  line-height: 1.35;
  color: var(--ink-primary);
}
.case-scenario {
  margin: 0 0 16px;
  font-size: 15px;
  font-weight: 500;
  line-height: 1.65;
  color: var(--ink-primary);
}
.dialogue-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.dialogue-line {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.speaker-pill {
  align-self: flex-start;
  padding: 2px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 700;
}
.speaker-pill.is-cust {
  background: var(--status-warn-bg);
  color: var(--status-warn-ink);
}
.speaker-pill.is-emp {
  background: var(--surface-subtle);
  color: var(--ink-primary);
}
.vote-prompt {
  margin: 0 0 14px;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.55;
  color: var(--ink-secondary);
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
  min-height: 60px;
  padding: 13px 16px;
  border-radius: 18px;
  border: 1px solid var(--hairline);
  background: var(--surface-white);
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  text-align: left;
  font-family: inherit;
  cursor: pointer;
  transition: border-color 0.16s ease, background 0.16s ease, transform 0.16s ease;
}
.choice-btn:hover:not(:disabled) {
  border-color: var(--ink-primary);
  background: var(--surface-subtle);
  transform: translateY(-1px);
}
.choice-btn:disabled {
  opacity: 0.55;
  cursor: default;
}
.choice-label {
  font-size: 15px;
  font-weight: 800;
  color: var(--ink-primary);
}
.choice-hint {
  font-size: 12px;
  font-weight: 500;
  line-height: 1.4;
  color: var(--ink-muted);
}
.reveal-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.compare-row {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  padding: 14px 16px;
  border-radius: 18px;
  background: var(--surface-subtle);
}
@media (max-width: 360px) {
  .compare-row {
    grid-template-columns: 1fr;
  }
}
.compare-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.compare-kicker {
  font-size: 12px;
  font-weight: 700;
  color: var(--ink-muted);
}
.compare-verdict {
  font-size: 17px;
  font-weight: 800;
  letter-spacing: -0.02em;
  color: var(--ink-primary);
}
.compare-verdict.is-ai {
  color: var(--status-warn-ink);
}
.match-note {
  margin: 0;
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-secondary);
}
.level-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.status-chip.is-severe {
  background: var(--status-danger-bg);
  color: var(--status-danger-ink);
}
.ai-summary-box {
  margin: 0;
  padding: 14px 16px;
  border-radius: 16px;
  background: var(--surface-subtle);
  font-size: 14px;
  font-weight: 600;
  line-height: 1.62;
  color: var(--ink-primary);
}
.change-note {
  margin: 0;
  font-size: 13px;
  line-height: 1.58;
  color: var(--ink-secondary);
}
.change-note strong {
  color: var(--ink-primary);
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
  padding-left: 14px;
  font-size: 14px;
  line-height: 1.55;
  color: var(--ink-secondary);
}
.reason-list li::before {
  content: '·';
  position: absolute;
  left: 0;
  font-weight: 800;
  color: var(--ink-primary);
}
.tally-block {
  padding-top: 14px;
  border-top: 1px solid var(--hairline);
}
.tally-bars {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.tally-row {
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.tally-label-row {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: baseline;
  gap: 4px 8px;
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-secondary);
}
.tally-row.is-mine .tally-label-row {
  color: var(--ink-primary);
}
.mine-tag {
  font-style: normal;
  margin-left: 6px;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--status-warn-bg);
  color: var(--status-warn-ink);
  font-size: 11px;
  font-weight: 700;
}
.tally-track {
  width: 100%;
  height: 8px;
  border-radius: 999px;
  background: var(--surface-subtle);
  overflow: hidden;
}
.tally-fill {
  height: 100%;
  border-radius: 999px;
  background: var(--ink-primary);
  transition: width 0.35s ease;
}
.tally-row.is-mine .tally-fill {
  background: var(--accent-gradient);
}
.tally-fill.is-stage2 {
  background: var(--ink-secondary);
}
.tally-row.is-mine .tally-fill.is-stage2 {
  background: var(--accent-gradient);
}
.extra-gate {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.extra-box {
  padding: 16px;
  border-radius: 18px;
  background: var(--status-warn-bg);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.extra-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  font-weight: 800;
  color: var(--status-warn-ink);
}
.daily-disclaimer {
  margin: 12px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--ink-muted);
}
</style>
