<script setup>
import { computed, reactive, ref } from 'vue'
import { Check, ChevronDown, ChevronUp, Copy, Play, ShieldAlert, Sparkles } from 'lucide-vue-next'
import { nicknames, safetyFirst } from './nicknames.js'
import firstSheet from './art/o.webp'
import secondSheet from './art/n.webp'
import { levels, verdicts } from './api.js'
import { clock } from './capture.js'
import { copyExample, isPlayableTurn, resolveFindingEvidence, splitQuote } from './evidence.js'

const props = defineProps({
  detail: { type: Object, required: true },
  busy: Boolean,
  playbackError: { type: String, default: '' },
  section: { type: String, default: 'all' },
})
const emit = defineEmits(['supplement', 'listen'])

const safety = computed(() => safetyFirst(props.detail.result))
const badges = computed(() => nicknames(props.detail))
const copied = ref(false)
const copyError = ref('')
const expandedFlows = reactive(new Set())
const expandedNormals = reactive(new Set())

const showHero = computed(() => props.section === 'all' || props.section === 'hero')
const showBody = computed(() => props.section === 'all' || props.section === 'body')

const heroBadge = computed(() => {
  if (safety.value || !badges.value.size) return null
  const [index, badge] = badges.value.entries().next().value
  const finding = props.detail.result?.findings?.[index]
  return { ...badge, roleLabel: finding?.role === 'EMPLOYEE' ? '직원' : '고객' }
})

const turns = computed(() => props.detail.transcript?.turns ?? [])

const levelOrder = { SEVERE: 0, CAUTION: 1, MILD: 2, NONE: 3 }

const indexedFindings = computed(() =>
  (props.detail.result?.findings ?? []).map((finding, index) => ({
    finding,
    index,
    evidence: resolveFindingEvidence(finding, turns.value),
  })),
)

const problemFindings = computed(() =>
  indexedFindings.value
    .filter(item => item.finding.level && item.finding.level !== 'NONE')
    .sort((a, b) => (levelOrder[a.finding.level] ?? 9) - (levelOrder[b.finding.level] ?? 9)),
)

const normalFindings = computed(() =>
  indexedFindings.value.filter(item => !item.finding.level || item.finding.level === 'NONE'),
)

function speakerLabel(turn) {
  return turn?.speaker === props.detail.transcript?.employeeSpeaker ? '직원' : '고객'
}

function originLabel(origin) {
  if (origin === 'MANUAL') return '직접 추가한 발언'
  if (origin === 'CORRECTED') return '수정한 발언'
  return ''
}

function flowKindLabel(kind, hasExplicitPrimary) {
  if (kind === 'primary') return hasExplicitPrimary ? '핵심' : '대표'
  if (kind === 'context') return '상대 맥락'
  return '관련 발언'
}

function toggleSet(set, key) {
  if (set.has(key)) set.delete(key)
  else set.add(key)
}

async function copyAdvice(text) {
  copyError.value = ''
  const ok = await copyExample(text, navigator.clipboard)
  copied.value = ok
  if (ok) {
    setTimeout(() => { copied.value = false }, 1600)
  } else {
    copyError.value = '복사할 수 없어요. 예시 문장을 직접 선택해 주세요.'
  }
}
</script>

<template>
  <!-- 완료 결과 -->
  <div v-if="detail.result" class="outcome animate-pop-in" :class="{ 'safety-mode': safety }">
    <div v-if="showHero" class="result-hero-block">
      <span class="eyebrow-label">
        <ShieldAlert v-if="safety" :size="15" style="color: var(--status-danger-ink)" aria-hidden="true" />
        <Sparkles v-else :size="15" style="color: var(--accent-coral)" aria-hidden="true" />
        {{ safety ? '안전 우선 안내' : '분석 완료' }}
      </span>

      <h1 v-if="safety" class="hero-verdict">
        {{ verdicts[detail.result.verdict] || '안전 대응이 먼저 필요해요' }}
      </h1>
      <h1 v-else-if="heroBadge" class="hero-verdict">
        {{ heroBadge.roleLabel }} 쪽에<br />
        <span class="text-accent-gradient">{{ heroBadge.name }}</span><br />
        패턴이 보였어요
      </h1>
      <h1 v-else class="hero-verdict">
        {{ verdicts[detail.result.verdict] || '방금 대화, 이렇게 살펴봤어요' }}
      </h1>

      <p v-if="safety" class="safety-line" role="alert">
        안전이 먼저예요. 위험하다면 대화를 멈추고 주변에 도움을 요청하세요.
      </p>

      <div class="verdict-meta-line" aria-label="양측 평가 등급">
        <span
          v-for="side in ['customer', 'employee']"
          :key="side"
          class="verdict-meta-item"
          :class="detail.result[side + 'Level']"
        >
          <span class="level-dot" :class="detail.result[side + 'Level']" aria-hidden="true"></span>
          <strong>
            {{ side === 'employee' ? '직원' : '고객' }}{{ (detail.transcript?.userSpeaker === detail.transcript?.employeeSpeaker) === (side === 'employee') ? '(나)' : '' }}
          </strong>
          <span class="level-text">{{ levels[detail.result[side + 'Level']] }}</span>
        </span>
      </div>

      <p v-if="detail.result.summary" class="summary-lead">{{ detail.result.summary }}</p>
      <p v-if="detail.result.empathy" class="empathy-copy">{{ detail.result.empathy }}</p>
    </div>

    <template v-if="showBody">
      <!-- 핵심 판단 근거 (문제 항목) -->
      <div v-if="problemFindings.length" class="section-block first-body-section">
        <div class="section-heading-row">
          <h2 class="section-heading">판단 근거</h2>
          <span class="section-meta">{{ problemFindings.length }}건</span>
        </div>

        <div v-for="entry in problemFindings" :key="entry.index" class="finding-item finding">
          <div class="finding-header">
            <div class="finding-tags">
              <span class="speaker-tag">{{ entry.finding.role === 'EMPLOYEE' ? '직원' : '고객' }}</span>
              <span v-if="levels[entry.finding.level]" class="level-badge" :class="entry.finding.level">
                {{ levels[entry.finding.level] }}
              </span>
            </div>
            <h3 class="finding-type-title">
              {{ entry.finding.type || (entry.finding.level === 'MILD' ? '경미한 표현' : '판단 항목') }}
            </h3>
          </div>

          <div v-if="!safety && badges.has(entry.index)" class="nickname-inline">
            <svg
              :viewBox="badges.get(entry.index).box"
              width="52"
              height="52"
              aria-hidden="true"
              preserveAspectRatio="xMidYMid meet"
              overflow="hidden"
              class="nickname-art"
            >
              <image v-if="badges.get(entry.index).sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
              <image v-else :href="secondSheet" width="1402" height="1122" />
            </svg>
            <div>
              <strong class="nickname-name">{{ badges.get(entry.index).name }}</strong>
              <span class="nickname-example">{{ badges.get(entry.index).example }}</span>
            </div>
          </div>

          <p class="finding-reason">{{ entry.finding.reason }}</p>

          <blockquote
            v-if="entry.evidence.lead?.turn"
            class="evidence-quote"
            :class="entry.finding.level"
          >
            <p>
              “<template v-if="splitQuote(entry.evidence.lead.turn.redactedText, entry.evidence.lead.quote).match">{{ splitQuote(entry.evidence.lead.turn.redactedText, entry.evidence.lead.quote).before }}<mark class="quote-mark">{{ splitQuote(entry.evidence.lead.turn.redactedText, entry.evidence.lead.quote).match }}</mark>{{ splitQuote(entry.evidence.lead.turn.redactedText, entry.evidence.lead.quote).after }}</template><template v-else>{{ entry.evidence.lead.turn.redactedText }}</template>”
            </p>
            <small v-if="originLabel(entry.evidence.lead.turn.origin)">
              {{ originLabel(entry.evidence.lead.turn.origin) }}
            </small>
          </blockquote>

          <div
            v-if="isPlayableTurn(entry.evidence.lead?.turn, detail.hasAudio) || entry.evidence.extraCount > 0"
            class="inline-action-row"
          >
            <button
              v-if="isPlayableTurn(entry.evidence.lead?.turn, detail.hasAudio)"
              type="button"
              class="inline-action-btn"
              @click="emit('listen', entry.evidence.lead.turn.startMs, entry.evidence.lead.turn.endMs)"
            >
              <Play :size="13" aria-hidden="true" />
              <span class="tabular-nums">{{ clock(entry.evidence.lead.turn.startMs) }} 이 발언 듣기</span>
            </button>

            <button
              v-if="entry.evidence.extraCount > 0"
              type="button"
              class="inline-action-btn"
              :aria-expanded="expandedFlows.has(entry.index)"
              @click="toggleSet(expandedFlows, entry.index)"
            >
              <ChevronUp v-if="expandedFlows.has(entry.index)" :size="14" aria-hidden="true" />
              <ChevronDown v-else :size="14" aria-hidden="true" />
              <span>
                {{ expandedFlows.has(entry.index) ? '앞뒤 흐름 접기' : `앞뒤 흐름 보기 · ${entry.evidence.flow.length}개 발언` }}
              </span>
            </button>
          </div>

          <div v-if="expandedFlows.has(entry.index)" class="flow-timeline">
            <div
              v-for="item in entry.evidence.flow"
              :key="item.turn.turnId"
              class="flow-row"
              :class="'is-' + item.kind"
            >
              <div class="flow-row-head">
                <strong>{{ speakerLabel(item.turn) }}</strong>
                <span class="flow-kind" :class="'is-' + item.kind">
                  {{ flowKindLabel(item.kind, entry.evidence.hasExplicitPrimary) }}
                </span>
                <span v-if="originLabel(item.turn.origin)" class="flow-origin">
                  · {{ originLabel(item.turn.origin) }}
                </span>
                <button
                  v-if="isPlayableTurn(item.turn, detail.hasAudio)"
                  type="button"
                  class="mini-play-btn tabular-nums"
                  @click="emit('listen', item.turn.startMs, item.turn.endMs)"
                >
                  <Play :size="11" aria-hidden="true" />
                  <span>{{ clock(item.turn.startMs) }}</span>
                </button>
              </div>
              <p class="flow-text">
                <template v-if="splitQuote(item.turn.redactedText, item.quote).match">{{ splitQuote(item.turn.redactedText, item.quote).before }}<mark class="quote-mark">{{ splitQuote(item.turn.redactedText, item.quote).match }}</mark>{{ splitQuote(item.turn.redactedText, item.quote).after }}</template><template v-else>{{ item.turn.redactedText }}</template>
              </p>
            </div>
          </div>

          <p v-if="entry.finding.impact" class="finding-sub">{{ entry.finding.impact }}</p>
          <p v-if="entry.finding.alternative" class="finding-alt">다르게 표현하면 “{{ entry.finding.alternative }}”</p>
        </div>
      </div>

      <!-- 정상 응대 요약 (접힘 기본) -->
      <div v-if="normalFindings.length" class="section-block" :class="{ 'first-body-section': !problemFindings.length }">
        <div class="section-heading-row">
          <h2 class="section-heading">정상 범위 확인</h2>
        </div>

        <div v-for="entry in normalFindings" :key="entry.index" class="normal-item finding">
          <div class="finding-tags" style="margin-bottom: 6px">
            <span class="speaker-tag">{{ entry.finding.role === 'EMPLOYEE' ? '직원' : '고객' }}</span>
            <span class="level-badge NONE">없음</span>
          </div>
          <p class="normal-reason">{{ entry.finding.reason }}</p>

          <button
            v-if="entry.evidence.flow.length"
            type="button"
            class="inline-action-btn"
            :aria-expanded="expandedNormals.has(entry.index)"
            @click="toggleSet(expandedNormals, entry.index)"
          >
            <ChevronUp v-if="expandedNormals.has(entry.index)" :size="14" aria-hidden="true" />
            <ChevronDown v-else :size="14" aria-hidden="true" />
            <span>
              {{ expandedNormals.has(entry.index) ? '참고 발언 접기' : `참고 발언 보기 · ${entry.evidence.flow.length}개` }}
            </span>
          </button>

          <div v-if="expandedNormals.has(entry.index)" class="flow-timeline is-normal">
            <div v-for="item in entry.evidence.flow" :key="item.turn.turnId" class="flow-row is-context">
              <div class="flow-row-head">
                <strong>{{ speakerLabel(item.turn) }}</strong>
                <span v-if="originLabel(item.turn.origin)" class="flow-origin">
                  · {{ originLabel(item.turn.origin) }}
                </span>
                <button
                  v-if="isPlayableTurn(item.turn, detail.hasAudio)"
                  type="button"
                  class="mini-play-btn tabular-nums"
                  @click="emit('listen', item.turn.startMs, item.turn.endMs)"
                >
                  <Play :size="11" aria-hidden="true" />
                  <span>{{ clock(item.turn.startMs) }}</span>
                </button>
              </div>
              <p class="flow-text">{{ item.turn.redactedText }}</p>
            </div>
          </div>
        </div>
      </div>

      <p v-if="playbackError" class="rec-alert" role="alert" style="margin-top: 12px">{{ playbackError }}</p>

      <!-- 대응 조언 & 예시 문구 (복사 버튼 1개로 통합) -->
      <div v-if="detail.result.response" class="section-block">
        <div class="section-heading-row">
          <h2 class="section-heading">{{ safety ? '안전을 위한 대응 안내' : '다음에는 이렇게 말해 보세요' }}</h2>
        </div>
        <p v-if="detail.result.response.advice" class="empathy-copy" style="margin-bottom: 14px">
          {{ detail.result.response.advice }}
        </p>
        <div v-if="detail.result.response.example" class="advice-surface">
          <blockquote>“{{ detail.result.response.example }}”</blockquote>
          <button type="button" class="copy-action" @click="copyAdvice(detail.result.response.example)">
            <Check v-if="copied" :size="14" aria-hidden="true" />
            <Copy v-else :size="14" aria-hidden="true" />
            <span>{{ copied ? '복사했어요' : '문구 복사하기' }}</span>
          </button>
          <p v-if="copyError" class="copy-error" role="status">{{ copyError }}</p>
        </div>
      </div>

      <p class="disclaimer-line">
        검토한 대화에 바탕을 둔 AI의 해석이에요. 실제 상황이나 법적 판단을 대신하지 않아요.
        <template v-if="detail.hasAudio"> 원음에는 가린 내용도 들릴 수 있으며, 발언 단위로 재생돼요.</template>
      </p>
    </template>
  </div>

  <!-- 판단 유보 -->
  <div v-else-if="detail.status === 'NEEDS_INFO' && showHero" class="outcome animate-pop-in">
    <div class="result-hero-block">
      <span class="eyebrow-label"><span class="brand-dot"></span> 판단 유보</span>
      <h1 class="hero-verdict">앞뒤 맥락이 조금 부족해<br />결론을 아껴뒀어요</h1>
      <p class="empathy-copy">{{ detail.missing?.reason || '대화의 맥락을 조금 더 확인해야 정확히 살펴볼 수 있어요.' }}</p>
    </div>

    <div v-if="detail.missing?.questions?.length" class="section-block">
      <div class="section-heading-row"><h2 class="section-heading">이런 내용을 보태주시면 좋아요</h2></div>
      <div v-for="q in detail.missing.questions" :key="q" class="evidence-quote">
        <p>{{ q }}</p>
      </div>
    </div>

    <div class="section-block">
      <button
        v-if="(detail.supplementRemaining ?? 0) > 0 && detail.transcript"
        type="button"
        class="btn-grad"
        :disabled="busy"
        @click="emit('supplement')"
      >
        대본·상황 보완하고 다시 분석하기 (남은 횟수 {{ detail.supplementRemaining }}/2)
      </button>
      <p v-else class="disclaimer-line" style="text-align: left">
        보완 횟수(2회)를 모두 사용해 판단을 유보한 상태로 마쳤어요. 추가 확인 없이는 어느 쪽의 문제 여부도 단정하지 않아요.
      </p>
    </div>
  </div>
</template>

<style scoped>
.result-hero-block { padding-bottom: 20px; }
.hero-verdict {
  margin: 0;
  font-size: clamp(28px, 6vw, 34px);
  font-weight: 800;
  letter-spacing: -0.035em;
  line-height: 1.24;
  color: var(--ink-primary);
}
.safety-mode .hero-verdict { color: var(--status-danger-ink); }
.safety-line {
  margin: 14px 0 0;
  padding: 6px 0 6px 14px;
  border-left: 3px solid var(--status-danger-ink);
  color: var(--status-danger-ink);
  font-size: 14px;
  font-weight: 700;
  line-height: 1.5;
}
.verdict-meta-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 18px;
  margin: 16px 0 14px;
  padding-top: 12px;
  border-top: 1px solid var(--hairline);
  font-size: 14px;
}
.verdict-meta-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--ink-primary);
}
.verdict-meta-item strong { font-weight: 700; }
.verdict-meta-item .level-text { font-weight: 800; color: var(--ink-secondary); }
.verdict-meta-item.CAUTION .level-text { color: var(--status-warn-ink); }
.verdict-meta-item.SEVERE .level-text { color: var(--status-danger-ink); }
.verdict-meta-item.MILD .level-text { color: #B45309; }
.level-dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
  background: var(--ink-muted);
}
.level-dot.CAUTION { background: var(--accent-coral); }
.level-dot.SEVERE { background: var(--status-danger-ink); }
.level-dot.MILD { background: var(--accent-amber); }

.summary-lead { margin: 0 0 8px; font-size: 16px; font-weight: 700; line-height: 1.55; color: var(--ink-primary); }
.empathy-copy { margin: 0; font-size: 15px; line-height: 1.65; color: var(--ink-secondary); }

.finding-item { padding: 18px 0; }
.finding-item:first-of-type { padding-top: 4px; }
.finding-item + .finding-item { border-top: 1px solid var(--hairline); }

.finding-header {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 10px;
}
.finding-tags {
  display: flex;
  align-items: center;
  gap: 8px;
}
.speaker-tag {
  font-size: 12px;
  font-weight: 800;
  color: var(--ink-primary);
  letter-spacing: -0.01em;
}
.level-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 4px;
  font-size: 12px;
  font-weight: 800;
  line-height: 1.3;
  background: var(--status-safe-bg);
  color: var(--ink-secondary);
}
.level-badge.CAUTION {
  background: var(--status-warn-bg);
  color: var(--status-warn-ink);
}
.level-badge.SEVERE {
  background: var(--status-danger-bg);
  color: var(--status-danger-ink);
}
.level-badge.MILD {
  background: rgba(255, 159, 28, 0.14);
  color: #B45309;
}
.finding-type-title {
  margin: 0;
  font-size: 17px;
  font-weight: 800;
  letter-spacing: -0.02em;
  line-height: 1.35;
  color: var(--ink-primary);
}

.nickname-inline {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 10px 0 12px;
}
.nickname-art { flex-shrink: 0; width: 52px; height: 52px; border-radius: 10px; }
.nickname-name { display: block; font-size: 16px; font-weight: 800; color: var(--ink-primary); }
.nickname-example { display: block; font-size: 13px; color: var(--ink-secondary); line-height: 1.4; }

.finding-reason { margin: 0 0 12px; font-size: 15px; line-height: 1.62; color: var(--ink-secondary); font-weight: 500; }
.finding-sub { margin: 10px 0 0; font-size: 13px; line-height: 1.5; color: var(--ink-muted); }
.finding-alt { margin: 8px 0 0; font-size: 14px; font-weight: 600; color: var(--ink-primary); }

.evidence-quote.MILD { border-left-color: var(--accent-amber); }
.evidence-quote.SEVERE { border-left-color: var(--status-danger-ink); }

.inline-action-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 18px;
  margin-top: 8px;
}
.inline-action-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 36px;
  padding: 4px 0;
  border: none;
  background: transparent;
  color: var(--ink-secondary);
  font-family: inherit;
  font-size: 13px;
  font-weight: 700;
  cursor: pointer;
  transition: color 0.15s ease;
}
.inline-action-btn:hover { color: var(--ink-primary); }

.flow-timeline {
  margin-top: 12px;
  padding-left: 14px;
  border-left: 1px solid var(--hairline);
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.flow-row { display: flex; flex-direction: column; gap: 3px; }
.flow-row-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--ink-muted);
}
.flow-row-head strong { color: var(--ink-primary); font-weight: 700; }
.flow-kind { font-weight: 700; }
.flow-kind.is-primary { color: var(--status-warn-ink); }
.safety-mode .flow-kind.is-primary { color: var(--status-danger-ink); }
.flow-kind.is-direct { color: var(--ink-secondary); }
.flow-kind.is-context { color: var(--ink-muted); }
.flow-origin { color: var(--ink-muted); }
.flow-text { margin: 0; font-size: 14px; line-height: 1.55; color: var(--ink-primary); }
.flow-row.is-context .flow-text { color: var(--ink-secondary); }

.mini-play-btn {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: none;
  background: transparent;
  padding: 2px 4px;
  color: var(--ink-secondary);
  font-family: inherit;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
}
.mini-play-btn:hover { color: var(--ink-primary); }

.normal-item { padding: 10px 0; }
.normal-item + .normal-item { border-top: 1px solid var(--hairline); }
.normal-reason { margin: 0 0 4px; font-size: 14px; line-height: 1.58; color: var(--ink-secondary); }

.copy-action {
  align-self: flex-start;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 36px;
  padding: 6px 0;
  border: none;
  background: transparent;
  color: var(--ink-primary);
  font-family: inherit;
  font-size: 13px;
  font-weight: 700;
  cursor: pointer;
  text-decoration: underline;
  text-underline-offset: 4px;
  text-decoration-color: rgba(20, 20, 22, 0.25);
}
.copy-error { margin: 0; font-size: 12px; color: var(--status-danger-ink); }
.disclaimer-line { margin: 20px 0 0; font-size: 12px; color: var(--ink-muted); line-height: 1.55; }
</style>
