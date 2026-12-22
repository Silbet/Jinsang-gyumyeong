<script setup>
import { computed } from 'vue'
import { statistics } from './measurement.js'
import { verdicts } from './api.js'
const props = defineProps({ runs: Array, current: Object })
const emit = defineEmits(['compare'])
const report = computed(() => JSON.stringify({
  dateUtc: new Date().toISOString(), https: true, deviceAndProviders: 'unverified',
  runs: props.runs, statistics: statistics(props.runs),
}, null, 2))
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
.qa { margin: 20px auto; max-width: 100%; padding: 12px; overflow: auto }
.qa label { display: grid; margin-bottom: 12px }
.qa input, .qa select { width: 100%; min-width: 0 }
.qa pre { white-space: pre-wrap; overflow-wrap: anywhere }
</style>
