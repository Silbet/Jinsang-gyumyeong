<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  AlertTriangle, Ban, BookOpen, Check, CheckCircle2, Copy, EyeOff, Hammer,
  HelpCircle, Lock, Scale, ShieldAlert, ShieldOff, Sparkles, UserX, X,
} from 'lucide-vue-next'
import firstSheet from './art/o.webp'
import secondSheet from './art/n.webp'
import { nicknameArt } from './nicknames.js'
import {
  DEX_CATEGORIES, dexApi, dexMessage, dexShapeClass, fetchBehaviorDex,
  filterDexItems, severityBadge, submitDexQuiz,
} from './dex.js'

const props = defineProps({ memberId: { type: Number, required: true } })
const emit = defineEmits(['expired'])

const abort = new AbortController()
const api = dexApi(props.memberId, abort.signal)

const ICON_MAP = {
  scale: Scale,
  'eye-off': EyeOff,
  ban: Ban,
  'user-x': UserX,
  hammer: Hammer,
  'shield-stop': AlertTriangle,
  'shield-alert': ShieldAlert,
  'shield-ban': ShieldOff,
  'shield-off': ShieldOff,
  'shield-lock': Lock,
}

const loading = ref(true)
const submitting = ref(false)
const error = ref('')
const dex = ref(null)
const category = ref('ALL')
const statusFilter = ref('ALL')
const selectedCode = ref('')
const quizFeedback = ref(null)
const showReviewQuiz = ref(false)
const copied = ref(false)
const detailPanel = ref(null)
let copyTimer = null
let loadGen = 0

const filteredItems = computed(() => filterDexItems(dex.value?.items, category.value, statusFilter.value))
const selectedEntry = computed(() => dex.value?.items?.find(item => item.code === selectedCode.value) ?? null)
const selectedArt = computed(() => {
  if (!selectedEntry.value || selectedEntry.value.safetyAlert) return null
  return nicknameArt(selectedEntry.value.code)
})
const selectedSeverity = computed(() => (selectedEntry.value ? severityBadge(selectedEntry.value.severityLevel) : null))

function emblemComponent(iconKey) {
  return ICON_MAP[iconKey] ?? ShieldAlert
}

async function load() {
  const gen = ++loadGen
  loading.value = true
  error.value = ''
  try {
    const data = await fetchBehaviorDex(api)
    if (gen !== loadGen || abort.signal.aborted) return
    dex.value = data
  } catch (err) {
    if (gen !== loadGen || abort.signal.aborted) return
    if (err?.status === 401) {
      emit('expired')
      return
    }
    error.value = dexMessage(err)
  } finally {
    if (gen === loadGen) loading.value = false
  }
}

async function selectEntry(code) {
  selectedCode.value = code
  quizFeedback.value = null
  showReviewQuiz.value = false
  copied.value = false
  error.value = ''
  await nextTick()
  detailPanel.value?.scrollIntoView?.({ behavior: 'smooth', block: 'nearest' })
}

function closeDetail() {
  selectedCode.value = ''
  quizFeedback.value = null
  showReviewQuiz.value = false
}

async function answerQuiz(optionIndex) {
  if (!selectedEntry.value || submitting.value) return
  submitting.value = true
  error.value = ''
  const targetCode = selectedEntry.value.code
  try {
    const res = await submitDexQuiz(api, targetCode, optionIndex)
    if (abort.signal.aborted) return
    if (res.dex) {
      dex.value = res.dex
    }
    if (selectedCode.value === targetCode) {
      quizFeedback.value = { ...res, selectedIndex: optionIndex }
      if (res.correct) {
        showReviewQuiz.value = false
      }
    }
  } catch (err) {
    if (abort.signal.aborted) return
    if (err?.status === 401) {
      emit('expired')
      return
    }
    error.value = dexMessage(err)
  } finally {
    submitting.value = false
  }
}

async function copySample(text) {
  if (!text) return
  error.value = ''
  try {
    if (!navigator.clipboard?.writeText) throw new Error('Clipboard unavailable')
    await navigator.clipboard.writeText(text)
    if (abort.signal.aborted) return
    copied.value = true
    clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copied.value = false }, 1800)
  } catch {
    error.value = '복사하지 못했어요. 문구를 직접 선택해 복사해 주세요.'
  }
}

onMounted(() => load())
onBeforeUnmount(() => {
  abort.abort()
  clearTimeout(copyTimer)
})
</script>

<template>
  <div class="dex-root" :class="{ 'safety-mode': selectedEntry?.safetyAlert }">
    <div class="aura-backdrop" :class="{ 'safety-mode': selectedEntry?.safetyAlert }" aria-hidden="true"></div>
    <div class="page-wrap animate-pop-in">
      <header class="dex-head">
        <span class="eyebrow-label">
          <BookOpen :size="14" style="color: var(--accent-coral)" aria-hidden="true" />
          진상 도감 · 판단기준 {{ dex?.totalCount ?? 42 }}종 (8개 공식 유형)
        </span>
        <h1 class="page-title">사람이 아닌<br />문제 행동 경계를 알아봐요</h1>
        <p class="page-desc">
          진상규명 판단기준(rules-v1)의 8개 공식 행동 유형과 19개 규칙을 고객·직원 동일 기준으로 익히는 학습 도감이에요. 심각 위험은 캐릭터 대신 안전 경보로 구분해 안내해요.
        </p>
      </header>

      <p v-if="loading && !dex" class="page-desc" role="status">진상 도감을 불러오고 있어요.</p>

      <div v-else-if="error && !dex" class="rec-alert" role="alert">
        <span>{{ error }}</span>
        <button type="button" class="btn-text" @click="load">다시 불러오기</button>
      </div>

      <template v-else-if="dex">
        <!-- 수집 달성률 -->
        <section class="section-block dex-first" aria-label="도감 수집 달성률">
          <div class="progress-head">
            <div>
              <span class="progress-kicker">수집 달성률</span>
              <strong class="progress-big tabular-nums">
                {{ dex.unlockedCount }} / {{ dex.totalCount }}
                <span class="text-accent-gradient">{{ dex.completionPercent }}%</span>
              </strong>
            </div>
            <span class="progress-hint">퀴즈를 맞추면 판단 경계와 대응법이 열려요</span>
          </div>

          <div class="progress-track" aria-hidden="true">
            <div class="progress-fill" :style="{ width: dex.completionPercent + '%' }"></div>
          </div>

          <div class="cat-progress-row">
            <div
              v-for="cat in dex.categories"
              :key="cat.code"
              class="cat-stat tabular-nums"
              :class="{ 'is-safety': cat.code === 'F' }"
            >
              <span>{{ cat.label }}</span>
              <strong>{{ cat.unlockedCount }}/{{ cat.totalCount }}</strong>
            </div>
          </div>
        </section>

        <!-- 필터 -->
        <section class="section-block dex-filters">
          <div class="filter-pills" role="group" aria-label="행동 분류 필터">
            <button
              v-for="cat in DEX_CATEGORIES"
              :key="cat.code"
              type="button"
              class="dex-pill"
              :class="{ 'is-active': category === cat.code, 'is-safety-pill': cat.code === 'F' }"
              :aria-pressed="category === cat.code"
              @click="category = cat.code"
            >
              {{ cat.label }}
            </button>
          </div>
          <div class="filter-pills" role="group" aria-label="해금 상태 필터">
            <button
              v-for="opt in [
                { key: 'ALL', label: '전체 보기' },
                { key: 'LOCKED', label: '미해금만' },
                { key: 'UNLOCKED', label: '해금됨만' },
              ]"
              :key="opt.key"
              type="button"
              class="dex-pill is-sub"
              :class="{ 'is-active': statusFilter === opt.key }"
              :aria-pressed="statusFilter === opt.key"
              @click="statusFilter = opt.key"
            >
              {{ opt.label }}
            </button>
          </div>
        </section>

        <!-- 선택한 행동 유형 상세 / 해금 퀴즈 패널 -->
        <section
          v-if="selectedEntry"
          ref="detailPanel"
          class="section-block detail-panel animate-pop-in"
          :class="{ 'is-safety-panel': selectedEntry.safetyAlert }"
          :aria-label="`${selectedEntry.name} 상세 및 퀴즈`"
        >
          <div class="detail-top">
            <div class="detail-identity">
              <div
                class="art-frame"
                :class="[
                  dexShapeClass(selectedEntry.categoryCode, selectedEntry.safetyAlert),
                  { 'is-locked': !selectedEntry.unlocked, 'is-safety': selectedEntry.safetyAlert },
                ]"
              >
                <svg
                  v-if="selectedArt"
                  :viewBox="selectedArt.box"
                  width="76"
                  height="76"
                  aria-hidden="true"
                  preserveAspectRatio="xMidYMid meet"
                  overflow="hidden"
                >
                  <image v-if="selectedArt.sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
                  <image v-else :href="secondSheet" width="1402" height="1122" />
                </svg>
                <component
                  v-else
                  :is="emblemComponent(selectedEntry.iconKey)"
                  :size="32"
                  class="emblem-icon"
                  aria-hidden="true"
                />
                <span v-if="!selectedEntry.unlocked" class="lock-dot" aria-hidden="true">
                  <Lock :size="14" />
                </span>
              </div>
              <div>
                <span class="entry-code tabular-nums">
                  {{ selectedEntry.code }} · {{ selectedEntry.category }}
                  <template v-if="selectedEntry.secondaryCategory"> · {{ selectedEntry.secondaryCategory }}</template>
                </span>
                <h2 class="entry-title">{{ selectedEntry.name }}</h2>
                <p class="entry-tagline">“{{ selectedEntry.tagline }}”</p>
                <div class="meta-chips">
                  <span v-if="selectedSeverity" class="meta-chip" :class="`tone-${selectedSeverity.tone}`">
                    {{ selectedSeverity.label }}
                  </span>
                  <span v-if="selectedEntry.ruleIds?.length" class="meta-chip is-rule tabular-nums">
                    규칙 {{ selectedEntry.ruleIds.join(' · ') }}
                  </span>
                  <span v-if="selectedEntry.appliesTo" class="meta-chip is-scope">
                    {{ selectedEntry.appliesTo }}
                  </span>
                </div>
              </div>
            </div>
            <button type="button" class="close-btn" aria-label="상세 닫기" @click="closeDetail">
              <X :size="18" aria-hidden="true" />
            </button>
          </div>

          <p v-if="selectedEntry.safetyAlert" class="safety-banner" role="note">
            <ShieldAlert :size="16" style="flex-shrink: 0" aria-hidden="true" />
            <span>
              심각(SEVERE) 안전 경보 유형이에요. 실제 분석 결과에서도 유쾌한 별명을 숨기고 현장 안전 확보·분리·공식 신고 안내를 최우선으로 제공해요.
            </span>
          </p>

          <p v-if="error" class="rec-alert" role="alert">{{ error }}</p>

          <div
            v-if="quizFeedback"
            class="quiz-banner"
            :class="quizFeedback.correct ? 'is-correct' : 'is-wrong'"
            role="status"
          >
            <strong v-if="quizFeedback.correct">
              <Sparkles :size="15" style="display: inline; vertical-align: -2px" aria-hidden="true" />
              {{ quizFeedback.newlyUnlocked ? '정답이에요! 도감에 새로 해금했어요.' : '정답이에요! 복습을 완료했어요.' }}
            </strong>
            <strong v-else>아쉬워요, 다시 한번 생각해 볼까요?</strong>
            <p v-if="quizFeedback.explanation">{{ quizFeedback.explanation }}</p>
            <p v-else-if="quizFeedback.hint">힌트: {{ quizFeedback.hint }}</p>
          </div>

          <!-- 미해금 상태 또는 복습 모드: 해금 퀴즈 -->
          <div v-if="!selectedEntry.unlocked || showReviewQuiz" class="quiz-box">
            <div class="section-kicker">
              <span><HelpCircle :size="13" style="display: inline; vertical-align: -2px" aria-hidden="true" /> 도감 해금 퀴즈</span>
              <span>정답을 맞추면 판단기준 경계와 대응법이 열려요</span>
            </div>
            <p class="quiz-question">{{ selectedEntry.quizQuestion }}</p>
            <div class="quiz-options">
              <button
                v-for="(option, idx) in selectedEntry.quizOptions"
                :key="idx"
                type="button"
                class="quiz-option-btn"
                :disabled="submitting"
                @click="answerQuiz(idx)"
              >
                <span class="option-num tabular-nums">{{ idx + 1 }}</span>
                <span>{{ option }}</span>
              </button>
            </div>
          </div>

          <!-- 해금 완료: 판단기준 경계 + 행동 특징 + 구별하기 어려운 사례 + 적합한 대응법 -->
          <div v-if="selectedEntry.unlocked" class="unlocked-body">
            <div v-if="selectedEntry.ruleBasis" class="detail-sub">
              <h3>판단기준 경계 ({{ selectedEntry.ruleIds?.join(' · ') }})</h3>
              <p class="rule-basis-box" :class="{ 'is-safety': selectedEntry.safetyAlert }">
                {{ selectedEntry.ruleBasis }}
              </p>
            </div>

            <div class="detail-sub">
              <h3>행동 특징</h3>
              <ul class="trait-list">
                <li v-for="(trait, idx) in selectedEntry.traits" :key="idx">{{ trait }}</li>
              </ul>
            </div>

            <div v-if="selectedEntry.trickyCase" class="detail-sub">
              <h3>실제로 구별하기 어려운 사례</h3>
              <p class="case-context">{{ selectedEntry.trickyCase.context }}</p>
              <div class="boundary-grid">
                <div class="boundary-box is-legit">
                  <span class="boundary-tag">정당한 요청 · 예외 범위</span>
                  <p>“{{ selectedEntry.trickyCase.legitimateExample }}”</p>
                </div>
                <div class="boundary-box" :class="selectedEntry.safetyAlert ? 'is-danger' : 'is-problem'">
                  <span class="boundary-tag">{{ selectedEntry.safetyAlert ? '심각 위험 패턴' : '문제 행동 패턴' }}</span>
                  <p>“{{ selectedEntry.trickyCase.problemExample }}”</p>
                </div>
              </div>
              <p class="distinction-note"><strong>구별 기준</strong> · {{ selectedEntry.trickyCase.distinction }}</p>
            </div>

            <div v-if="selectedEntry.responseGuide" class="detail-sub">
              <div class="response-head">
                <h3>{{ selectedEntry.safetyAlert ? '안전 우선 대응법' : '현장 대응법' }}</h3>
                <button
                  type="button"
                  class="copy-pill"
                  @click="copySample(selectedEntry.responseGuide.samplePhrase)"
                >
                  <Check v-if="copied" :size="14" aria-hidden="true" />
                  <Copy v-else :size="14" aria-hidden="true" />
                  <span>{{ copied ? '복사했어요' : '대응 문구 복사' }}</span>
                </button>
              </div>
              <p class="response-principle">{{ selectedEntry.responseGuide.principle }}</p>
              <blockquote class="evidence-quote">
                <p>“{{ selectedEntry.responseGuide.samplePhrase }}”</p>
              </blockquote>
            </div>

            <button
              type="button"
              class="btn-outline"
              style="align-self: flex-start"
              @click="showReviewQuiz = !showReviewQuiz; quizFeedback = null"
            >
              {{ showReviewQuiz ? '퀴즈 접기' : '퀴즈 다시 풀어보기' }}
            </button>
          </div>
        </section>

        <!-- 42종 도감 목록 -->
        <section class="section-block">
          <div class="section-kicker">
            <span>행동 유형 목록</span>
            <span class="tabular-nums">{{ filteredItems.length }}종 표시 중</span>
          </div>

          <p v-if="!filteredItems.length" class="page-desc" style="text-align: center; padding: 28px 0">
            조건에 맞는 도감 항목이 없어요. 필터를 바꿔 보세요.
          </p>

          <div v-else class="dex-grid">
            <button
              v-for="item in filteredItems"
              :key="item.code"
              type="button"
              class="dex-tile"
              :class="{
                'is-unlocked': item.unlocked,
                'is-selected': selectedCode === item.code,
                'is-safety-tile': item.safetyAlert,
              }"
              @click="selectEntry(item.code)"
            >
              <div
                class="tile-art"
                :class="[
                  dexShapeClass(item.categoryCode, item.safetyAlert),
                  { 'is-locked': !item.unlocked, 'is-safety': item.safetyAlert },
                ]"
              >
                <svg
                  v-if="!item.safetyAlert && nicknameArt(item.code)"
                  :viewBox="nicknameArt(item.code).box"
                  width="56"
                  height="56"
                  aria-hidden="true"
                  preserveAspectRatio="xMidYMid meet"
                  overflow="hidden"
                >
                  <image v-if="nicknameArt(item.code).sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
                  <image v-else :href="secondSheet" width="1402" height="1122" />
                </svg>
                <component
                  v-else
                  :is="emblemComponent(item.iconKey)"
                  :size="24"
                  class="emblem-icon"
                  aria-hidden="true"
                />
              </div>
              <div class="tile-meta">
                <span class="tile-code tabular-nums">
                  <span>{{ item.code }}</span>
                  <span v-if="item.ruleIds?.length" class="tile-rule">{{ item.ruleIds.join('·') }}</span>
                  <CheckCircle2 v-if="item.unlocked" :size="13" :style="{ color: item.safetyAlert ? 'var(--status-danger-ink)' : 'var(--accent-coral)' }" aria-hidden="true" />
                  <Lock v-else :size="12" style="color: var(--ink-muted)" aria-hidden="true" />
                </span>
                <strong class="tile-name">{{ item.name }}</strong>
                <span class="tile-tag">{{ item.tagline }}</span>
              </div>
            </button>
          </div>
        </section>

        <p class="dex-disclaimer">{{ dex.disclaimer }}</p>
      </template>
    </div>
  </div>
</template>

<style scoped>
.dex-root {
  position: relative;
  flex: 1;
}
.dex-head {
  margin-bottom: 18px;
}
.dex-first {
  padding-top: 20px;
}
.progress-head {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: flex-end;
  gap: 8px;
  margin-bottom: 10px;
}
.progress-kicker {
  display: block;
  font-size: 12px;
  font-weight: 700;
  color: var(--ink-muted);
}
.progress-big {
  font-size: 24px;
  font-weight: 800;
  letter-spacing: -0.03em;
  color: var(--ink-primary);
  display: inline-flex;
  align-items: baseline;
  gap: 8px;
}
.progress-hint {
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-muted);
}
.progress-track {
  width: 100%;
  height: 10px;
  border-radius: 999px;
  background: var(--surface-subtle);
  overflow: hidden;
  margin-bottom: 14px;
}
.progress-fill {
  height: 100%;
  border-radius: 999px;
  background: var(--accent-gradient);
  transition: width 0.35s ease;
}
.cat-progress-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}
@media (min-width: 640px) {
  .cat-progress-row {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
.cat-stat {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: 2px 6px;
  padding: 8px 12px;
  border-radius: 12px;
  background: var(--surface-subtle);
  font-size: 12px;
  color: var(--ink-secondary);
}
.cat-stat strong {
  color: var(--ink-primary);
  font-weight: 800;
}
.cat-stat.is-safety {
  background: var(--status-danger-bg);
  color: var(--status-danger-ink);
}
.cat-stat.is-safety strong {
  color: var(--status-danger-ink);
}
.dex-filters {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.filter-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.dex-pill {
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
}
.dex-pill.is-sub {
  min-height: 32px;
  font-size: 12px;
}
.dex-pill.is-safety-pill {
  border-color: rgba(185, 28, 28, 0.28);
  color: var(--status-danger-ink);
}
.dex-pill.is-active {
  background: var(--ink-primary);
  border-color: var(--ink-primary);
  color: #FFFFFF;
}
.dex-pill.is-safety-pill.is-active {
  background: var(--status-danger-ink);
  border-color: var(--status-danger-ink);
  color: #FFFFFF;
}
.detail-panel {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.detail-top {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
}
.detail-identity {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  min-width: 0;
}
.detail-identity > div:last-child {
  min-width: 0;
}
.art-frame {
  position: relative;
  width: 76px;
  height: 76px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  overflow: hidden;
}
/* 분류별 배지 모양 변형 */
.shape-squircle {
  border-radius: 20px;
  background: #FFF4EE;
}
.shape-circle {
  border-radius: 50%;
  background: #FFF1F2;
}
.shape-leaf {
  border-radius: 12px 26px 12px 26px;
  background: #FEF9EC;
}
.shape-sharp {
  border-radius: 10px;
  background: #F1F5F9;
}
.shape-badge {
  border-radius: 16px;
  background: #F3F4F6;
  border: 1.5px solid var(--hairline);
  color: var(--ink-primary);
}
.shape-shield {
  border-radius: 14px 14px 28px 28px;
  background: var(--status-danger-bg);
  border: 1.5px solid rgba(185, 28, 28, 0.25);
  color: var(--status-danger-ink);
}
.tile-art.shape-squircle {
  border-radius: 15px;
}
.tile-art.shape-leaf {
  border-radius: 9px 18px 9px 18px;
}
.tile-art.shape-sharp {
  border-radius: 8px;
}
.tile-art.shape-badge {
  border-radius: 13px;
}
.tile-art.shape-shield {
  border-radius: 11px 11px 22px 22px;
}
.art-frame.is-locked svg,
.tile-art.is-locked svg {
  filter: grayscale(1) opacity(0.34);
}
.art-frame.is-locked.is-safety .emblem-icon,
.tile-art.is-locked.is-safety .emblem-icon {
  filter: none;
  opacity: 0.68;
}
.lock-dot {
  position: absolute;
  right: 5px;
  bottom: 5px;
  width: 24px;
  height: 24px;
  border-radius: 999px;
  background: var(--ink-primary);
  color: #FFFFFF;
  display: flex;
  align-items: center;
  justify-content: center;
}
.entry-code {
  display: block;
  font-size: 12px;
  font-weight: 700;
  color: var(--ink-muted);
}
.entry-title {
  margin: 2px 0;
  font-size: 20px;
  font-weight: 800;
  letter-spacing: -0.025em;
  color: var(--ink-primary);
}
.entry-tagline {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-secondary);
}
.meta-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}
.meta-chip {
  display: inline-flex;
  align-items: center;
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;
}
.meta-chip.tone-warn {
  background: var(--status-warn-bg);
  color: var(--status-warn-ink);
}
.meta-chip.tone-escalate {
  background: #FFF0E8;
  color: #C2410C;
}
.meta-chip.tone-danger {
  background: var(--status-danger-bg);
  color: var(--status-danger-ink);
}
.meta-chip.is-rule {
  background: var(--surface-subtle);
  color: var(--ink-primary);
}
.meta-chip.is-scope {
  background: var(--surface-subtle);
  color: var(--ink-secondary);
}
.safety-banner {
  margin: 0;
  padding: 12px 14px;
  border-radius: 14px;
  background: var(--status-danger-bg);
  color: var(--status-danger-ink);
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 13px;
  font-weight: 600;
  line-height: 1.55;
}
.close-btn {
  width: 36px;
  height: 36px;
  border-radius: 999px;
  border: 1px solid var(--hairline);
  background: var(--surface-white);
  color: var(--ink-secondary);
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  flex-shrink: 0;
}
.quiz-banner {
  padding: 14px 16px;
  border-radius: 16px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 14px;
  line-height: 1.55;
}
.quiz-banner.is-correct {
  background: var(--status-warn-bg);
  color: var(--ink-primary);
}
.quiz-banner.is-correct strong {
  color: var(--status-warn-ink);
}
.quiz-banner.is-wrong {
  background: var(--surface-subtle);
  color: var(--ink-secondary);
}
.quiz-banner p {
  margin: 0;
}
.quiz-box {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px;
  border-radius: 18px;
  background: var(--surface-subtle);
}
.quiz-question {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  line-height: 1.58;
  color: var(--ink-primary);
}
.quiz-options {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.quiz-option-btn {
  min-height: 48px;
  padding: 12px 14px;
  border-radius: 14px;
  border: 1px solid var(--hairline);
  background: var(--surface-white);
  display: flex;
  align-items: flex-start;
  gap: 10px;
  text-align: left;
  font-family: inherit;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--ink-primary);
  cursor: pointer;
  transition: border-color 0.15s ease, transform 0.15s ease;
}
.quiz-option-btn:hover:not(:disabled) {
  border-color: var(--ink-primary);
  transform: translateY(-1px);
}
.quiz-option-btn:disabled {
  opacity: 0.55;
  cursor: default;
}
.option-num {
  width: 22px;
  height: 22px;
  border-radius: 999px;
  background: var(--surface-subtle);
  color: var(--ink-secondary);
  font-size: 12px;
  font-weight: 800;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  margin-top: 1px;
}
.unlocked-body {
  display: flex;
  flex-direction: column;
  gap: 18px;
}
.detail-sub {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-top: 14px;
  border-top: 1px solid var(--hairline);
}
.detail-sub h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 800;
  color: var(--ink-primary);
}
.rule-basis-box {
  margin: 0;
  padding: 12px 14px;
  border-radius: 14px;
  background: var(--surface-subtle);
  font-size: 13.5px;
  line-height: 1.6;
  color: var(--ink-primary);
}
.rule-basis-box.is-safety {
  background: var(--status-danger-bg);
  color: var(--status-danger-ink);
}
.trait-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.trait-list li {
  position: relative;
  padding-left: 14px;
  font-size: 14px;
  line-height: 1.58;
  color: var(--ink-secondary);
}
.trait-list li::before {
  content: '·';
  position: absolute;
  left: 0;
  font-weight: 800;
  color: var(--ink-primary);
}
.case-context {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-muted);
}
.boundary-grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 10px;
}
@media (min-width: 560px) {
  .boundary-grid {
    grid-template-columns: 1fr 1fr;
  }
}
.boundary-box {
  padding: 13px 15px;
  border-radius: 16px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.boundary-box.is-legit {
  background: var(--surface-subtle);
}
.boundary-box.is-problem {
  background: var(--status-warn-bg);
}
.boundary-box.is-danger {
  background: var(--status-danger-bg);
}
.boundary-tag {
  font-size: 11px;
  font-weight: 800;
  color: var(--ink-secondary);
}
.boundary-box.is-problem .boundary-tag {
  color: var(--status-warn-ink);
}
.boundary-box.is-danger .boundary-tag {
  color: var(--status-danger-ink);
}
.boundary-box p {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  line-height: 1.55;
  color: var(--ink-primary);
}
.distinction-note {
  margin: 2px 0 0;
  font-size: 13px;
  line-height: 1.55;
  color: var(--ink-secondary);
}
.distinction-note strong {
  color: var(--ink-primary);
}
.response-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}
.response-principle {
  margin: 0;
  font-size: 14px;
  line-height: 1.58;
  color: var(--ink-secondary);
}
.dex-grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 10px;
}
@media (min-width: 480px) {
  .dex-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (min-width: 960px) {
  .dex-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
.dex-tile {
  padding: 12px 14px;
  border-radius: 16px;
  border: 1px solid var(--hairline);
  background: var(--surface-white);
  display: flex;
  align-items: center;
  gap: 12px;
  text-align: left;
  font-family: inherit;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease, transform 0.15s ease;
}
.dex-tile:hover {
  border-color: var(--ink-primary);
  transform: translateY(-1px);
}
.dex-tile.is-safety-tile {
  border-color: rgba(185, 28, 28, 0.24);
}
.dex-tile.is-selected {
  border-color: var(--ink-primary);
  background: var(--surface-subtle);
}
.dex-tile.is-safety-tile.is-selected {
  border-color: var(--status-danger-ink);
  background: var(--status-danger-bg);
}
.tile-art {
  width: 56px;
  height: 56px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  overflow: hidden;
}
.tile-meta {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.tile-code {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  font-weight: 700;
  color: var(--ink-muted);
}
.tile-rule {
  padding: 1px 5px;
  border-radius: 6px;
  background: var(--surface-subtle);
  color: var(--ink-secondary);
  font-size: 10px;
  font-weight: 700;
}
.dex-tile.is-safety-tile .tile-rule {
  background: var(--status-danger-bg);
  color: var(--status-danger-ink);
}
.tile-name {
  font-size: 15px;
  font-weight: 800;
  color: var(--ink-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tile-tag {
  font-size: 12px;
  color: var(--ink-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dex-disclaimer {
  margin: 12px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--ink-muted);
}
</style>
