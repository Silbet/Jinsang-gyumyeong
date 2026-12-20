<script setup>
import { levels, verdicts } from './api.js'
const props = defineProps({ detail: { type: Object, required: true } })
function quote(id) {
  return props.detail.transcript.turns.find(t => t.turnId === id)
}
</script>

<template>
  <div v-if="detail.result" class="outcome">
    <span class="marker">03 &nbsp; 분석 결과</span>
    <h1>{{ verdicts[detail.result.verdict] }}</h1>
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
      <strong>{{ finding.role === 'EMPLOYEE' ? '직원' : '고객' }} · {{ finding.type || '일반적인 대화' }}</strong>
      <blockquote v-for="id in finding.evidenceIds" :key="id">
        {{ quote(id)?.redactedText }}
        <small v-if="quote(id)?.origin !== 'STT'">사용자가 수정한 발언</small>
      </blockquote>
      <p>{{ finding.reason }}</p>
      <p v-if="finding.impact">{{ finding.impact }}</p>
      <p v-if="finding.alternative">다르게 표현하면 “{{ finding.alternative }}”</p>
    </div>
    <template v-if="detail.result.response">
      <h2>다음에는 이렇게 말해 보세요</h2>
      <p>{{ detail.result.response.advice }}</p>
      <blockquote>{{ detail.result.response.example }}</blockquote>
    </template>
    <small>검토한 대화에 바탕을 둔 AI의 해석이에요. 실제 상황에 따라 판단이 달라질 수 있어요.</small>
  </div>
  <div v-else-if="detail.status === 'NEEDS_INFO'" class="outcome">
    <h1>판단을 잠시 보류했어요</h1>
    <p>{{ detail.missing?.reason || '대화의 맥락을 더 확인해야 해요.' }}</p>
    <p v-for="q in detail.missing?.questions" :key="q" class="comfort">{{ q }}</p>
  </div>
</template>
