<script setup>
import { computed, onBeforeUnmount, onMounted } from 'vue'
import { ShieldAlert } from 'lucide-vue-next'
import { NICKNAME_CATALOG, nicknames, safetyFirst } from './nicknames.js'
import { levels, resolveUserRole, roleLabel, verdicts } from './api.js'
import firstSheet from './art/o.webp'
import secondSheet from './art/n.webp'

const props = defineProps({
  detail: { type: Object, required: true },
  durationMs: { type: Number, default: 2800 },
})
const emit = defineEmits(['done'])

const safety = computed(() => safetyFirst(props.detail.result))
const badges = computed(() => nicknames(props.detail))
const userRole = computed(() => resolveUserRole(props.detail.transcript))

function isSevereForRole(role) {
  const res = props.detail.result
  if (!res || !role) return false
  const sideLevel = role === 'EMPLOYEE' ? res.employeeLevel : res.customerLevel
  if (sideLevel === 'SEVERE') return true
  return !!res.findings?.some(f => f.role === role && (
    f.level === 'SEVERE' ||
    ['성희롱·성적 접촉', '신체 위협·폭력', '신체 위협·폭력·기물 파손'].includes(f.type)
  ))
}

const safetyTagline = computed(() => {
  const selfSevere = isSevereForRole(userRole.value)
  const otherSevere = isSevereForRole(userRole.value === 'EMPLOYEE' ? 'CUSTOMER' : 'EMPLOYEE')
  if (selfSevere && !otherSevere) {
    return '심각한 표현이 확인됐어요. 지금 바로 대화를 멈추고 감정을 가라앉혀 주세요.'
  }
  return '안전이 먼저예요. 위험하다면 대화를 멈추고 도움을 요청하세요.'
})

const TYPE_FALLBACK_CODE = {
  '보상·특혜 압박': 'v2:A01',
  '비신체적 강요·보복 압박': 'v2:A06',
  '폭언·모욕': 'v2:B02',
  '반복 요구·운영 방해': 'v2:C01',
  '수칙 위반·타인 방해': 'v2:D01',
  '사생활 침해': 'v2:D05',
}

const heroBadge = computed(() => {
  if (safety.value) return null
  if (badges.value.size) {
    const [index, badge] = badges.value.entries().next().value
    const finding = props.detail.result?.findings?.[index]
    const label = roleLabel(finding?.role, props.detail.transcript)
    if (!label) return null
    return { ...badge, roleLabel: label }
  }
  const findings = props.detail.result?.findings ?? []
  const hit = findings.find(f => f?.level === 'CAUTION' && Object.hasOwn(TYPE_FALLBACK_CODE, f.type))
  if (!hit) return null
  const card = NICKNAME_CATALOG[TYPE_FALLBACK_CODE[hit.type]]
  const label = roleLabel(hit.role, props.detail.transcript)
  if (!card || !label) return null
  return { ...card, roleLabel: label }
})

let timer = null

function dismiss() {
  clearTimeout(timer)
  emit('done')
}

function onKey(event) {
  if (event.key === 'Escape' || event.key === 'Enter' || event.key === ' ') {
    dismiss()
  }
}

onMounted(() => {
  timer = setTimeout(dismiss, props.durationMs)
  window.addEventListener('keydown', onKey)
})

onBeforeUnmount(() => {
  clearTimeout(timer)
  window.removeEventListener('keydown', onKey)
})
</script>

<template>
  <div
    class="reveal-overlay"
    :class="{ 'safety-mode': safety }"
    role="status"
    aria-live="polite"
    @click="dismiss"
  >
    <div class="reveal-aura" :class="{ 'safety-mode': safety }" aria-hidden="true"></div>

    <div class="reveal-stage animate-pop-in">
      <div v-if="safety" class="reveal-safety-icon" aria-hidden="true">
        <ShieldAlert :size="44" />
      </div>
      <svg
        v-else-if="heroBadge"
        :viewBox="heroBadge.box"
        width="148"
        height="148"
        aria-hidden="true"
        preserveAspectRatio="xMidYMid meet"
        overflow="hidden"
        class="reveal-art"
      >
        <image v-if="heroBadge.sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
        <image v-else :href="secondSheet" width="1402" height="1122" />
      </svg>

      <h1 v-if="safety" class="reveal-title is-safety">
        {{ verdicts[detail.result.verdict] || '안전 대응이 먼저 필요해요' }}
      </h1>
      <h1 v-else-if="heroBadge" class="reveal-title">
        {{ heroBadge.roleLabel }} 쪽에<br />
        <span class="text-accent-gradient">{{ heroBadge.name }}</span><br />
        패턴이 보였어요
      </h1>
      <h1 v-else class="reveal-title">
        {{ verdicts[detail.result.verdict] || '방금 대화, 이렇게 살펴봤어요' }}
      </h1>

      <p v-if="!safety && heroBadge?.example" class="reveal-tagline">
        “{{ heroBadge.example }}”
      </p>
      <p v-else-if="safety" class="reveal-tagline is-safety">
        {{ safetyTagline }}
      </p>

      <div class="reveal-levels">
        <span
          v-for="side in ['customer', 'employee']"
          :key="side"
          class="reveal-level-item"
          :class="detail.result[side + 'Level']"
        >
          <span class="reveal-dot" :class="detail.result[side + 'Level']" aria-hidden="true"></span>
          <strong>
            {{ roleLabel(side === 'employee' ? 'EMPLOYEE' : 'CUSTOMER', detail.transcript) }}
          </strong>
          <span class="reveal-level-text">{{ levels[detail.result[side + 'Level']] }}</span>
        </span>
      </div>

      <div class="reveal-progress" aria-hidden="true">
        <span class="reveal-progress-fill" :style="{ animationDuration: durationMs + 'ms' }"></span>
      </div>
      <span class="reveal-hint">잠시 후 상세 분석으로 이어져요</span>
    </div>
  </div>
</template>

<style scoped>
.reveal-overlay {
  position: fixed;
  inset: 0;
  z-index: 60;
  background: var(--surface-white);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 32px 24px;
  cursor: pointer;
  overflow: hidden;
}

.reveal-aura {
  position: absolute;
  inset: 0;
  background:
    radial-gradient(circle at 20% 22%, rgba(255, 138, 174, 0.36), transparent 55%),
    radial-gradient(circle at 80% 18%, rgba(255, 193, 128, 0.42), transparent 52%),
    radial-gradient(circle at 52% 82%, rgba(132, 210, 255, 0.30), transparent 55%);
  pointer-events: none;
}

.reveal-aura.safety-mode {
  background: radial-gradient(circle at 50% 25%, rgba(148, 163, 184, 0.28), transparent 62%);
}

.reveal-stage {
  position: relative;
  z-index: 1;
  width: 100%;
  max-width: 420px;
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
}

.reveal-art {
  width: 148px;
  height: 148px;
  margin-bottom: 24px;
  filter: drop-shadow(0 12px 28px rgba(20, 20, 22, 0.08));
}

.reveal-safety-icon {
  width: 72px;
  height: 72px;
  border-radius: 999px;
  background: var(--status-danger-bg);
  color: var(--status-danger-ink);
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 24px;
}

.reveal-title {
  margin: 0;
  font-size: clamp(32px, 8vw, 40px);
  font-weight: 800;
  letter-spacing: -0.04em;
  line-height: 1.22;
  color: var(--ink-primary);
}

.reveal-title.is-safety {
  color: var(--status-danger-ink);
}

.reveal-tagline {
  margin: 16px 0 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--ink-secondary);
  line-height: 1.45;
}

.reveal-tagline.is-safety {
  font-size: 15px;
  color: var(--status-danger-ink);
}

.reveal-levels {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 10px 22px;
  margin-top: 28px;
  font-size: 15px;
}

.reveal-level-item {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  color: var(--ink-primary);
}

.reveal-level-item strong { font-weight: 700; }
.reveal-level-text { font-weight: 800; color: var(--ink-secondary); }
.reveal-level-item.CAUTION .reveal-level-text { color: var(--status-warn-ink); }
.reveal-level-item.SEVERE .reveal-level-text { color: var(--status-danger-ink); }
.reveal-level-item.MILD .reveal-level-text { color: #B45309; }

.reveal-dot {
  width: 8px;
  height: 8px;
  border-radius: 999px;
  background: var(--ink-muted);
}
.reveal-dot.CAUTION { background: var(--accent-coral); }
.reveal-dot.SEVERE { background: var(--status-danger-ink); }
.reveal-dot.MILD { background: var(--accent-amber); }

.reveal-progress {
  width: 140px;
  height: 3px;
  border-radius: 999px;
  background: rgba(20, 20, 22, 0.1);
  margin-top: 38px;
  overflow: hidden;
}

.reveal-progress-fill {
  display: block;
  width: 100%;
  height: 100%;
  background: var(--ink-primary);
  transform-origin: left center;
  animation: revealFill linear forwards;
}

@keyframes revealFill {
  from { transform: scaleX(0); }
  to { transform: scaleX(1); }
}

.reveal-hint {
  margin-top: 10px;
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-muted);
}

@media (prefers-reduced-motion: reduce) {
  .reveal-progress-fill {
    animation: none;
  }
}
</style>
