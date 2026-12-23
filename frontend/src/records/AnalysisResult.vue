<script setup>
import { computed, ref } from 'vue'
import { Check, Copy, ShieldAlert, Sparkles } from 'lucide-vue-next'
import { nicknames, safetyFirst } from './nicknames.js'
import firstSheet from './art/o.webp'
import secondSheet from './art/n.webp'
import { levels, verdicts } from './api.js'

const props = defineProps({ detail: { type: Object, required: true }, busy: Boolean })
const emit = defineEmits(['supplement'])
const safety = computed(() => safetyFirst(props.detail.result))
const badges = computed(() => nicknames(props.detail))
const copied = ref(false)

const heroBadge = computed(() => {
  if (safety.value || !badges.value.size) return null
  const [index, badge] = badges.value.entries().next().value
  const finding = props.detail.result?.findings?.[index]
  return { ...badge, roleLabel: finding?.role === 'EMPLOYEE' ? '직원' : '고객' }
})

function quote(id) {
  return props.detail.transcript?.turns?.find(t => t.turnId === id)
}

function originLabel(origin) {
  if (origin === 'MANUAL') return '사용자가 추가한 발언'
  if (origin === 'CORRECTED') return '사용자가 수정한 발언'
  return ''
}

async function copyAdvice(text) {
  if (!text) return
  try {
    await navigator.clipboard?.writeText(text)
    copied.value = true
    setTimeout(() => { copied.value = false }, 1600)
  } catch {
    copied.value = false
  }
}
</script>

<template>
  <!-- 완료 결과 -->
  <div v-if="detail.result" class="outcome animate-pop-in" :class="{ 'safety-mode': safety }">
    <div class="result-hero-block">
      <span class="eyebrow-label">
        <ShieldAlert v-if="safety" :size="15" style="color: var(--status-danger-ink)" aria-hidden="true" />
        <Sparkles v-else :size="15" style="color: var(--accent-coral)" aria-hidden="true" />
        {{ safety ? '진상규명 · 안전 우선 안내' : '진상규명 · 대화 분석 완료' }}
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

      <p v-if="safety" class="rec-alert" role="alert" style="margin: 14px 0 0">
        안전이 먼저예요. 위험하다면 대화를 멈추고 주변에 도움을 요청하세요.
      </p>

      <div class="chip-row">
        <span
          v-for="side in ['customer', 'employee']"
          :key="side"
          class="status-chip"
          :class="detail.result[side + 'Level']"
        >
          {{ side === 'employee' ? '직원' : '고객' }}
          {{ (detail.transcript?.userSpeaker === detail.transcript?.employeeSpeaker) === (side === 'employee') ? '(나)' : '' }}
          · {{ levels[detail.result[side + 'Level']] }}
        </span>
      </div>

      <p v-if="detail.result.summary" class="summary-lead">{{ detail.result.summary }}</p>
      <p v-if="detail.result.empathy" class="empathy-copy">{{ detail.result.empathy }}</p>
    </div>

    <!-- 판단에 사용한 발언 (근거) -->
    <div v-if="detail.result.findings?.length" class="section-block">
      <div class="section-kicker">
        <span>이렇게 판단한 근거 발언</span>
        <span>{{ detail.result.findings.length }}건</span>
      </div>

      <div v-for="(finding, i) in detail.result.findings" :key="i" class="finding-item finding">
        <div class="finding-role-line">
          <strong>{{ finding.role === 'EMPLOYEE' ? '직원' : '고객' }}</strong>
          <span>· {{ finding.type || (finding.level === 'MILD' ? '경미한 표현' : '일반적인 대화') }}</span>
          <span v-if="levels[finding.level]" class="grade-pill">{{ levels[finding.level] }}</span>
        </div>

        <div v-if="!safety && badges.has(i)" class="nickname-strip">
          <svg
            :viewBox="badges.get(i).box"
            width="64"
            height="64"
            aria-hidden="true"
            preserveAspectRatio="xMidYMid meet"
            overflow="hidden"
            class="nickname-art"
          >
            <image v-if="badges.get(i).sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
            <image v-else :href="secondSheet" width="1402" height="1122" />
          </svg>
          <div>
            <small class="nickname-code">행동 별명 · {{ badges.get(i).code }}</small>
            <strong class="nickname-name">{{ badges.get(i).name }}</strong>
            <span class="nickname-example">{{ badges.get(i).example }}</span>
          </div>
        </div>

        <blockquote v-for="id in finding.evidenceIds" :key="id" class="evidence-quote">
          <p>“{{ quote(id)?.redactedText }}”</p>
          <small v-if="originLabel(quote(id)?.origin)">{{ originLabel(quote(id)?.origin) }}</small>
        </blockquote>

        <p class="finding-reason">{{ finding.reason }}</p>
        <p v-if="finding.impact" class="finding-sub">{{ finding.impact }}</p>
        <p v-if="finding.alternative" class="finding-alt">다르게 표현하면 “{{ finding.alternative }}”</p>
      </div>
    </div>

    <!-- 대응 조언 & 예시 문구 -->
    <div v-if="detail.result.response" class="section-block">
      <div class="section-kicker">
        <span>{{ safety ? '안전을 위한 대응 안내' : '다음에는 이렇게 말해 보세요' }}</span>
      </div>
      <p v-if="detail.result.response.advice" class="empathy-copy" style="margin-bottom: 14px">
        {{ detail.result.response.advice }}
      </p>
      <div v-if="detail.result.response.example" class="advice-surface">
        <blockquote>“{{ detail.result.response.example }}”</blockquote>
        <button type="button" class="copy-pill" @click="copyAdvice(detail.result.response.example)">
          <Check v-if="copied" :size="14" aria-hidden="true" />
          <Copy v-else :size="14" aria-hidden="true" />
          <span>{{ copied ? '복사했어요' : '문구 복사하기' }}</span>
        </button>
      </div>
    </div>

    <p class="disclaimer-line">
      검토한 대화에 바탕을 둔 AI의 해석이에요. 실제 상황이나 법적 판단을 대신하지 않아요.
    </p>
  </div>

  <!-- 판단 유보 -->
  <div v-else-if="detail.status === 'NEEDS_INFO'" class="outcome animate-pop-in">
    <div class="result-hero-block">
      <span class="eyebrow-label"><span class="brand-dot"></span> 03 · 판단 유보</span>
      <h1 class="hero-verdict">앞뒤 맥락이 조금 부족해<br />결론을 아껴뒀어요</h1>
      <p class="empathy-copy">{{ detail.missing?.reason || '대화의 맥락을 조금 더 확인해야 정확히 살펴볼 수 있어요.' }}</p>
    </div>

    <div v-if="detail.missing?.questions?.length" class="section-block">
      <div class="section-kicker"><span>이런 내용을 보태주시면 좋아요</span></div>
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
.result-hero-block { padding-bottom: 24px; }
.hero-verdict {
  margin: 0;
  font-size: clamp(28px, 6vw, 34px);
  font-weight: 800;
  letter-spacing: -0.035em;
  line-height: 1.24;
  color: var(--ink-primary);
}
.safety-mode .hero-verdict { color: var(--status-danger-ink); }
.summary-lead { margin: 14px 0 8px; font-size: 16px; font-weight: 700; line-height: 1.55; color: var(--ink-primary); }
.empathy-copy { margin: 0; font-size: 15px; line-height: 1.65; color: var(--ink-secondary); }
.finding-item { padding: 16px 0; }
.finding-item + .finding-item { border-top: 1px solid var(--hairline); }
.finding-role-line { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; font-size: 14px; color: var(--ink-secondary); margin-bottom: 8px; }
.finding-role-line strong { color: var(--ink-primary); font-weight: 800; }
.grade-pill { padding: 2px 9px; border-radius: 999px; background: var(--surface-subtle); font-size: 12px; font-weight: 700; color: var(--ink-primary); }
.nickname-strip { display: flex; align-items: center; gap: 14px; margin: 12px 0 14px; padding: 12px 14px; border-radius: 16px; background: var(--surface-subtle); }
.nickname-art { flex-shrink: 0; width: 60px; height: 60px; border-radius: 12px; background: #FFFFFF; }
.nickname-code { display: block; font-size: 11px; font-weight: 700; color: var(--accent-coral); }
.nickname-name { display: block; font-size: 17px; font-weight: 800; color: var(--ink-primary); margin: 2px 0; }
.nickname-example { display: block; font-size: 13px; color: var(--ink-secondary); line-height: 1.4; }
.finding-reason { margin: 10px 0 0; font-size: 14px; line-height: 1.58; color: var(--ink-secondary); }
.finding-sub { margin: 6px 0 0; font-size: 13px; line-height: 1.5; color: var(--ink-muted); }
.finding-alt { margin: 8px 0 0; font-size: 14px; font-weight: 600; color: var(--ink-primary); }
.copy-pill {
  align-self: flex-start; display: inline-flex; align-items: center; gap: 6px; min-height: 36px; padding: 6px 14px;
  border: none; border-radius: 999px; background: #FFFFFF; color: var(--ink-primary); font-family: inherit;
  font-size: 13px; font-weight: 700; cursor: pointer; box-shadow: 0 1px 4px rgba(20, 20, 22, 0.06);
}
.disclaimer-line { margin: 20px 0 0; font-size: 12px; color: var(--ink-muted); line-height: 1.5; }
</style>
