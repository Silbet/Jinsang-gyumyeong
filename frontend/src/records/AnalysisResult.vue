<script setup>
import { computed } from 'vue'
import { nicknames, safetyFirst } from './nicknames.js'
import firstSheet from './art/o.webp'
import secondSheet from './art/n.webp'
import { levels, verdicts } from './api.js'
const props = defineProps({ detail: { type: Object, required: true }, busy: Boolean })
const emit = defineEmits(['supplement'])
const safety = computed(() => safetyFirst(props.detail.result))
const badges = computed(() => nicknames(props.detail))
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
    <h1>{{ verdicts[detail.result.verdict] }}</h1>
    <p v-if="safety" class="safety" role="alert">안전이 먼저예요. 위험하다면 대화를 멈추고 주변에 도움을 요청하세요.</p>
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
      <span v-if="levels[finding.level]" class="grade">{{ levels[finding.level] }}</span>
      <div v-if="badges.has(i)" class="behavior" :data-group="badges.get(i).code[0]">
        <svg :viewBox="badges.get(i).box" width="76" height="76" aria-hidden="true" preserveAspectRatio="xMidYMid meet" overflow="hidden">
          <image v-if="badges.get(i).sheet === 'o'" :href="firstSheet" width="1254" height="1254" />
          <image v-else :href="secondSheet" width="1402" height="1122" />
        </svg>
        <div>
          <small>행동 별명 · {{ badges.get(i).code }}</small>
          <b>{{ badges.get(i).name }}</b>
          <span>유형 예시 · {{ badges.get(i).example }}</span>
        </div>
      </div>
      <small v-if="badges.has(i)">판단 근거 · 대본 속 발언</small>
      <blockquote v-for="id in finding.evidenceIds" :key="id">
        {{ quote(id)?.redactedText }}
        <small v-if="originLabel(quote(id)?.origin)">{{ originLabel(quote(id)?.origin) }}</small>
      </blockquote>
      <p>{{ finding.reason }}</p>
      <p v-if="finding.impact">{{ finding.impact }}</p>
      <p v-if="finding.alternative">다르게 표현하면 “{{ finding.alternative }}”</p>
    </div>
    <template v-if="detail.result.response">
      <h2>{{ safety ? '안전을 위한 대응 안내' : '다음에는 이렇게 말해 보세요' }}</h2>
      <p>{{ detail.result.response.advice }}</p>
      <blockquote>{{ detail.result.response.example }}</blockquote>
    </template>
    <small>검토한 대화에 바탕을 둔 AI의 해석이에요. 실제 상황에 따라 판단이 달라질 수 있어요.</small>
  </div>
  <div v-else-if="detail.status === 'NEEDS_INFO'" class="outcome">
    <span class="marker">03 &nbsp; 판단 유보</span>
    <h1>판단을 잠시 보류했어요</h1>
    <p>{{ detail.missing?.reason || '대화의 맥락을 더 확인해야 해요.' }}</p>
    <p v-for="q in detail.missing?.questions" :key="q" class="comfort">{{ q }}</p>
    <template v-if="(detail.supplementRemaining ?? 0) > 0 && detail.transcript">
      <button class="wide" :disabled="busy" @click="emit('supplement')">
        대본·상황 보완하고 다시 분석하기 (남은 횟수 {{ detail.supplementRemaining }}/2)
      </button>
    </template>
    <small v-else>보완 횟수(2회)를 모두 사용해 판단을 유보한 상태로 마쳤어요. 추가 확인 없이는 어느 쪽의 문제 여부도 단정하지 않아요.</small>
  </div>
</template>

<style scoped>
.grade { display: inline-block; margin-inline-start: 6px; padding: 2px 8px; background: #edf2f7; border-radius: 10px; }
.records .safety { color: #b91c1c; font-weight: 700; }
.behavior {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 12px 0 16px;
  padding: 12px;
  border-radius: 16px;
  font-size: 14px;
  line-height: 1.5;
}
.behavior[data-group="A"] { background: #ffefcb; color: #814208; }
.behavior[data-group="B"] { background: #ffe3e9; color: #932044; }
.behavior[data-group="C"] { background: #d3f4ea; color: #07594c; }
.behavior[data-group="D"] { background: #e9e5ff; color: #493985; }
.behavior svg { flex: none; width: clamp(56px, 19vw, 76px); height: auto; aspect-ratio: 1; background: white; border-radius: 12px; }
.behavior small { color: inherit; font-weight: 700; }
.behavior b { display: block; font-size: 18px; color: #12352c; margin: 2px 0; }
</style>
