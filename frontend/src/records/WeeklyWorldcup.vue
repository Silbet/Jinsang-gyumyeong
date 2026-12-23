<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { BarChart3, Calendar, Crown, Play, RotateCcw, Swords, Trophy } from 'lucide-vue-next'
import {
  completeWorldcup, createTournament, currentPair, fetchWorldcup,
  pickMatchWinner, roundLabel, worldcupApi, worldcupMessage,
} from './worldcup.js'

const props = defineProps({ memberId: { type: Number, required: true } })
const emit = defineEmits(['expired'])

const abort = new AbortController()
const api = worldcupApi(props.memberId, abort.signal)

const loading = ref(true)
const saving = ref(false)
const error = ref('')
const season = ref(null)
const selectedWeek = ref('')
const mode = ref('intro') // 'intro' | 'playing' | 'result'
const tournament = ref(null)
const practiceMode = ref(false)
const practiceResult = ref(null)
const showAllRanks = ref(false)
let loadGen = 0

const pair = computed(() => currentPair(tournament.value))
const contendersByCode = computed(() => {
  const map = new Map()
  for (const c of season.value?.contenders ?? []) map.set(c.code, c)
  return map
})
const activeWinner = computed(() => {
  if (practiceResult.value) return contendersByCode.value.get(practiceResult.value.winnerCode) ?? null
  if (season.value?.myResult) return contendersByCode.value.get(season.value.myResult.winnerCode) ?? null
  return null
})
const activeRunnerUp = computed(() => {
  if (practiceResult.value) return contendersByCode.value.get(practiceResult.value.runnerUpCode) ?? null
  if (season.value?.myResult) return contendersByCode.value.get(season.value.myResult.runnerUpCode) ?? null
  return null
})
const matchProgressPercent = computed(() => {
  if (!tournament.value) return 0
  return Math.round((tournament.value.matches.length / 15) * 100)
})
const visibleRanking = computed(() => {
  const all = season.value?.stats?.ranking ?? []
  return showAllRanks.value ? all : all.slice(0, 8)
})

async function load(week = '') {
  const gen = ++loadGen
  loading.value = true
  error.value = ''
  practiceResult.value = null
  showAllRanks.value = false
  try {
    const data = await fetchWorldcup(api, week)
    if (gen !== loadGen || abort.signal.aborted) return
    season.value = data
    selectedWeek.value = data.seasonWeek
    tournament.value = null
    practiceMode.value = false
    mode.value = data.myResult ? 'result' : 'intro'
  } catch (err) {
    if (gen !== loadGen || abort.signal.aborted) return
    if (err?.status === 401) return emit('expired')
    error.value = worldcupMessage(err)
  } finally {
    if (gen === loadGen) loading.value = false
  }
}

function startTournament(asPractice = false) {
  if (!season.value) return
  error.value = ''
  practiceMode.value = asPractice || Boolean(season.value.myResult)
  practiceResult.value = null
  tournament.value = createTournament(season.value.contenders)
  mode.value = 'playing'
}

async function choose(side) {
  if (!tournament.value || saving.value) return
  const next = pickMatchWinner(tournament.value, side)
  tournament.value = next
  if (!next.winner) return

  if (practiceMode.value) {
    practiceResult.value = { winnerCode: next.winner.code, runnerUpCode: next.runnerUp.code }
    mode.value = 'result'
    return
  }

  saving.value = true
  error.value = ''
  try {
    const updated = await completeWorldcup(api, {
      seasonWeek: season.value.seasonWeek,
      seasonCode: season.value.seasonCode,
      winnerCode: next.winner.code,
      runnerUpCode: next.runnerUp.code,
      matches: next.matches,
    })
    if (abort.signal.aborted) return
    season.value = updated
    mode.value = 'result'
  } catch (err) {
    if (abort.signal.aborted) return
    if (err?.status === 401) return emit('expired')
    error.value = worldcupMessage(err)
    practiceResult.value = { winnerCode: next.winner.code, runnerUpCode: next.runnerUp.code }
    mode.value = 'result'
  } finally {
    saving.value = false
  }
}

onMounted(() => load(''))
onBeforeUnmount(() => abort.abort())
</script>

<template>
  <div class="wc-root">
    <div class="aura-backdrop" aria-hidden="true"></div>
    <div class="page-wrap animate-pop-in">
      <header class="wc-head">
        <span class="eyebrow-label">
          <Trophy :size="14" style="color: var(--accent-coral)" aria-hidden="true" />
          주간 진상 월드컵 · 16강 토너먼트
        </span>
        <h1 class="page-title">둘 중 어떤 상황이<br />대응하기 더 힘드세요?</h1>
        <p class="page-desc">
          매주 월~일 새로운 직종 시즌으로 열리는 16강 월드컵이에요. 15번의 1:1 선택을 마치면 이번 주 전체 이용자들의 최강 진상 랭킹이 공개돼요.
        </p>
      </header>

      <!-- 주간 시즌 선택 바 -->
      <div v-if="season?.availableWeeks?.length" class="week-strip" role="group" aria-label="주간 시즌 선택">
        <button
          v-for="wk in season.availableWeeks"
          :key="wk.seasonWeek"
          type="button"
          class="week-pill"
          :class="{ 'is-active': wk.seasonWeek === season.seasonWeek }"
          :aria-pressed="wk.seasonWeek === season.seasonWeek"
          :disabled="loading || saving"
          @click="load(wk.seasonWeek)"
        >
          {{ wk.label }}
        </button>
      </div>

      <p v-if="loading && !season" class="page-desc" role="status">주간 진상 월드컵을 불러오고 있어요.</p>

      <div v-else-if="error && !season" class="rec-alert" role="alert">
        <span>{{ error }}</span>
        <button type="button" class="btn-text" @click="load(selectedWeek)">다시 불러오기</button>
      </div>

      <template v-else-if="season">
        <p v-if="error" class="rec-alert" role="alert">{{ error }}</p>

        <!-- 1. 시작 로비 -->
        <section v-if="mode === 'intro'" class="section-block wc-first">
          <div class="season-banner">
            <div class="season-meta-row">
              <span class="season-chip is-work">{{ season.workplaceLabel }}</span>
              <span class="season-chip tabular-nums">
                <Calendar :size="12" aria-hidden="true" />
                {{ season.weekLabel }} · {{ season.weekRangeLabel }}
              </span>
            </div>
            <h2 class="season-title">{{ season.title }}</h2>
            <p class="season-desc">{{ season.description }}</p>

            <div class="season-stats-inline tabular-nums">
              <span>16강 · 총 15경기</span>
              <span>이번 주 참여 {{ season.stats.totalParticipants }}명</span>
            </div>

            <div class="intro-actions">
              <button type="button" class="btn-grad" @click="startTournament(false)">
                <Play :size="16" aria-hidden="true" />
                <span>16강 월드컵 시작하기</span>
              </button>
              <button
                v-if="season.stats.totalParticipants > 0"
                type="button"
                class="btn-outline"
                @click="mode = 'result'"
              >
                <BarChart3 :size="15" aria-hidden="true" />
                <span>이번 주 통계 먼저 보기</span>
              </button>
            </div>
          </div>
        </section>

        <!-- 2. 16강 -> 결승 대결 화면 -->
        <section v-else-if="mode === 'playing' && tournament" class="section-block wc-first">
          <div class="round-head">
            <div class="round-title-group">
              <span class="round-badge">{{ roundLabel(tournament.roundSize) }}</span>
              <strong class="round-count tabular-nums">
                {{ tournament.matchIndex + 1 }} / {{ tournament.roundSize / 2 }}경기
              </strong>
              <span v-if="practiceMode" class="practice-tag">연습 모드</span>
            </div>
            <button type="button" class="btn-text" :disabled="saving" @click="mode = season.myResult ? 'result' : 'intro'">
              그만하기
            </button>
          </div>

          <div class="wc-progress-track" aria-hidden="true">
            <div class="wc-progress-fill" :style="{ width: matchProgressPercent + '%' }"></div>
          </div>

          <p v-if="saving" class="page-desc" role="status">이번 주 우승 결과를 집계하고 있어요…</p>

          <div v-else-if="pair" class="vs-arena">
            <button
              type="button"
              class="vs-card"
              :disabled="saving"
              @click="choose('left')"
            >
              <div class="vs-card-top">
                <span class="vs-type">{{ pair.left.behaviorType }}</span>
                <span class="vs-rule tabular-nums">{{ pair.left.ruleId }}</span>
              </div>
              <strong class="vs-title">{{ pair.left.title }}</strong>
              <blockquote class="vs-quote">“{{ pair.left.quote }}”</blockquote>
              <span class="vs-context">{{ pair.left.context }}</span>
              <span class="vs-cta">이 상황이 더 힘들어요</span>
            </button>

            <div class="vs-divider" aria-hidden="true">
              <Swords :size="16" />
              <span>VS</span>
            </div>

            <button
              type="button"
              class="vs-card"
              :disabled="saving"
              @click="choose('right')"
            >
              <div class="vs-card-top">
                <span class="vs-type">{{ pair.right.behaviorType }}</span>
                <span class="vs-rule tabular-nums">{{ pair.right.ruleId }}</span>
              </div>
              <strong class="vs-title">{{ pair.right.title }}</strong>
              <blockquote class="vs-quote">“{{ pair.right.quote }}”</blockquote>
              <span class="vs-context">{{ pair.right.context }}</span>
              <span class="vs-cta">이 상황이 더 힘들어요</span>
            </button>
          </div>
        </section>

        <!-- 3. 우승 결과 & 전체 이용자 주간 통계 -->
        <template v-else-if="mode === 'result'">
          <section v-if="activeWinner" class="section-block wc-first champion-wrap animate-pop-in">
            <div class="section-kicker">
              <span>
                <Crown :size="14" style="display: inline; vertical-align: -2px; color: var(--accent-coral)" aria-hidden="true" />
                {{ practiceResult ? '방금 연습에서 뽑은 1위' : '내가 뽑은 이번 주 최강 진상 1위' }}
              </span>
              <span class="tabular-nums">{{ season.weekLabel }} · {{ season.workplaceLabel }}</span>
            </div>

            <div class="champion-card">
              <div class="vs-card-top">
                <span class="vs-type">{{ activeWinner.behaviorType }}</span>
                <span class="vs-rule tabular-nums">규칙 {{ activeWinner.ruleId }}</span>
              </div>
              <h2 class="champion-title">{{ activeWinner.title }}</h2>
              <blockquote class="evidence-quote">
                <p>“{{ activeWinner.quote }}”</p>
              </blockquote>
              <p class="champion-tip"><strong>현장 대응 팁</strong> · {{ activeWinner.quickTip }}</p>
              <p v-if="activeRunnerUp" class="runner-up">
                <strong>결승 준우승(2위)</strong> · {{ activeRunnerUp.title }}
              </p>
            </div>

            <div class="result-actions">
              <button type="button" class="btn-outline" @click="startTournament(true)">
                <RotateCcw :size="14" aria-hidden="true" />
                <span>{{ season.myResult ? '연습 모드로 다시 해보기' : '직접 16강 참여하기' }}</span>
              </button>
            </div>
          </section>

          <section v-else class="section-block wc-first">
            <div class="result-actions">
              <button type="button" class="btn-grad" @click="startTournament(false)">
                <Play :size="15" aria-hidden="true" />
                <span>내 최강 진상 1위 뽑기 (16강)</span>
              </button>
            </div>
          </section>

          <!-- 전체 이용자 주간 랭킹 -->
          <section class="section-block ranking-wrap" aria-label="주간 전체 이용자 선택 통계">
            <div class="section-kicker">
              <span>{{ season.weekLabel }} {{ season.workplaceLabel }} 전체 랭킹</span>
              <span class="tabular-nums">총 {{ season.stats.totalParticipants }}명 참여</span>
            </div>

            <p v-if="season.stats.totalParticipants === 0" class="page-desc" style="padding: 16px 0">
              아직 이번 주 통계가 없어요. 첫 번째 참여자가 되어 보세요!
            </p>

            <div v-else class="rank-list">
              <div
                v-for="(row, idx) in visibleRanking"
                :key="row.code"
                class="rank-row"
                :class="{ 'is-mine': season.myResult?.winnerCode === row.code }"
              >
                <div class="rank-top">
                  <div class="rank-left">
                    <span class="rank-num tabular-nums" :class="{ 'is-top3': idx < 3 }">{{ idx + 1 }}</span>
                    <div class="rank-text">
                      <strong>
                        {{ row.title }}
                        <em v-if="season.myResult?.winnerCode === row.code" class="mine-tag">내 1위</em>
                      </strong>
                      <span class="rank-sub">{{ row.behaviorType }} · 규칙 {{ row.ruleId }}</span>
                    </div>
                  </div>
                  <div class="rank-metrics tabular-nums">
                    <strong>우승 {{ row.championPercent }}%</strong>
                    <span>승률 {{ row.winRatePercent }}% ({{ row.championCount }}표)</span>
                  </div>
                </div>
                <div class="rank-track" aria-hidden="true">
                  <div class="rank-fill" :style="{ width: row.championPercent + '%' }"></div>
                </div>
              </div>
            </div>

            <button
              v-if="season.stats.ranking.length > 8"
              type="button"
              class="btn-text"
              style="align-self: center; margin-top: 6px"
              @click="showAllRanks = !showAllRanks"
            >
              {{ showAllRanks ? '상위 8개만 보기' : '전체 16개 순위 보기' }}
            </button>
          </section>
        </template>

        <p class="wc-disclaimer">{{ season.disclaimer }}</p>
      </template>
    </div>
  </div>
</template>

<style scoped>
.wc-root { position: relative; flex: 1; }
.wc-head { margin-bottom: 14px; }
.wc-first { padding-top: 20px; }
.week-strip { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 14px; }
.week-pill {
  min-height: 34px; padding: 0 12px; border-radius: 999px;
  border: 1px solid var(--hairline); background: var(--surface-white);
  font-family: inherit; font-size: 12.5px; font-weight: 700; color: var(--ink-secondary); cursor: pointer;
}
.week-pill.is-active { background: var(--ink-primary); border-color: var(--ink-primary); color: #FFFFFF; }

.season-banner { display: flex; flex-direction: column; gap: 10px; }
.season-meta-row { display: flex; flex-wrap: wrap; gap: 6px; }
.season-chip {
  display: inline-flex; align-items: center; gap: 5px; padding: 3px 10px; border-radius: 999px;
  background: var(--surface-subtle); font-size: 12px; font-weight: 700; color: var(--ink-secondary);
}
.season-chip.is-work { background: var(--status-warn-bg); color: var(--status-warn-ink); }
.season-title { margin: 2px 0 0; font-size: 22px; font-weight: 800; letter-spacing: -0.03em; color: var(--ink-primary); }
.season-desc { margin: 0; font-size: 14px; color: var(--ink-secondary); line-height: 1.58; }
.season-stats-inline { display: flex; gap: 14px; font-size: 13px; font-weight: 700; color: var(--ink-muted); }
.intro-actions { display: flex; flex-wrap: wrap; gap: 10px; margin-top: 6px; }

.round-head { display: flex; justify-content: space-between; align-items: center; gap: 10px; margin-bottom: 10px; }
.round-title-group { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.round-badge {
  padding: 4px 12px; border-radius: 999px; background: var(--ink-primary); color: #FFFFFF;
  font-size: 13px; font-weight: 800;
}
.round-count { font-size: 15px; font-weight: 800; color: var(--ink-primary); }
.practice-tag {
  padding: 2px 8px; border-radius: 999px; background: var(--surface-subtle);
  font-size: 11px; font-weight: 700; color: var(--ink-muted);
}
.wc-progress-track { width: 100%; height: 8px; border-radius: 999px; background: var(--surface-subtle); overflow: hidden; margin-bottom: 18px; }
.wc-progress-fill { height: 100%; border-radius: 999px; background: var(--accent-gradient); transition: width 0.25s ease; }

.vs-arena { display: grid; grid-template-columns: 1fr; gap: 12px; align-items: stretch; }
@media (min-width: 640px) {
  .vs-arena { grid-template-columns: 1fr auto 1fr; gap: 14px; }
}
.vs-card {
  padding: 18px; border-radius: 20px; border: 1.5px solid var(--hairline); background: var(--surface-white);
  display: flex; flex-direction: column; gap: 10px; text-align: left; font-family: inherit; cursor: pointer;
  transition: border-color 0.15s ease, transform 0.15s ease, background 0.15s ease;
}
.vs-card:hover:not(:disabled) { border-color: var(--accent-coral); background: #FFFBF9; transform: translateY(-2px); }
.vs-card:disabled { opacity: 0.55; cursor: default; }
.vs-card-top { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }
.vs-type { padding: 2px 8px; border-radius: 999px; background: var(--status-warn-bg); color: var(--status-warn-ink); font-size: 11px; font-weight: 800; }
.vs-rule { padding: 2px 7px; border-radius: 999px; background: var(--surface-subtle); color: var(--ink-secondary); font-size: 11px; font-weight: 700; }
.vs-title { font-size: 17px; font-weight: 800; color: var(--ink-primary); line-height: 1.38; letter-spacing: -0.02em; }
.vs-quote {
  margin: 0; padding: 11px 13px; border-radius: 13px; background: var(--surface-subtle);
  font-size: 13.5px; font-weight: 600; color: var(--ink-primary); line-height: 1.55; overflow-wrap: anywhere;
}
.vs-context { font-size: 12.5px; color: var(--ink-muted); line-height: 1.45; }
.vs-cta {
  margin-top: auto; padding-top: 8px; border-top: 1px solid var(--hairline);
  font-size: 13px; font-weight: 800; color: var(--accent-coral);
}
.vs-divider {
  display: flex; align-items: center; justify-content: center; gap: 5px;
  font-size: 13px; font-weight: 900; color: var(--ink-muted); padding: 2px 0;
}
@media (min-width: 640px) { .vs-divider { flex-direction: column; padding: 0 2px; } }

.champion-wrap { display: flex; flex-direction: column; gap: 12px; }
.champion-card {
  padding: 18px; border-radius: 20px; background: var(--status-warn-bg);
  display: flex; flex-direction: column; gap: 10px;
}
.champion-title { margin: 0; font-size: 20px; font-weight: 800; color: var(--ink-primary); letter-spacing: -0.025em; }
.champion-tip { margin: 0; font-size: 13.5px; color: var(--ink-primary); line-height: 1.55; }
.runner-up { margin: 0; font-size: 13px; color: var(--ink-secondary); }
.result-actions { display: flex; flex-wrap: wrap; gap: 8px; }

.ranking-wrap { display: flex; flex-direction: column; gap: 12px; }
.rank-list { display: flex; flex-direction: column; gap: 10px; }
.rank-row {
  padding: 12px 14px; border-radius: 14px; border: 1px solid var(--hairline); background: var(--surface-white);
  display: flex; flex-direction: column; gap: 8px;
}
.rank-row.is-mine { border-color: var(--accent-coral); background: #FFFBF9; }
.rank-top { display: flex; justify-content: space-between; align-items: flex-start; gap: 10px; }
.rank-left { display: flex; align-items: flex-start; gap: 10px; min-width: 0; }
.rank-num {
  width: 24px; height: 24px; border-radius: 8px; background: var(--surface-subtle); color: var(--ink-secondary);
  font-size: 12px; font-weight: 900; display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0; margin-top: 1px;
}
.rank-num.is-top3 { background: var(--ink-primary); color: #FFFFFF; }
.rank-text { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.rank-text strong { font-size: 14px; font-weight: 800; color: var(--ink-primary); line-height: 1.38; }
.rank-sub { font-size: 12px; color: var(--ink-muted); }
.mine-tag {
  display: inline-block; margin-left: 6px; padding: 1px 6px; border-radius: 999px;
  background: var(--accent-coral); color: #FFFFFF; font-style: normal; font-size: 10.5px; font-weight: 800;
}
.rank-metrics { text-align: right; flex-shrink: 0; display: flex; flex-direction: column; gap: 2px; }
.rank-metrics strong { font-size: 13.5px; font-weight: 800; color: var(--ink-primary); }
.rank-metrics span { font-size: 11.5px; color: var(--ink-muted); }
.rank-track { width: 100%; height: 6px; border-radius: 999px; background: var(--surface-subtle); overflow: hidden; }
.rank-fill { height: 100%; border-radius: 999px; background: var(--accent-gradient); }
.wc-disclaimer { margin: 12px 0 0; font-size: 12px; line-height: 1.5; color: var(--ink-muted); }
</style>
