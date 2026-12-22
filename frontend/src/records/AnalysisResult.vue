<script setup>
import { computed, ref, onBeforeUnmount } from 'vue'
import { Copy, ShieldAlert } from 'lucide-vue-next'
import { nicknames, isSafetyResult } from './nicknames.js'
import firstSheet from './art/o.webp'
import secondSheet from './art/n.webp'
import { levels, verdicts } from './api.js'
const props = defineProps({ detail: { type: Object, required: true }, busy: Boolean })
const emit = defineEmits(['supplement'])
const badges = computed(() => nicknames(props.detail))
const safety = computed(() => isSafetyResult(props.detail.result))
const safetyVerdicts = {
  EMPLOYEE: '직원 쪽 발언에 주의가 필요해요',
  CUSTOMER: '고객 쪽 발언에 주의가 필요해요',
  BOTH: '양쪽 발언에 주의가 필요해요',
  NEITHER: '양쪽의 발언을 함께 살펴보세요',
}
const hero = computed(() => badges.value.entries().next().value)
const feedback = ref('')
let timeout
async function copyExample() {
  try {
    await navigator.clipboard.writeText(props.detail.result.response.example)
    feedback.value = '복사했어요'
  } catch {
    feedback.value = '문장을 선택해 직접 복사해 주세요.'
  }
  clearTimeout(timeout)
  timeout = setTimeout(() => { feedback.value = '' }, 3000)
}
onBeforeUnmount(() => clearTimeout(timeout))
function quote(id) {
  return props.detail.transcript.turns.find(t => t.turnId === id)
}
function originLabel(origin) {
  if (origin === 'MANUAL') return '사용자가 추가한 발언'
  if (origin === 'CORRECTED') return '사용자가 수정한 발언'
  return ''
}
</script>

<template>
  <div v-if="detail.result" class="outcome">
    <span class="marker">03 &nbsp; 분석 결과</span>
    <h1 v-if="safety" class="safety">
      <ShieldAlert class="mb-3" :size="32" />안전이 먼저예요
    </h1>
    <p v-if="safety">위험을 느낀다면 대화를 멈추고 안전한 곳으로 이동해 주변에 도움을 요청하세요.</p>
    <div v-if="hero" class="behavior">
      <svg :viewBox="hero[1].box" width="76" height="76" aria-hidden="true" preserveAspectRatio="none" overflow="hidden">
        <image v-if="hero[1].sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
        <image v-else :href="secondSheet" width="1402" height="1122" />
      </svg>
      <div>
        <small>{{ detail.result.findings[hero[0]].role === 'EMPLOYEE' ? '직원' : '고객' }} 쪽에 이런 패턴이 보였어요</small>
        <h1>{{ hero[1].name }}</h1>
        <small>{{ hero[1].code }} · {{ hero[1].example }}</small>
      </div>
    </div>
    <component :is="hero || safety ? 'strong' : 'h1'">
      {{ safety ? safetyVerdicts[detail.result.verdict] : verdicts[detail.result.verdict] }}
    </component>
    <p>{{ detail.result.summary }}</p>
    <div class="ratings">
      <div v-for="side in ['employee', 'customer']" :key="side" :class="detail.result[side + 'Level']">
        {{ side === 'employee' ? '직원' : '고객' }}
        {{ (detail.transcript.userSpeaker === detail.transcript.employeeSpeaker) === (side === 'employee') ? ' · 나' : '' }}
        <strong>{{ levels[detail.result[side + 'Level']] }}</strong>
      </div>
    </div>
    <p class="comfort">{{ detail.result.empathy }}</p>
    <h2 v-if="detail.result.findings?.length">판단에 사용한 발언</h2>
    <div v-for="(finding, i) in detail.result.findings" :key="i" class="finding">
      <strong>{{ finding.role === 'EMPLOYEE' ? '직원' : '고객' }} · {{ finding.type || (finding.level === 'MILD' ? '경미한 표현' : '일반적인 대화') }}</strong>
      <blockquote v-for="id in finding.evidenceIds" :key="id">
        {{ quote(id)?.redactedText }}
        <small v-if="originLabel(quote(id)?.origin)">{{ originLabel(quote(id)?.origin) }}</small>
      </blockquote>
      <p>{{ finding.reason }}</p>
      <p v-if="finding.impact">{{ finding.impact }}</p>
      <p v-if="finding.alternative">다르게 표현하면 “{{ finding.alternative }}”</p>
    </div>
    <template v-if="detail.result.response">
      <h2>다음에는 이렇게 말해 보세요</h2>
      <p>{{ detail.result.response.advice }}</p>
      <div v-if="detail.result.response.example" class="example bg-paper">
        {{ detail.result.response.example }}
        <button class="text-action" @click="copyExample"><Copy :size="16" />예시 복사</button>
        <small role="status">{{ feedback }}</small>
      </div>
    </template>
    <small>AI 분석 결과는 참고용이며, 법적 판단을 대신하지 않아요.</small>
  </div>
  <div v-else-if="detail.status === 'NEEDS_INFO'" class="outcome">
    <span class="marker">03 &nbsp; 판단 유보</span>
    <h1>판단을 잠시 보류했어요</h1>
    <p>{{ detail.missing?.reason || '대화의 맥락을 더 확인해야 해요.' }}</p>
    <p v-for="q in detail.missing?.questions" :key="q" class="comfort">{{ q }}</p>
    <template v-if="(detail.supplementRemaining ?? 0) > 0 && detail.transcript">
      <button class="wide" :disabled="busy" @click="emit('supplement')">
        대본 확인하고 상황 보완하기 (남은 횟수 {{ detail.supplementRemaining }}/2)
      </button>
    </template>
    <small v-else>보완 횟수(2회)를 모두 사용해 판단을 유보한 상태로 마쳤어요. 추가 확인 없이는 어느 쪽의 문제 여부도 단정하지 않아요.</small>
    <small>AI 분석 결과는 참고용이며, 법적 판단을 대신하지 않아요.</small>
  </div>
</template>
