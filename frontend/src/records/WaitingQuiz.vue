<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowRight, BookOpen, CheckCircle2, RotateCcw, Sparkles, X } from 'lucide-vue-next'
import {
  ALL_DEX_ENTRIES,
  loadCollected,
  loadServerDex,
  mergeServerDexItems,
  pickNextQuiz,
  submitServerDexQuiz,
  unlockNickname,
} from './dexQuiz.js'
import firstSheet from './art/o.webp'
import secondSheet from './art/n.webp'

const props = defineProps({
  memberId: { type: Number, required: true },
  statusText: { type: String, required: true },
})

const abort = new AbortController()
const entries = ref(ALL_DEX_ENTRIES)
const collected = ref(loadCollected(props.memberId))
const serverBacked = ref(false)
const quiz = ref(pickNextQuiz(entries.value, collected.value))
const wrongIndices = ref(new Set())
const retryHint = ref('')
const explanation = ref('')
const submitting = ref(false)
const solved = ref(false)
const justAdded = ref(false)
const lastAddedCode = ref('')
const showDex = ref(false)

const totalCount = computed(() => entries.value.length)
const collectedCount = computed(() => collected.value.size)
const progressPercent = computed(() =>
  totalCount.value ? Math.round((collectedCount.value / totalCount.value) * 100) : 0,
)
const allCollected = computed(() => collectedCount.value >= totalCount.value)

function nextQuestion() {
  const prevCode = quiz.value?.code || ''
  quiz.value = pickNextQuiz(entries.value, collected.value, prevCode)
  wrongIndices.value = new Set()
  retryHint.value = ''
  explanation.value = ''
  solved.value = false
  justAdded.value = false
}

async function syncServerDex() {
  try {
    const remote = await loadServerDex(props.memberId, abort.signal)
    if (!remote || abort.signal.aborted) return
    serverBacked.value = true
    entries.value = remote.entries
    collected.value = remote.collected
    if (!solved.value && !wrongIndices.value.size) {
      quiz.value = pickNextQuiz(entries.value, collected.value)
    }
  } catch {
    // 서버 도감 API가 없는 환경에서는 로컬 원본 퀴즈 데이터로 자연스럽게 동작
  }
}

async function choose(optionIndex) {
  if (solved.value || submitting.value || wrongIndices.value.has(optionIndex)) return

  if (serverBacked.value) {
    submitting.value = true
    try {
      const res = await submitServerDexQuiz(props.memberId, quiz.value.code, optionIndex, abort.signal)
      if (abort.signal.aborted) return
      if (res) {
        if (res.correct) {
          solved.value = true
          justAdded.value = Boolean(res.newlyUnlocked)
          explanation.value = res.explanation || quiz.value.explanation || ''
          if (res.dex?.items) {
            const merged = mergeServerDexItems(res.dex.items)
            const allowed = new Set(merged.map(item => item.code))
            entries.value = merged
            collected.value = new Set(
              res.dex.items.filter(item => item.unlocked && allowed.has(item.code)).map(item => item.code),
            )
          } else {
            const next = new Set(collected.value)
            next.add(quiz.value.code)
            collected.value = next
          }
          if (res.newlyUnlocked) lastAddedCode.value = quiz.value.code
        } else {
          const nextWrong = new Set(wrongIndices.value)
          nextWrong.add(optionIndex)
          wrongIndices.value = nextWrong
          retryHint.value = res.hint || '보기에서 실제로 확인된 행동과 그 전후 상황을 다시 살펴보세요.'
        }
        return
      }
    } catch {
      // 일시 오류 시 로컬 검증으로 폴백
    } finally {
      submitting.value = false
    }
  }

  // 로컬 원본 퀴즈 검증
  if (optionIndex === quiz.value.correctIndex) {
    solved.value = true
    const { collected: updated, added } = unlockNickname(props.memberId, quiz.value.code)
    collected.value = new Set(updated)
    justAdded.value = added
    explanation.value = quiz.value.explanation || ''
    if (added) lastAddedCode.value = quiz.value.code
  } else {
    const nextWrong = new Set(wrongIndices.value)
    nextWrong.add(optionIndex)
    wrongIndices.value = nextWrong
    retryHint.value = '보기에서 실제로 확인된 행동과 그 전후 상황을 다시 살펴보세요.'
  }
}

function toggleDex() {
  showDex.value = !showDex.value
}

watch(() => props.memberId, nextId => {
  serverBacked.value = false
  entries.value = ALL_DEX_ENTRIES
  collected.value = loadCollected(nextId)
  quiz.value = pickNextQuiz(entries.value, collected.value)
  wrongIndices.value = new Set()
  retryHint.value = ''
  explanation.value = ''
  solved.value = false
  justAdded.value = false
  lastAddedCode.value = ''
  syncServerDex()
})

onMounted(syncServerDex)
onBeforeUnmount(() => {
  abort.abort()
})
</script>

<template>
  <div class="wq-wrap animate-pop-in">
    <!-- 상단: 눈에 잘 띄는 분석 진행 오브 + 상태 문구 -->
    <div class="wq-hero-status">
      <div class="wq-orb-lg" aria-hidden="true"></div>
      <div class="wq-status-text">{{ statusText }}</div>
      <p class="wq-lead">기다리는 동안 진상도감 퀴즈를 풀어보세요</p>
    </div>

    <!-- 중앙: 원본 진상도감 퀴즈 카드 또는 미니 도감 -->
    <section v-if="!showDex" class="wq-card" aria-live="polite">
      <div class="wq-card-top">
        <span class="wq-badge" :class="{ 'is-new': quiz.isNewTarget }">
          {{ quiz.isNewTarget ? '미수집 도감' : '랜덤 복습' }}
        </span>
        <span class="wq-code tabular-nums">{{ quiz.category }} · #{{ quiz.code }}</span>
      </div>

      <!-- 캐릭터 실루엣 -> 정답 시 컬러 공개 -->
      <div class="wq-art-stage" :class="{ 'is-revealed': solved }">
        <svg
          :viewBox="quiz.box"
          width="104"
          height="104"
          aria-hidden="true"
          preserveAspectRatio="xMidYMid meet"
          overflow="hidden"
          class="wq-art"
          :class="{ 'is-silhouette': !solved, 'is-pop': solved }"
        >
          <image v-if="quiz.sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
          <image v-else :href="secondSheet" width="1402" height="1122" />
        </svg>
        <span v-if="!solved" class="wq-qmark" aria-hidden="true">?</span>
      </div>

      <p class="wq-question">{{ quiz.question }}</p>

      <template v-if="!solved">
        <p v-if="retryHint" class="wq-retry-msg">
          <RotateCcw :size="13" aria-hidden="true" />
          <span>{{ retryHint }}</span>
        </p>

        <div class="wq-options">
          <button
            v-for="(option, idx) in quiz.options"
            :key="idx"
            type="button"
            class="wq-option-btn"
            :class="{ 'is-wrong': wrongIndices.has(idx) }"
            :disabled="submitting || wrongIndices.has(idx)"
            @click="choose(idx)"
          >
            <span class="wq-option-num tabular-nums">{{ idx + 1 }}</span>
            <span class="wq-option-text">{{ option }}</span>
          </button>
        </div>
      </template>

      <!-- 정답 & 도감 등록 연출 -->
      <div v-else class="wq-result animate-pop-in">
        <div class="wq-unlock-chip" :class="{ 'is-added': justAdded }">
          <Sparkles v-if="justAdded" :size="14" aria-hidden="true" />
          <CheckCircle2 v-else :size="14" aria-hidden="true" />
          <span>
            {{ justAdded ? '진상도감에 추가됐어요! +1' : '정답이에요! 이미 도감에 있어요' }}
          </span>
        </div>

        <h2 class="wq-char-name">{{ quiz.name }}</h2>
        <p v-if="quiz.tagline" class="wq-char-tagline">“{{ quiz.tagline }}”</p>
        <p v-if="explanation" class="wq-explanation">{{ explanation }}</p>

        <button type="button" class="wq-next-btn" @click="nextQuestion">
          <span>다음 퀴즈 풀기</span>
          <ArrowRight :size="15" aria-hidden="true" />
        </button>
      </div>
    </section>

    <!-- 미니 도감 그리드 -->
    <section v-else class="wq-card wq-dex-panel animate-pop-in" aria-label="내 진상도감">
      <div class="wq-dex-head">
        <div>
          <strong class="wq-dex-title">내 진상도감</strong>
          <span class="wq-dex-sub tabular-nums">{{ collectedCount }} / {{ totalCount }} 수집</span>
        </div>
        <button type="button" class="wq-close-btn" @click="toggleDex" aria-label="퀴즈로 돌아가기">
          <X :size="16" aria-hidden="true" />
        </button>
      </div>

      <div class="wq-dex-grid">
        <div
          v-for="entry in entries"
          :key="entry.code"
          class="wq-dex-cell"
          :class="{
            'is-owned': collected.has(entry.code),
            'is-just-added': entry.code === lastAddedCode,
          }"
          :title="collected.has(entry.code) ? `${entry.name} (${entry.category})` : '미수집'"
        >
          <svg
            :viewBox="entry.box"
            width="40"
            height="40"
            aria-hidden="true"
            preserveAspectRatio="xMidYMid meet"
            overflow="hidden"
            class="wq-dex-art"
            :class="{ 'is-silhouette': !collected.has(entry.code) }"
          >
            <image v-if="entry.sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
            <image v-else :href="secondSheet" width="1402" height="1122" />
          </svg>
          <span class="wq-dex-label">
            {{ collected.has(entry.code) ? entry.name : '???' }}
          </span>
          <span v-if="entry.code === lastAddedCode" class="wq-new-dot">NEW</span>
        </div>
      </div>

      <button type="button" class="wq-next-btn" style="margin-top: 12px" @click="toggleDex">
        <span>퀴즈 계속 풀기</span>
      </button>
    </section>

    <!-- 하단: 진상도감 수집 진행률 바 -->
    <div class="wq-progress-bar">
      <div class="wq-progress-info">
        <span class="wq-progress-label">
          <BookOpen :size="14" aria-hidden="true" />
          <span>진상도감</span>
          <strong class="tabular-nums">{{ collectedCount }} / {{ totalCount }}</strong>
          <em v-if="allCollected" class="wq-complete-tag">완성!</em>
        </span>
        <button type="button" class="wq-dex-toggle" @click="toggleDex">
          {{ showDex ? '퀴즈 보기' : '도감 보기' }}
        </button>
      </div>
      <div class="wq-track" aria-hidden="true">
        <div class="wq-fill" :style="{ width: progressPercent + '%' }"></div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.wq-wrap {
  width: 100%;
  max-width: 460px;
  max-height: calc(100dvh - 28px);
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 6px 4px;
}

/* 상단 진행 상태: 크게 눈에 띄게 */
.wq-hero-status {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding-bottom: 4px;
}

.wq-orb-lg {
  width: 52px;
  height: 52px;
  border-radius: 999px;
  background: var(--accent-gradient);
  filter: blur(0.8px);
  box-shadow: 0 8px 24px rgba(255, 114, 114, 0.28);
  animation: orbSpin 1.4s ease-in-out infinite;
}

.wq-status-text {
  font-size: 20px;
  font-weight: 800;
  color: var(--ink-primary);
  letter-spacing: -0.03em;
  line-height: 1.3;
}

.wq-lead {
  margin: -4px 0 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-muted);
}

.wq-card {
  width: 100%;
  background: var(--surface-white);
  border: 1px solid var(--hairline);
  border-radius: 24px;
  padding: 18px 18px 16px;
  box-shadow: 0 12px 32px rgba(20, 20, 22, 0.07);
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
}

.wq-card-top {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}

.wq-badge {
  font-size: 11px;
  font-weight: 800;
  padding: 3px 9px;
  border-radius: 999px;
  background: var(--surface-subtle);
  color: var(--ink-secondary);
  flex-shrink: 0;
}

.wq-badge.is-new {
  background: var(--status-warn-bg);
  color: var(--status-warn-ink);
}

.wq-code {
  font-size: 12px;
  font-weight: 700;
  color: var(--ink-muted);
  text-align: right;
}

.wq-art-stage {
  position: relative;
  width: 106px;
  height: 106px;
  border-radius: 22px;
  background: var(--surface-subtle);
  display: flex;
  align-items: center;
  justify-content: center;
  margin: 4px 0 10px;
  transition: background 0.3s ease, box-shadow 0.3s ease;
}

.wq-art-stage.is-revealed {
  background: radial-gradient(circle at 50% 45%, rgba(255, 193, 128, 0.28), rgba(255, 138, 174, 0.14) 65%, transparent);
  box-shadow: 0 8px 24px rgba(255, 114, 114, 0.16);
}

.wq-art-stage.is-safety {
  background: var(--status-danger-bg);
  box-shadow: none;
}

.wq-art {
  width: 94px;
  height: 94px;
  transition: filter 0.35s ease, transform 0.35s cubic-bezier(0.22, 1, 0.36, 1);
}

.wq-art.is-silhouette {
  filter: brightness(0) opacity(0.16);
}

.wq-art.is-pop {
  transform: scale(1.06);
  filter: drop-shadow(0 6px 14px rgba(20, 20, 22, 0.12));
}

.wq-icon-fallback {
  color: var(--ink-secondary);
  opacity: 0.75;
}

.wq-icon-fallback.is-safety {
  color: var(--status-danger-ink);
  opacity: 1;
}

.wq-qmark {
  position: absolute;
  font-size: 28px;
  font-weight: 900;
  color: var(--ink-primary);
  opacity: 0.55;
  pointer-events: none;
}

.wq-question {
  margin: 0 0 12px;
  font-size: 15px;
  font-weight: 800;
  letter-spacing: -0.02em;
  line-height: 1.48;
  color: var(--ink-primary);
  word-break: keep-all;
}

.wq-retry-msg {
  margin: 0 0 10px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  font-weight: 700;
  color: var(--status-danger-ink);
  line-height: 1.4;
}

.wq-options {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.wq-option-btn {
  width: 100%;
  padding: 11px 13px;
  border-radius: 14px;
  border: 1.5px solid var(--hairline);
  background: var(--surface-white);
  display: flex;
  align-items: flex-start;
  gap: 10px;
  text-align: left;
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  line-height: 1.45;
  color: var(--ink-primary);
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease, transform 0.12s ease;
}

.wq-option-btn:hover:not(:disabled) {
  border-color: var(--ink-primary);
  background: var(--surface-subtle);
  transform: translateY(-1px);
}

.wq-option-btn.is-wrong {
  border-color: rgba(220, 38, 38, 0.32);
  background: var(--status-danger-bg);
  color: var(--status-danger-ink);
  opacity: 0.62;
  text-decoration: line-through;
  cursor: default;
}

.wq-option-num {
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

.wq-option-text {
  word-break: keep-all;
}

.wq-result {
  width: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
}

.wq-unlock-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 12px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 800;
  background: var(--surface-subtle);
  color: var(--ink-primary);
}

.wq-unlock-chip.is-added {
  background: var(--accent-gradient);
  color: #FFFFFF;
  box-shadow: 0 4px 14px rgba(255, 114, 114, 0.28);
}

.wq-char-name {
  margin: 4px 0 0;
  font-size: 20px;
  font-weight: 800;
  letter-spacing: -0.03em;
  color: var(--ink-primary);
}

.wq-char-tagline {
  margin: 0;
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-secondary);
}

.wq-explanation {
  margin: 4px 0 8px;
  padding: 10px 12px;
  border-radius: 12px;
  background: var(--surface-subtle);
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--ink-secondary);
  text-align: left;
  word-break: keep-all;
}

.wq-next-btn {
  width: 100%;
  min-height: 44px;
  border: 0;
  border-radius: 14px;
  background: var(--ink-primary);
  color: #FFFFFF;
  font-family: inherit;
  font-size: 14px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  cursor: pointer;
}

.wq-next-btn:hover {
  opacity: 0.92;
}

/* 미니 도감 */
.wq-dex-panel {
  align-items: stretch;
  text-align: left;
}

.wq-dex-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.wq-dex-title {
  font-size: 15px;
  font-weight: 800;
  color: var(--ink-primary);
  margin-right: 8px;
}

.wq-dex-sub {
  font-size: 12px;
  font-weight: 700;
  color: var(--ink-muted);
}

.wq-close-btn {
  width: 30px;
  height: 30px;
  border-radius: 999px;
  border: 1px solid var(--hairline);
  background: var(--surface-white);
  color: var(--ink-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.wq-dex-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
  max-height: 230px;
  overflow-y: auto;
  padding: 2px;
}

.wq-dex-cell {
  position: relative;
  border-radius: 12px;
  padding: 8px 4px 6px;
  background: var(--surface-subtle);
  border: 1px solid transparent;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
}

.wq-dex-cell.is-owned {
  background: var(--surface-white);
  border-color: var(--hairline);
}

.wq-dex-cell.is-just-added {
  border-color: var(--accent-coral);
  box-shadow: 0 0 0 2px rgba(255, 114, 114, 0.2);
}

.wq-dex-art {
  width: 38px;
  height: 38px;
}

.wq-dex-art.is-silhouette {
  filter: brightness(0) opacity(0.16);
}

.wq-dex-code-icon {
  width: 38px;
  height: 38px;
  border-radius: 10px;
  background: rgba(20, 20, 22, 0.06);
  color: var(--ink-muted);
  font-size: 11px;
  font-weight: 800;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.wq-dex-code-icon.is-owned {
  background: var(--status-warn-bg);
  color: var(--status-warn-ink);
}

.wq-dex-label {
  font-size: 10px;
  font-weight: 700;
  color: var(--ink-secondary);
  line-height: 1.2;
  text-align: center;
  word-break: keep-all;
}

.wq-new-dot {
  position: absolute;
  top: 4px;
  right: 4px;
  padding: 1px 4px;
  border-radius: 999px;
  background: var(--accent-coral);
  color: #FFFFFF;
  font-size: 9px;
  font-weight: 800;
}

/* 하단 진행률 바 */
.wq-progress-bar {
  width: 100%;
  background: var(--surface-white);
  border: 1px solid var(--hairline);
  border-radius: 16px;
  padding: 11px 14px;
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.wq-progress-info {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.wq-progress-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-secondary);
}

.wq-progress-label strong {
  color: var(--ink-primary);
}

.wq-complete-tag {
  font-style: normal;
  font-size: 11px;
  font-weight: 800;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--status-warn-bg);
  color: var(--status-warn-ink);
}

.wq-dex-toggle {
  border: 0;
  background: transparent;
  font-family: inherit;
  font-size: 12px;
  font-weight: 800;
  color: var(--ink-primary);
  text-decoration: underline;
  text-underline-offset: 3px;
  cursor: pointer;
}

.wq-track {
  width: 100%;
  height: 7px;
  border-radius: 999px;
  background: var(--surface-subtle);
  overflow: hidden;
}

.wq-fill {
  height: 100%;
  border-radius: 999px;
  background: var(--accent-gradient);
  transition: width 0.35s ease;
}

@media (prefers-reduced-motion: reduce) {
  .wq-orb-lg,
  .wq-art,
  .wq-fill {
    animation: none;
    transition: none;
  }
}
</style>
