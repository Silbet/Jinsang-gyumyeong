<script setup>
import { referenceScore } from './reference.js'
import { computed } from 'vue'
import { statistics } from './measurement.js'
import { verdicts } from './api.js'
const props = defineProps({ runs: Array, current: Object, draft: Object })
const emit = defineEmits(['compare'])
const report = computed(() => JSON.stringify({
  dateUtc: new Date().toISOString(), https: true, deviceAndProviders: 'unverified',
  runs: props.runs, statistics: statistics(props.runs),
}, null, 2))
async function check(event) {
  const file = event.target.files[0]
  event.target.value = ''
  const run = props.current
  const turns = props.draft?.utterances
  if (!run || !file) return
  try {
    run.reference = file.size <= 65536 && referenceScore(await file.text(), turns) || false
  } catch { run.reference = false }
}
function save() {
  const link = document.createElement('a')
  link.href = URL.createObjectURL(new Blob([report.value], { type: 'application/json' }))
  link.download = 'jinsang-qa.json'
  link.click()
  setTimeout(() => URL.revokeObjectURL(link.href), 60000)
}
function compare(event) {
  emit('compare', event.target.files[0])
  event.target.value = ''
}
</script>

<template>
  <details class="qa">
    <summary>HTTPS 검증 기록 ({{ runs.length }}건)</summary>
    <p>실기기와 실제 AI 사용 여부는 별도로 확인하세요. 새로고침이나 로그아웃 전에 결과를 저장하세요.</p>
    <template v-if="current">
      <p>원본 재생 {{ current.played ? '확인' : '미확인' }} · 저장 파일
        {{ current.bytesMatch === null ? '미확인' : current.bytesMatch ? '일치' : '불일치' }}</p>
      <label v-if="current.downloadClicked">다운로드한 파일 대조
        <input type="file" @change="compare">
      </label>
      <label v-if="draft?.utterances">합성 정답 대본 대조 (수정 전 전사 기준)
        <input type="file" accept=".txt" @change="check">
      </label>
      <p v-if="current.reference">문자 오류율 {{ current.reference.cerPercent }}% ·
        시각 대조 {{ current.reference.aligned }}/{{ current.reference.total }}개 ·
        직원을 A로 지정하면 {{ current.reference.employeeA }}개, B로 지정하면 {{ current.reference.employeeB }}개 일치</p>
      <p v-if="current.reference === false">정답 대본의 시간과 화자 형식을 확인해 주세요.</p>
      <label>예상 판정
        <select v-model="current.expected">
          <option value="">미지정</option>
          <option v-for="(label, key) in verdicts" :key="key" :value="key">{{ label }}</option>
          <option value="NEEDS_INFO">판단 유보 예상</option>
        </select>
      </label>
      <template v-if="current.verdict">
        <p v-if="current.expected">예상과 {{ current.expected === current.verdict ? '일치' : '불일치' }}</p>
        <label>직접 들은 화자·발언과 판정 근거 대조
          <select v-model="current.listeningReview">
            <option value="">미검토</option><option value="match">일치</option>
            <option value="mismatch">불일치</option><option value="uncertain">확인 불가</option>
          </select>
        </label>
      </template>
    </template>
    <button class="secondary" :disabled="!runs.length" @click="save">측정 결과 저장</button>
    <pre>{{ report }}</pre>
  </details>
</template>

<style scoped>
.qa { margin: 20px auto 112px; max-width: 100%; padding: 12px; overflow: auto }
.qa label { display: grid; margin-bottom: 12px }
.qa input, .qa select { width: 100%; min-width: 0 }
.qa pre { white-space: pre-wrap; overflow-wrap: anywhere }
</style>
