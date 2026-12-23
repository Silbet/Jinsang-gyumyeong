<script setup>
import { computed, ref } from 'vue'
import { Copy, Check, Volume2 } from 'lucide-vue-next'
import { clock } from './capture.js'
import { turnSpeakerLabel } from './api.js'
import { evidenceTurns, copyExample } from './evidence.js'

const props = defineProps({ detail: Object, playbackError: String })
const emit = defineEmits(['listen'])
const turns = computed(() => evidenceTurns(props.detail))
const example = computed(() => props.detail.result?.response?.example)
const feedback = ref('')
const copied = ref(false)
const copying = ref(false)

async function copy() {
  copying.value = true
  const ok = await copyExample(example.value, navigator.clipboard)
  copied.value = ok
  feedback.value = ok
    ? '대응 문장을 복사했어요.'
    : '복사할 수 없어요. 위의 예시 문장을 직접 선택해 주세요.'
  copying.value = false
  if (ok) setTimeout(() => { copied.value = false }, 1600)
}
</script>

<template>
  <div class="result-actions-wrap">
    <button
      v-if="example?.trim()"
      class="btn-outline"
      style="width: 100%"
      type="button"
      :disabled="copying"
      @click="copy"
    >
      <Check v-if="copied" :size="15" aria-hidden="true" />
      <Copy v-else :size="15" aria-hidden="true" />
      <span>{{ copied ? '대응 문장을 복사했어요' : '대응 문장 복사하기' }}</span>
    </button>
    <p v-if="feedback" class="action-feedback" role="status">{{ feedback }}</p>

    <details v-if="turns.length" class="evidence-audio-box">
      <summary class="evidence-audio-summary">
        <Volume2 :size="16" aria-hidden="true" />
        <span>판정 근거 원음 듣기 · {{ turns.length }}개</span>
      </summary>
      <p class="evidence-audio-note">원음에는 가린 내용도 들릴 수 있어요.</p>
      <div class="clip-list">
        <button
          v-for="turn in turns"
          :key="turn.turnId"
          type="button"
          class="clip-row"
          @click="emit('listen', turn.startMs, turn.endMs)"
        >
          <strong class="tabular-nums">
            {{ clock(turn.startMs) }} · {{ turnSpeakerLabel(turn.speaker, detail.transcript) }} 발언 듣기
          </strong>
          <span class="clip-text">{{ turn.redactedText }}</span>
          <small v-if="turn.origin === 'CORRECTED'" class="clip-origin">직접 수정한 대본이에요.</small>
        </button>
      </div>
      <p v-if="playbackError" class="rec-alert" role="alert">{{ playbackError }}</p>
    </details>
  </div>
</template>

<style scoped>
.result-actions-wrap {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.action-feedback {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-secondary);
}
.evidence-audio-box {
  width: 100%;
}
.evidence-audio-summary {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  font-size: 15px;
  font-weight: 800;
  color: var(--ink-primary);
  padding: 6px 0;
  list-style: none;
}
.evidence-audio-summary::-webkit-details-marker {
  display: none;
}
.evidence-audio-note {
  margin: 4px 0 10px;
  font-size: 12px;
  color: var(--ink-muted);
}
.clip-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.clip-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
  width: 100%;
  min-height: 44px;
  padding: 12px 14px;
  border-radius: 14px;
  border: 1px solid var(--hairline);
  background: var(--surface-subtle);
  color: var(--ink-primary);
  font-family: inherit;
  text-align: left;
  cursor: pointer;
  transition: background 0.18s ease;
}
.clip-row:hover {
  background: #EFEFF3;
}
.clip-row strong {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
}
.clip-text {
  font-size: 14px;
  line-height: 1.5;
  color: var(--ink-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.clip-origin {
  font-size: 12px;
  color: var(--ink-muted);
}
</style>
