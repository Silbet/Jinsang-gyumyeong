<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  ArrowLeft, Check, CheckCircle2, Copy, Gamepad2, RotateCcw, Send, ShieldAlert, Sparkles,
} from 'lucide-vue-next'
import firstSheet from './art/o.webp'
import secondSheet from './art/n.webp'
import { privacyHints, maskHint } from './privacy.js'
import {
  DIFFICULTY_FILTERS, WORKPLACE_FILTERS, buildDisplayMessages, customerProfile, difficultyMeta, evaluateSimulator,
  fetchScenarios, filterScenarios, moodBadge, outcomeBadge, sendSimulatorTurn, simulatorApi,
  simulatorMessage, tensionTone,
} from './simulator.js'

const props = defineProps({ memberId: { type: Number, required: true } })
const emit = defineEmits(['expired'])

const abort = new AbortController()
const api = simulatorApi(props.memberId, abort.signal)

const loading = ref(true)
const catalog = ref(null)
const workplace = ref('ALL')
const difficulty = ref('ALL')
const error = ref('')

// Active session state
const activeScenario = ref(null)
const messages = ref([]) // { speaker: 'CUSTOMER'|'EMPLOYEE', text, mood?, coaching? }
const tension = ref(60)
const turnNumber = ref(0)
const suggestions = ref([])
const safetyMode = ref(false)
const safetyNotice = ref('')
const finished = ref(false)
const oneTurnClear = ref(false)
const draft = ref('')
const pendingReply = ref('')
const confirmed = ref(true)
const busy = ref(false)
const evaluating = ref(false)
const evaluation = ref(null)
const copiedIdx = ref(-1)
const chatEnd = ref(null)
let copyTimer = null
let sessionGen = 0

const workplaceFilters = computed(() => {
  const remote = catalog.value?.workplaces
  if (Array.isArray(remote) && remote.length) {
    return [{ code: 'ALL', label: '전체 직종' }, ...remote]
  }
  return WORKPLACE_FILTERS
})
const filteredScenarios = computed(() =>
  filterScenarios(catalog.value?.scenarios, workplace.value, difficulty.value),
)
const activeProfile = computed(() => customerProfile(activeScenario.value))
const displayMessages = computed(() => buildDisplayMessages(messages.value, pendingReply.value))
const hints = computed(() => privacyHints(draft.value))
const trimmedLen = computed(() => draft.value.trim().length)
const employeeTurnCount = computed(() => messages.value.filter(m => m.speaker === 'EMPLOYEE').length)
const canSendCustom = computed(() =>
  !busy.value && !evaluating.value && !finished.value && confirmed.value
  && trimmedLen.value >= 2 && trimmedLen.value <= 300,
)

watch(hints, next => {
  if (next.length > 0) confirmed.value = false
})

async function loadCatalog() {
  loading.value = true
  error.value = ''
  try {
    const data = await fetchScenarios(api)
    if (abort.signal.aborted) return
    catalog.value = data
  } catch (err) {
    if (abort.signal.aborted) return
    if (err?.status === 401) return emit('expired')
    error.value = simulatorMessage(err)
  } finally {
    loading.value = false
  }
}

function startScenario(scenario) {
  sessionGen++
  activeScenario.value = scenario
  messages.value = [{ speaker: 'CUSTOMER', text: scenario.openingLine, mood: 'PERSISTENT' }]
  tension.value = scenario.initialTension
  turnNumber.value = 0
  suggestions.value = [...scenario.initialSuggestions]
  safetyMode.value = Boolean(scenario.safetyScenario)
  safetyNotice.value = scenario.safetyScenario
    ? '심각 단계 위협이 포함된 도전 시나리오예요. 설득보다 명확한 중단 고지와 보호 기준을 연습해 보세요.'
    : ''
  finished.value = false
  oneTurnClear.value = false
  draft.value = ''
  pendingReply.value = ''
  confirmed.value = true
  busy.value = false
  evaluating.value = false
  evaluation.value = null
  error.value = ''
}

function backToLobby() {
  sessionGen++
  activeScenario.value = null
  messages.value = []
  pendingReply.value = ''
  busy.value = false
  evaluating.value = false
  evaluation.value = null
  error.value = ''
}

function serializeHistory() {
  return messages.value.map(m => ({ speaker: m.speaker, text: m.text }))
}

async function submitReply(text, isQuickChoice = false) {
  if (!activeScenario.value || busy.value || evaluating.value || finished.value) return
  const clean = String(text ?? '').trim()
  if (clean.length < 2 || clean.length > 300) return
  if (!isQuickChoice && !confirmed.value) return

  const gen = sessionGen
  const historyBefore = serializeHistory()
  const previousDraft = draft.value
  pendingReply.value = clean
  if (!isQuickChoice) draft.value = ''
  busy.value = true
  error.value = ''
  nextTick(() => {
    if (gen === sessionGen && !abort.signal.aborted) {
      chatEnd.value?.scrollIntoView?.({ behavior: 'smooth', block: 'nearest' })
    }
  })
  try {
    const res = await sendSimulatorTurn(api, {
      scenarioCode: activeScenario.value.code,
      history: historyBefore,
      userMessage: clean,
      currentTension: tension.value,
      confirmed: true,
      customInput: !isQuickChoice,
    })
    if (gen !== sessionGen || abort.signal.aborted) return
    pendingReply.value = ''
    messages.value.push({ speaker: 'EMPLOYEE', text: clean, coaching: res.turnCoaching })
    messages.value.push({
      speaker: 'CUSTOMER',
      text: res.customerReply,
      mood: res.customerMood,
      delta: res.tensionDelta,
    })
    tension.value = res.nextTension
    turnNumber.value = res.turnNumber
    suggestions.value = res.suggestedReplies ?? []
    finished.value = Boolean(res.finished)
    if (res.oneTurnClear) oneTurnClear.value = true
    if (res.safetyMode) {
      safetyMode.value = true
      if (res.safetyNotice) safetyNotice.value = res.safetyNotice
    }
    if (isQuickChoice) draft.value = ''
    busy.value = false
    await nextTick()
    chatEnd.value?.scrollIntoView?.({ behavior: 'smooth', block: 'nearest' })
    if (res.finished) {
      await finishAndEvaluate()
    }
  } catch (err) {
    if (gen !== sessionGen || abort.signal.aborted) return
    pendingReply.value = ''
    if (!isQuickChoice && !draft.value) draft.value = previousDraft
    if (err?.status === 401) return emit('expired')
    error.value = simulatorMessage(err)
  } finally {
    if (gen === sessionGen) {
      pendingReply.value = ''
      busy.value = false
    }
  }
}

async function finishAndEvaluate() {
  if (!activeScenario.value || evaluating.value || employeeTurnCount.value === 0) return
  const gen = sessionGen
  evaluating.value = true
  error.value = ''
  try {
    const res = await evaluateSimulator(api, {
      scenarioCode: activeScenario.value.code,
      history: serializeHistory(),
      finalTension: tension.value,
      confirmed: true,
    })
    if (gen !== sessionGen || abort.signal.aborted) return
    finished.value = true
    evaluation.value = res
    await nextTick()
    chatEnd.value?.scrollIntoView?.({ behavior: 'smooth', block: 'nearest' })
  } catch (err) {
    if (gen !== sessionGen || abort.signal.aborted) return
    if (err?.status === 401) return emit('expired')
    error.value = simulatorMessage(err)
  } finally {
    if (gen === sessionGen) evaluating.value = false
  }
}

async function copyBetter(idx, text) {
  if (!text) return
  error.value = ''
  try {
    if (!navigator.clipboard?.writeText) throw new Error('Clipboard unavailable')
    await navigator.clipboard.writeText(text)
    if (abort.signal.aborted) return
    copiedIdx.value = idx
    clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copiedIdx.value = -1 }, 1800)
  } catch {
    error.value = '복사하지 못했어요. 문구를 직접 선택해 복사해 주세요.'
  }
}

onMounted(() => loadCatalog())
onBeforeUnmount(() => {
  abort.abort()
  clearTimeout(copyTimer)
})
</script>

<template>
  <div class="sim-root" :class="{ 'safety-mode': safetyMode && activeScenario }">
    <div class="aura-backdrop" :class="{ 'safety-mode': safetyMode && activeScenario }" aria-hidden="true"></div>
    <div class="page-wrap animate-pop-in">
      <!-- 1. 시나리오 선택 로비 -->
      <template v-if="!activeScenario">
        <header class="sim-head">
          <span class="eyebrow-label">
            <Gamepad2 :size="14" style="color: var(--accent-coral)" aria-hidden="true" />
            진상 대응 시뮬레이터 · 실전 롤플레이
          </span>
          <h1 class="page-title">가상 손님에게 직접 응대하고<br />바로 피드백 받아보세요</h1>
          <p class="page-desc">
            직종과 난이도를 골라 직원이 되어 응대해 보세요. 내가 한 말에 따라 손님의 긴장도와 반응이 실시간으로 바뀌고, 끝나면 개선할 표현까지 정리해 드려요.
          </p>
        </header>

        <p v-if="loading && !catalog" class="page-desc" role="status">시뮬레이터 시나리오를 불러오고 있어요.</p>

        <div v-else-if="error && !catalog" class="rec-alert" role="alert">
          <span>{{ error }}</span>
          <button type="button" class="btn-text" @click="loadCatalog">다시 불러오기</button>
        </div>

        <template v-else-if="catalog">
          <section class="section-block sim-first">
            <div class="section-kicker">
              <span>직종 · 난이도 선택</span>
              <span>원하는 상황을 골라 바로 시작해요</span>
            </div>

            <div class="filter-pills" role="group" aria-label="직종 필터">
              <button
                v-for="w in workplaceFilters"
                :key="w.code"
                type="button"
                class="sim-pill"
                :class="{ 'is-active': workplace === w.code }"
                :aria-pressed="workplace === w.code"
                @click="workplace = w.code"
              >
                {{ w.label }}
              </button>
            </div>
            <div class="filter-pills" role="group" aria-label="난이도 필터" style="margin-top: 8px">
              <button
                v-for="d in DIFFICULTY_FILTERS"
                :key="d.code"
                type="button"
                class="sim-pill is-sub"
                :class="{ 'is-active': difficulty === d.code }"
                :aria-pressed="difficulty === d.code"
                @click="difficulty = d.code"
              >
                {{ d.label }}
              </button>
            </div>
          </section>

          <section class="section-block">
            <div class="section-kicker">
              <span>도전 시나리오</span>
              <span class="tabular-nums">{{ filteredScenarios.length }}개</span>
            </div>

            <p v-if="!filteredScenarios.length" class="page-desc" style="text-align: center; padding: 24px 0">
              조건에 맞는 시나리오가 없어요. 필터를 바꿔 보세요.
            </p>

            <div v-else class="scenario-grid">
              <article
                v-for="sc in filteredScenarios"
                :key="sc.code"
                class="scenario-card"
                :class="{ 'is-safety': sc.safetyScenario }"
              >
                <div class="sc-badges">
                  <span class="sc-chip is-work">{{ sc.workplaceLabel }}</span>
                  <span class="sc-chip" :class="`diff-${sc.difficulty.toLowerCase()}`">{{ sc.difficultyLabel }}</span>
                  <span class="sc-diff-hint">{{ difficultyMeta(sc.difficulty).hint }}</span>
                  <span class="sc-turns tabular-nums">최대 {{ sc.maxTurns }}턴</span>
                </div>
                <div class="sc-persona-row">
                  <div class="kakao-avatar is-sm" :class="{ 'is-safety': sc.safetyScenario }" aria-hidden="true">
                    <svg
                      v-if="customerProfile(sc).art"
                      :viewBox="customerProfile(sc).art.box"
                      width="32"
                      height="32"
                      preserveAspectRatio="xMidYMid meet"
                      overflow="hidden"
                    >
                      <image v-if="customerProfile(sc).art.sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
                      <image v-else :href="secondSheet" width="1402" height="1122" />
                    </svg>
                    <ShieldAlert v-else :size="18" class="avatar-safety-icon" />
                  </div>
                  <div class="sc-persona-copy">
                    <span class="sc-persona-name">{{ customerProfile(sc).name }}</span>
                    <h2 class="sc-title">{{ sc.title }}</h2>
                  </div>
                </div>
                <p class="sc-summary">{{ sc.summary }}</p>
                <blockquote class="sc-opening">“{{ sc.openingLine }}”</blockquote>
                <button type="button" class="btn-outline sc-start-btn" @click="startScenario(sc)">
                  <Sparkles :size="14" aria-hidden="true" />
                  <span>이 상황 연습하기</span>
                </button>
              </article>
            </div>
          </section>

          <p class="sim-disclaimer">{{ catalog.disclaimer }}</p>
        </template>
      </template>

      <!-- 2. 시뮬레이션 플레이 & 결과 화면 -->
      <template v-else>
        <div class="play-topbar">
          <button type="button" class="btn-text" @click="backToLobby">
            <ArrowLeft :size="15" aria-hidden="true" />
            <span>시나리오 목록</span>
          </button>
          <div class="play-badges">
            <span class="sc-chip is-work">{{ activeScenario.workplaceLabel }}</span>
            <span class="sc-chip" :class="`diff-${activeScenario.difficulty.toLowerCase()}`">{{ activeScenario.difficultyLabel }}</span>
          </div>
        </div>

        <section class="section-block sim-stage-head">
          <div class="stage-title-row">
            <div>
              <h1 class="stage-title">{{ activeScenario.title }}</h1>
              <p class="stage-goal">{{ activeScenario.goal }}</p>
            </div>
            <span class="turn-pill tabular-nums">{{ turnNumber }} / {{ activeScenario.maxTurns }}턴</span>
          </div>

          <div class="tension-wrap">
            <div class="tension-label">
              <span>손님 긴장도 · {{ difficultyMeta(activeScenario.difficulty).hint }}</span>
              <strong class="tabular-nums" :class="`tone-${tensionTone(tension)}`">{{ tension }}%</strong>
            </div>
            <div class="tension-track" aria-hidden="true">
              <div
                class="tension-fill"
                :class="`tone-${tensionTone(tension)}`"
                :style="{ width: tension + '%' }"
              ></div>
            </div>
          </div>

          <p v-if="safetyMode && safetyNotice" class="safety-banner" role="note">
            <ShieldAlert :size="16" style="flex-shrink: 0" aria-hidden="true" />
            <span>{{ safetyNotice }}</span>
          </p>
        </section>

        <!-- 대화 로그 (카카오톡 스타일 손님 프로필) -->
        <section class="section-block chat-stage" aria-label="시뮬레이션 대화">
          <div v-for="(msg, idx) in displayMessages" :key="idx" class="chat-turn" :class="msg.speaker === 'EMPLOYEE' ? 'is-emp' : 'is-cust'">
            <template v-if="msg.speaker === 'CUSTOMER'">
              <div class="kakao-avatar" :class="{ 'is-safety': activeProfile.isSafety }" aria-hidden="true">
                <svg
                  v-if="activeProfile.art"
                  :viewBox="activeProfile.art.box"
                  width="38"
                  height="38"
                  preserveAspectRatio="xMidYMid meet"
                  overflow="hidden"
                >
                  <image v-if="activeProfile.art.sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
                  <image v-else :href="secondSheet" width="1402" height="1122" />
                </svg>
                <ShieldAlert v-else :size="20" class="avatar-safety-icon" />
              </div>
              <div class="chat-body-col">
                <div class="chat-meta">
                  <strong class="kakao-name">{{ activeProfile.name }}</strong>
                  <span v-if="msg.mood" class="mood-tag" :class="`tone-${moodBadge(msg.mood).tone}`">
                    {{ moodBadge(msg.mood).label }}
                  </span>
                  <span
                    v-if="typeof msg.delta === 'number' && msg.delta !== 0"
                    class="delta-tag tabular-nums"
                    :class="msg.delta < 0 ? 'is-down' : 'is-up'"
                  >
                    {{ msg.delta > 0 ? `+${msg.delta}%` : `${msg.delta}%` }}
                  </span>
                </div>
                <div class="chat-bubble is-kakao-cust">{{ msg.text }}</div>
              </div>
            </template>
            <template v-else>
              <div class="chat-meta">
                <strong>나 (직원)</strong>
              </div>
              <div class="chat-bubble is-kakao-emp">{{ msg.text }}</div>
              <p v-if="msg.coaching" class="turn-coaching">
                <Sparkles :size="13" style="flex-shrink: 0; margin-top: 2px" aria-hidden="true" />
                <span>{{ msg.coaching }}</span>
              </p>
            </template>
          </div>
          <div v-if="busy" class="chat-turn is-cust" role="status">
            <div class="kakao-avatar" :class="{ 'is-safety': activeProfile.isSafety }" aria-hidden="true">
              <svg
                v-if="activeProfile.art"
                :viewBox="activeProfile.art.box"
                width="38"
                height="38"
                preserveAspectRatio="xMidYMid meet"
                overflow="hidden"
              >
                <image v-if="activeProfile.art.sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
                <image v-else :href="secondSheet" width="1402" height="1122" />
              </svg>
              <ShieldAlert v-else :size="20" class="avatar-safety-icon" />
            </div>
            <div class="chat-body-col">
              <div class="chat-meta"><strong class="kakao-name">{{ activeProfile.name }}</strong></div>
              <div class="chat-bubble is-kakao-cust is-typing">답변을 생각하고 있어요…</div>
            </div>
          </div>
          <p v-if="evaluating" class="page-desc" role="status">응대 내용을 돌아보며 피드백을 정리하고 있어요…</p>
          <div ref="chatEnd"></div>
        </section>

        <p v-if="error" class="rec-alert" role="alert">{{ error }}</p>

        <!-- 입력 영역 (진행 중일 때) -->
        <section v-if="!finished && !evaluation" class="section-block sim-controls">
          <div v-if="suggestions.length" class="quick-wrap">
            <div class="section-kicker">
              <span>상황별 선택지로 응대하기</span>
              <span>좋은 답·함정·나쁜 답이 섞여 있어요</span>
            </div>
            <div class="quick-list">
              <button
                v-for="(choice, idx) in suggestions"
                :key="idx"
                type="button"
                class="quick-btn"
                :disabled="busy || evaluating"
                @click="submitReply(choice, true)"
              >
                <span class="quick-num tabular-nums">{{ idx + 1 }}</span>
                <span>“{{ choice }}”</span>
              </button>
            </div>
          </div>

          <form class="custom-form" @submit.prevent="submitReply(draft, false)">
            <div class="input-head">
              <label for="sim-reply" class="input-label">또는 직접 말해보기</label>
              <span class="char-count tabular-nums" :class="{ 'is-over': trimmedLen > 300 }">{{ trimmedLen }} / 300자</span>
            </div>
            <textarea
              id="sim-reply"
              v-model="draft"
              class="turn-textarea"
              rows="2"
              maxlength="300"
              :disabled="busy || evaluating"
              placeholder="손님에게 건넬 말을 실제 말투로 적어 보세요."
            />

            <div v-if="hints.length" class="hint-wrap">
              <p class="sim-note" role="status">개인정보일 수 있는 부분이 있어요. 가린 뒤 보내 주세요.</p>
              <div class="edit-tools">
                <button
                  v-for="hint in hints"
                  :key="hint.kind + hint.start"
                  type="button"
                  class="tool-chip"
                  :disabled="busy"
                  @click="draft = maskHint(draft, hint)"
                >
                  {{ hint.kind }} · {{ hint.value }} 가리기
                </button>
              </div>
            </div>

            <label class="consent-check">
              <input type="checkbox" v-model="confirmed" :disabled="busy" />
              <span>개인정보 없이 가상 상황으로 연습해요. 입력한 대화는 DB에 저장되지 않아요.</span>
            </label>

            <div class="action-row">
              <button type="submit" class="btn-grad" :disabled="!canSendCustom">
                <Send :size="15" aria-hidden="true" />
                <span>{{ busy ? '응대 보내는 중…' : '이 말로 응대하기' }}</span>
              </button>
              <button
                v-if="employeeTurnCount > 0"
                type="button"
                class="btn-outline"
                :disabled="busy || evaluating"
                @click="finishAndEvaluate"
              >
                종료하고 피드백 보기
              </button>
            </div>
          </form>
        </section>

        <!-- 종료 후 종합 피드백 -->
        <section v-if="evaluation" class="section-block eval-panel animate-pop-in" aria-label="시뮬레이션 대응 피드백">
          <div class="section-kicker">
            <span>대응 결과 리포트</span>
            <span v-if="oneTurnClear" class="one-turn-pill">완벽한 직접 대응 · 1턴 종결!</span>
          </div>

          <div class="score-hero">
            <div class="grade-circle" :class="`grade-${evaluation.grade.toLowerCase()}`">{{ evaluation.grade }}</div>
            <div class="score-meta">
              <span class="outcome-pill" :class="`tone-${outcomeBadge(evaluation.outcome).tone}`">
                {{ outcomeBadge(evaluation.outcome).label }}
              </span>
              <strong class="score-num tabular-nums">{{ evaluation.score }}점 <small>/ 100</small></strong>
              <p class="eval-summary">{{ evaluation.summary }}</p>
            </div>
          </div>

          <div v-if="evaluation.breakdown" class="breakdown-grid" aria-label="세부 채점 결과">
            <div class="breakdown-item">
              <div class="breakdown-head">
                <span>기준 수호</span>
                <strong class="tabular-nums">{{ evaluation.breakdown.boundary }} / 40</strong>
              </div>
              <div class="breakdown-track"><div class="breakdown-fill" :style="{ width: (evaluation.breakdown.boundary / 40 * 100) + '%' }"></div></div>
            </div>
            <div class="breakdown-item">
              <div class="breakdown-head">
                <span>감정 조절</span>
                <strong class="tabular-nums">{{ evaluation.breakdown.tone }} / 30</strong>
              </div>
              <div class="breakdown-track"><div class="breakdown-fill" :style="{ width: (evaluation.breakdown.tone / 30 * 100) + '%' }"></div></div>
            </div>
            <div class="breakdown-item">
              <div class="breakdown-head">
                <span>대안 · 마무리</span>
                <strong class="tabular-nums">{{ evaluation.breakdown.resolution }} / 30</strong>
              </div>
              <div class="breakdown-track"><div class="breakdown-fill" :style="{ width: (evaluation.breakdown.resolution / 30 * 100) + '%' }"></div></div>
            </div>
          </div>

          <div class="eval-sub">
            <h3>잘한 표현</h3>
            <ul class="good-list">
              <li v-for="(item, idx) in evaluation.goodExpressions" :key="idx">
                <CheckCircle2 :size="15" style="color: var(--accent-coral); flex-shrink: 0; margin-top: 2px" aria-hidden="true" />
                <span>{{ item }}</span>
              </li>
            </ul>
          </div>

          <div class="eval-sub">
            <h3>개선할 표현 &amp; 현장 실전 대안</h3>
            <div v-for="(imp, idx) in evaluation.improvements" :key="idx" class="imp-card">
              <p class="imp-original"><strong>내 표현</strong> · “{{ imp.original }}”</p>
              <p class="imp-issue">{{ imp.issue }}</p>
              <div class="imp-better-head">
                <span>이렇게 바꿔 말해 보세요</span>
                <button type="button" class="copy-pill" @click="copyBetter(idx, imp.betterPhrase)">
                  <Check v-if="copiedIdx === idx" :size="14" aria-hidden="true" />
                  <Copy v-else :size="14" aria-hidden="true" />
                  <span>{{ copiedIdx === idx ? '복사했어요' : '복사' }}</span>
                </button>
              </div>
              <blockquote class="evidence-quote">
                <p>“{{ imp.betterPhrase }}”</p>
              </blockquote>
            </div>
          </div>

          <div class="takeaway-box">
            <strong>이 상황의 핵심 대응 포인트</strong>
            <p>{{ evaluation.keyTakeaway }}</p>
          </div>

          <div class="action-row">
            <button type="button" class="btn-grad" @click="startScenario(activeScenario)">
              <RotateCcw :size="15" aria-hidden="true" />
              <span>같은 시나리오 다시 도전</span>
            </button>
            <button type="button" class="btn-outline" @click="backToLobby">
              다른 시나리오 고르기
            </button>
          </div>

          <p class="sim-disclaimer">{{ evaluation.disclaimer }}</p>
        </section>
      </template>
    </div>
  </div>
</template>

<style scoped>
.sim-root { position: relative; flex: 1; }
.sim-head { margin-bottom: 18px; }
.sim-first { padding-top: 20px; }
.filter-pills { display: flex; flex-wrap: wrap; gap: 8px; }
.sim-pill {
  min-height: 36px; padding: 0 13px; border-radius: 999px;
  border: 1px solid var(--hairline); background: var(--surface-white);
  font-family: inherit; font-size: 13px; font-weight: 700; color: var(--ink-secondary); cursor: pointer;
}
.sim-pill.is-sub { min-height: 32px; font-size: 12px; }
.sim-pill.is-active { background: var(--ink-primary); border-color: var(--ink-primary); color: #FFFFFF; }
.engine-pill {
  padding: 2px 9px; border-radius: 999px; background: var(--surface-subtle);
  color: var(--ink-secondary); font-size: 11px; font-weight: 700;
}
.scenario-grid { display: grid; grid-template-columns: 1fr; gap: 12px; }
@media (min-width: 680px) { .scenario-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
.scenario-card {
  padding: 16px; border-radius: 18px; border: 1px solid var(--hairline); background: var(--surface-white);
  display: flex; flex-direction: column; gap: 8px;
}
.scenario-card.is-safety { border-color: rgba(185, 28, 28, 0.28); }
.sc-badges { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }
.sc-chip { padding: 2px 8px; border-radius: 999px; font-size: 11px; font-weight: 700; }
.sc-chip.is-work { background: var(--surface-subtle); color: var(--ink-primary); }
.sc-chip.is-rule { background: var(--surface-subtle); color: var(--ink-secondary); }
.sc-chip.diff-easy { background: #ECFDF5; color: #047857; }
.sc-chip.diff-normal { background: var(--status-warn-bg); color: var(--status-warn-ink); }
.sc-chip.diff-hard { background: var(--status-danger-bg); color: var(--status-danger-ink); }
.sc-diff-hint { font-size: 11px; font-weight: 600; color: var(--ink-muted); }
.sc-turns { margin-left: auto; font-size: 11px; font-weight: 700; color: var(--ink-muted); }
.sc-persona-row { display: flex; align-items: center; gap: 10px; margin-top: 2px; }
.sc-persona-copy { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.sc-persona-name { font-size: 12px; font-weight: 700; color: var(--accent-coral); }
.sc-title { margin: 0; font-size: 16px; font-weight: 800; color: var(--ink-primary); line-height: 1.38; }
.sc-summary { margin: 0; font-size: 13px; color: var(--ink-secondary); line-height: 1.5; }
.sc-opening {
  margin: 4px 0; padding: 10px 12px; border-radius: 12px; background: var(--surface-subtle);
  font-size: 13px; font-weight: 600; color: var(--ink-primary); line-height: 1.5;
}
.sc-start-btn { margin-top: auto; width: 100%; justify-content: center; }

.play-topbar { display: flex; justify-content: space-between; align-items: center; gap: 8px; margin-bottom: 10px; }
.play-badges { display: flex; gap: 6px; }
.sim-stage-head { display: flex; flex-direction: column; gap: 12px; }
.stage-title-row { display: flex; justify-content: space-between; align-items: flex-start; gap: 10px; }
.stage-title { margin: 0; font-size: 20px; font-weight: 800; color: var(--ink-primary); letter-spacing: -0.025em; }
.stage-goal { margin: 4px 0 0; font-size: 13px; color: var(--ink-secondary); line-height: 1.55; }
.turn-pill {
  padding: 4px 10px; border-radius: 999px; background: var(--surface-subtle);
  font-size: 12px; font-weight: 800; color: var(--ink-primary); white-space: nowrap;
}
.tension-wrap { display: flex; flex-direction: column; gap: 6px; }
.tension-label { display: flex; justify-content: space-between; font-size: 12px; font-weight: 700; color: var(--ink-secondary); }
.tension-label .tone-calm { color: #047857; }
.tension-label .tone-warn { color: var(--status-warn-ink); }
.tension-label .tone-danger { color: var(--status-danger-ink); }
.tension-track { width: 100%; height: 9px; border-radius: 999px; background: var(--surface-subtle); overflow: hidden; }
.tension-fill { height: 100%; border-radius: 999px; transition: width 0.35s ease, background 0.35s ease; }
.tension-fill.tone-calm { background: #10B981; }
.tension-fill.tone-warn { background: var(--accent-coral); }
.tension-fill.tone-danger { background: var(--status-danger-ink); }
.safety-banner {
  margin: 0; padding: 11px 13px; border-radius: 13px; background: var(--status-danger-bg);
  color: var(--status-danger-ink); display: flex; align-items: flex-start; gap: 8px; font-size: 13px; font-weight: 600; line-height: 1.5;
}

.chat-stage { display: flex; flex-direction: column; gap: 14px; }
.chat-turn { display: flex; flex-direction: column; gap: 5px; max-width: 94%; }
.chat-turn.is-cust { align-self: flex-start; flex-direction: row; align-items: flex-start; gap: 10px; }
.chat-turn.is-emp { align-self: flex-end; align-items: flex-end; max-width: 88%; }
.chat-body-col { display: flex; flex-direction: column; gap: 5px; min-width: 0; flex: 1; }
.kakao-avatar {
  width: 44px; height: 44px; border-radius: 16px; flex-shrink: 0;
  background: #FFF7ED; border: 1.5px solid rgba(234, 88, 12, 0.22);
  box-shadow: 0 2px 8px rgba(20, 20, 22, 0.06);
  display: inline-flex; align-items: center; justify-content: center; overflow: hidden;
}
.kakao-avatar.is-sm { width: 38px; height: 38px; border-radius: 14px; }
.kakao-avatar.is-safety {
  background: var(--status-danger-bg); border-color: rgba(185, 28, 28, 0.28);
}
.avatar-safety-icon { color: var(--status-danger-ink); }
.kakao-name { color: var(--ink-primary); font-weight: 800; font-size: 12.5px; }
.chat-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; font-size: 12px; color: var(--ink-muted); }
.mood-tag { padding: 1px 7px; border-radius: 999px; font-size: 11px; font-weight: 700; }
.mood-tag.tone-calm { background: #ECFDF5; color: #047857; }
.mood-tag.tone-warn { background: var(--status-warn-bg); color: var(--status-warn-ink); }
.mood-tag.tone-danger { background: var(--status-danger-bg); color: var(--status-danger-ink); }
.delta-tag { padding: 1px 6px; border-radius: 999px; font-size: 10.5px; font-weight: 800; }
.delta-tag.is-down { background: #ECFDF5; color: #047857; }
.delta-tag.is-up { background: var(--status-danger-bg); color: var(--status-danger-ink); }
.chat-bubble {
  padding: 12px 15px; border-radius: 16px; font-size: 14px; font-weight: 600; line-height: 1.55;
  color: var(--ink-primary); background: var(--surface-subtle); overflow-wrap: anywhere;
}
.chat-bubble.is-kakao-cust {
  border-radius: 4px 16px 16px 16px;
  background: #FFFFFF; border: 1px solid var(--hairline);
  box-shadow: 0 2px 6px rgba(20, 20, 22, 0.04);
}
.chat-bubble.is-typing { color: var(--ink-muted); font-weight: 500; }
.chat-turn.is-emp .chat-bubble {
  border-radius: 16px 4px 16px 16px;
  background: var(--ink-primary); color: #FFFFFF;
}
.turn-coaching {
  margin: 2px 0 0; padding: 7px 11px; border-radius: 11px; background: var(--status-warn-bg);
  color: var(--ink-primary); font-size: 12.5px; line-height: 1.48; display: flex; align-items: flex-start; gap: 6px;
}

.sim-controls { display: flex; flex-direction: column; gap: 16px; }
.quick-list { display: flex; flex-direction: column; gap: 8px; }
.quick-btn {
  padding: 11px 13px; border-radius: 14px; border: 1px solid var(--hairline); background: var(--surface-white);
  display: flex; align-items: flex-start; gap: 9px; text-align: left; font-family: inherit;
  font-size: 13.5px; font-weight: 600; color: var(--ink-primary); line-height: 1.5; cursor: pointer;
}
.quick-btn:hover:not(:disabled) { border-color: var(--ink-primary); background: var(--surface-subtle); }
.quick-btn:disabled { opacity: 0.55; cursor: default; }
.quick-num {
  width: 21px; height: 21px; border-radius: 999px; background: var(--surface-subtle); color: var(--ink-secondary);
  font-size: 11px; font-weight: 800; display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0; margin-top: 1px;
}
.custom-form { display: flex; flex-direction: column; gap: 10px; padding-top: 12px; border-top: 1px solid var(--hairline); }
.input-head { display: flex; justify-content: space-between; align-items: baseline; }
.input-label { font-size: 14px; font-weight: 800; color: var(--ink-primary); }
.char-count { font-size: 12px; font-weight: 700; color: var(--ink-muted); }
.char-count.is-over { color: var(--status-danger-ink); }
.hint-wrap { display: flex; flex-direction: column; gap: 6px; }
.sim-note { margin: 0; font-size: 13px; color: var(--ink-muted); }
.action-row { display: flex; flex-wrap: wrap; gap: 8px; }

.eval-panel { display: flex; flex-direction: column; gap: 16px; }
.one-turn-pill {
  padding: 3px 10px; border-radius: 999px; background: #ECFDF5; color: #047857;
  font-size: 11.5px; font-weight: 800;
}
.score-hero { display: flex; align-items: center; gap: 14px; }
.grade-circle {
  width: 64px; height: 64px; border-radius: 20px; display: flex; align-items: center; justify-content: center;
  font-size: 30px; font-weight: 900; flex-shrink: 0;
}
.grade-s, .grade-a { background: var(--status-warn-bg); color: var(--status-warn-ink); }
.grade-b { background: var(--surface-subtle); color: var(--ink-primary); }
.grade-c { background: var(--status-danger-bg); color: var(--status-danger-ink); }
.grade-d { background: #7F1D1D; color: #FFFFFF; }
.breakdown-grid {
  display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px;
  padding: 12px; border-radius: 14px; background: var(--surface-subtle);
}
.breakdown-item { display: flex; flex-direction: column; gap: 5px; }
.breakdown-head { display: flex; justify-content: space-between; align-items: baseline; gap: 4px; font-size: 11.5px; color: var(--ink-secondary); }
.breakdown-head strong { font-size: 12px; font-weight: 800; color: var(--ink-primary); }
.breakdown-track { width: 100%; height: 6px; border-radius: 999px; background: rgba(20, 20, 22, 0.08); overflow: hidden; }
.breakdown-fill { height: 100%; border-radius: 999px; background: var(--ink-primary); transition: width 0.35s ease; }
.score-meta { display: flex; flex-direction: column; gap: 4px; min-width: 0; }
.outcome-pill { align-self: flex-start; padding: 2px 9px; border-radius: 999px; font-size: 11px; font-weight: 800; }
.outcome-pill.tone-calm { background: #ECFDF5; color: #047857; }
.outcome-pill.tone-warn { background: var(--status-warn-bg); color: var(--status-warn-ink); }
.outcome-pill.tone-danger { background: var(--status-danger-bg); color: var(--status-danger-ink); }
.score-num { font-size: 22px; font-weight: 800; color: var(--ink-primary); }
.score-num small { font-size: 13px; font-weight: 600; color: var(--ink-muted); }
.eval-summary { margin: 0; font-size: 14px; color: var(--ink-secondary); line-height: 1.55; }
.eval-sub { display: flex; flex-direction: column; gap: 10px; padding-top: 14px; border-top: 1px solid var(--hairline); }
.eval-sub h3 { margin: 0; font-size: 15px; font-weight: 800; color: var(--ink-primary); }
.good-list { margin: 0; padding: 0; list-style: none; display: flex; flex-direction: column; gap: 8px; }
.good-list li { display: flex; align-items: flex-start; gap: 8px; font-size: 14px; color: var(--ink-secondary); line-height: 1.55; }
.imp-card {
  padding: 13px 15px; border-radius: 15px; background: var(--surface-subtle);
  display: flex; flex-direction: column; gap: 8px;
}
.imp-original { margin: 0; font-size: 13px; color: var(--ink-primary); line-height: 1.5; }
.imp-issue { margin: 0; font-size: 13px; color: var(--ink-secondary); line-height: 1.5; }
.imp-better-head { display: flex; justify-content: space-between; align-items: center; gap: 8px; font-size: 12px; font-weight: 800; color: var(--status-warn-ink); }
.takeaway-box { padding: 13px 15px; border-radius: 15px; background: var(--status-warn-bg); display: flex; flex-direction: column; gap: 4px; }
.takeaway-box strong { font-size: 13px; font-weight: 800; color: var(--status-warn-ink); }
.takeaway-box p { margin: 0; font-size: 13.5px; color: var(--ink-primary); line-height: 1.55; }
.sim-disclaimer { margin: 6px 0 0; font-size: 12px; line-height: 1.5; color: var(--ink-muted); }
</style>
