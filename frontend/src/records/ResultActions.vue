<script setup>
import { computed, ref } from 'vue'
import { clock } from './capture.js'
import { evidenceTurns, copyExample } from './evidence.js'

const props = defineProps({ detail: Object, playbackError: String })
const emit = defineEmits(['listen'])
const turns = computed(() => evidenceTurns(props.detail))
const example = computed(() => props.detail.result?.response?.example)
const feedback = ref('')
const copying = ref(false)
async function copy() {
  copying.value = true
  feedback.value = await copyExample(example.value, navigator.clipboard)
    ? '대응 문장을 복사했어요.' : '복사할 수 없어요. 위의 예시 문장을 직접 선택해 주세요.'
  copying.value = false
}
</script>

<template>
  <button v-if="example?.trim()" class="secondary wide" type="button" :disabled="copying" @click="copy">
    대응 문장 복사
  </button>
  <p v-if="feedback" role="status">{{ feedback }}</p>
  <details v-if="turns.length" class="reviewed">
    <summary>판정 근거 원음 듣기 · {{ turns.length }}개</summary>
    <p>원음에는 가린 내용도 들릴 수 있어요.</p>
    <button v-for="turn in turns" :key="turn.turnId" type="button" class="clip secondary"
      @click="emit('listen', turn.startMs, turn.endMs)">
      <strong>{{ clock(turn.startMs) }} · {{ turn.speaker === detail.transcript.employeeSpeaker ? '직원' : '고객' }} 발언 듣기</strong>
      <span>{{ turn.redactedText }}</span>
      <small v-if="turn.origin === 'CORRECTED'">직접 수정한 대본이에요.</small>
    </button>
    <p v-if="playbackError" role="alert">{{ playbackError }}</p>
  </details>
</template>

<style scoped>
.clip { display: grid; width: 100%; gap: 4px; margin-block: 8px; min-height: 44px; text-align: left; white-space: normal; overflow-wrap: anywhere; }
.clip span { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
</style>
