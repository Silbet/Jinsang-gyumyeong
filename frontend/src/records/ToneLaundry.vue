<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Check, Copy, MessageSquareText, Mic, ShieldAlert, Sparkles, Wand2 } from 'lucide-vue-next'
import { privacyHints, maskHint } from './privacy.js'
import {
  LAUNDRY_CHANNELS, LAUNDRY_EXAMPLES, LAUNDRY_SITUATIONS, channelBadge,
  engineBadge, laundryApi, laundryMessage, rewriteTone,
} from './laundry.js'

const props = defineProps({ memberId: { type: Number, required: true } })
const emit = defineEmits(['expired'])

const abort = new AbortController()
const api = laundryApi(props.memberId, abort.signal)

const rawText = ref('')
const situation = ref('GENERAL')
const channel = ref('SPOKEN')
const confirmed = ref(false)
const busy = ref(false)
const error = ref('')
const result = ref(null)
const copiedKey = ref('')
let copyTimer = null
let requestGen = 0

const hints = computed(() => privacyHints(rawText.value))
const trimmedLen = computed(() => rawText.value.trim().length)
const activeChannelMeta = computed(() => LAUNDRY_CHANNELS.find(c => c.code === channel.value) ?? LAUNDRY_CHANNELS[0])
const canSubmit = computed(() => !busy.value && confirmed.value && trimmedLen.value >= 2 && trimmedLen.value <= 300)

watch(rawText, () => {
  confirmed.value = false
  error.value = ''
})

watch([rawText, situation, channel], () => {
  result.value = null
  copiedKey.value = ''
  error.value = ''
})

function applyExample(example) {
  rawText.value = example.text
  situation.value = example.situation
}

async function submit() {
  if (!canSubmit.value) return
  const gen = ++requestGen
  busy.value = true
  error.value = ''
  try {
    const data = await rewriteTone(api, {
      rawText: rawText.value,
      situation: situation.value,
      channel: channel.value,
      confirmed: confirmed.value,
    })
    if (gen !== requestGen || abort.signal.aborted) return
    result.value = data
  } catch (err) {
    if (gen !== requestGen || abort.signal.aborted) return
    if (err?.status === 401) {
      emit('expired')
      return
    }
    error.value = laundryMessage(err)
  } finally {
    if (gen === requestGen) busy.value = false
  }
}

async function copyPhrase(key, text) {
  if (!text) return
  error.value = ''
  try {
    if (!navigator.clipboard?.writeText) throw new Error('Clipboard unavailable')
    await navigator.clipboard.writeText(text)
    if (abort.signal.aborted) return
    copiedKey.value = key
    clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copiedKey.value = '' }, 1800)
  } catch {
    error.value = '복사하지 못했어요. 문구를 직접 선택해 복사해 주세요.'
  }
}

onBeforeUnmount(() => {
  abort.abort()
  clearTimeout(copyTimer)
})
</script>

<template>
  <div class="laundry-root" :class="{ 'safety-mode': result?.safetyMode }">
    <div class="aura-backdrop" :class="{ 'safety-mode': result?.safetyMode }" aria-hidden="true"></div>
    <div class="page-wrap animate-pop-in">
      <header class="laundry-head">
        <span class="eyebrow-label">
          <Sparkles :size="14" style="color: var(--accent-coral)" aria-hidden="true" />
          말투 세탁소 · 현장 실전 응대 변환
        </span>
        <h1 class="page-title">하고 싶은 말,<br />입에 붙는 현장 말투로 바꿔드려요</h1>
        <p class="page-desc">
          딱딱한 AI·콜센터 멘트는 빼고, 실제 카운터에서 바로 말할 수 있는 구어체와 톡·리뷰에 붙여넣는 답글로 바꿔드려요. 입력한 문장은 저장하지 않아요.
        </p>
      </header>

      <!-- 예시 빠르게 채우기 -->
      <section class="section-block laundry-first">
        <div class="section-kicker">
          <span>자주 겪는 속마음 예시</span>
          <span>눌러서 바로 체험</span>
        </div>
        <div class="example-strip">
          <button
            v-for="(ex, idx) in LAUNDRY_EXAMPLES"
            :key="idx"
            type="button"
            class="example-pill"
            :disabled="busy"
            @click="applyExample(ex)"
          >
            “{{ ex.text }}”
          </button>
        </div>
      </section>

      <!-- 입력 폼 -->
      <form class="section-block laundry-form" :aria-busy="busy" @submit.prevent="submit">
        <div class="section-kicker">
          <span>어디에 쓸 말투인가요?</span>
          <span>{{ activeChannelMeta.hint }}</span>
        </div>
        <div class="channel-grid" role="group" aria-label="말투 버전 선택">
          <button
            v-for="ch in LAUNDRY_CHANNELS"
            :key="ch.code"
            type="button"
            class="channel-card"
            :class="{ 'is-active': channel === ch.code }"
            :aria-pressed="channel === ch.code"
            :disabled="busy"
            @click="channel = ch.code"
          >
            <Mic v-if="ch.code === 'SPOKEN'" :size="16" aria-hidden="true" />
            <MessageSquareText v-else :size="16" aria-hidden="true" />
            <div>
              <strong>{{ ch.label }}</strong>
              <span>{{ ch.code === 'SPOKEN' ? '바로 입으로 말할 때' : '카톡·리뷰에 적을 때' }}</span>
            </div>
          </button>
        </div>

        <div class="section-kicker" style="margin-top: 2px">
          <span>상황 선택</span>
        </div>
        <div class="situation-strip" role="group" aria-label="응대 상황 선택">
          <button
            v-for="sit in LAUNDRY_SITUATIONS"
            :key="sit.code"
            type="button"
            class="sit-pill"
            :class="{ 'is-active': situation === sit.code }"
            :aria-pressed="situation === sit.code"
            :disabled="busy"
            @click="situation = sit.code"
          >
            {{ sit.label }}
          </button>
        </div>

        <div class="input-head">
          <label for="laundry-input" class="input-label">속마음 (하고 싶은 말)</label>
          <span class="char-count tabular-nums" :class="{ 'is-over': trimmedLen > 300 }">{{ trimmedLen }} / 300자</span>
        </div>
        <textarea
          id="laundry-input"
          v-model="rawText"
          class="turn-textarea"
          rows="3"
          maxlength="300"
          :disabled="busy"
          placeholder="예: 아까부터 몇 번을 설명했는데요."
        />

        <div v-if="hints.length" class="hint-wrap">
          <p class="laundry-note" role="status">개인정보일 수 있는 부분이 있어요. 가린 뒤 변환해 주세요.</p>
          <div class="edit-tools">
            <button
              v-for="hint in hints"
              :key="hint.kind + hint.start"
              type="button"
              class="tool-chip"
              :disabled="busy"
              @click="rawText = maskHint(rawText, hint)"
            >
              {{ hint.kind }} · {{ hint.value }} 가리기
            </button>
          </div>
        </div>

        <label class="consent-check">
          <input type="checkbox" v-model="confirmed" :disabled="busy" />
          <span>개인정보를 제외했어요. 입력한 문장은 DB에 저장되지 않으며 변환 참고용으로만 사용돼요.</span>
        </label>

        <button type="submit" class="btn-grad" :disabled="!canSubmit">
          <Wand2 :size="16" aria-hidden="true" />
          <span>{{ busy ? '현장 말투로 다듬고 있어요…' : `${activeChannelMeta.label} 버전으로 바꾸기` }}</span>
        </button>

        <p v-if="error" class="rec-alert" role="alert">{{ error }}</p>
      </form>

      <!-- 변환 결과 -->
      <section v-if="result" class="section-block result-wrap animate-pop-in" aria-label="변환된 응대 문구">
        <div class="section-kicker">
          <span>바로 써먹는 응대 문구</span>
          <div class="badge-row">
            <span class="engine-pill is-channel">{{ channelBadge(result.channel) }}</span>
            <span class="engine-pill">{{ engineBadge(result.engine) }}</span>
          </div>
        </div>

        <p v-if="result.safetyMode && result.safetyNotice" class="rec-alert" role="alert">
          <ShieldAlert :size="16" style="flex-shrink: 0" aria-hidden="true" />
          <span>{{ result.safetyNotice }}</span>
        </p>

        <div class="tone-item">
          <div class="tone-head">
            <div>
              <strong>부드럽게 풀기</strong>
              <span class="tone-sub">{{ result.channel === 'WRITTEN' ? '부담 없이 진심이 전해지는 친절한 답글' : '입에 바로 붙고 분위기를 누그러뜨리는 말투' }}</span>
            </div>
            <button type="button" class="copy-pill" @click="copyPhrase('gentle', result.gentle)">
              <Check v-if="copiedKey === 'gentle'" :size="14" aria-hidden="true" />
              <Copy v-else :size="14" aria-hidden="true" />
              <span>{{ copiedKey === 'gentle' ? '복사했어요' : '복사' }}</span>
            </button>
          </div>
          <blockquote class="evidence-quote">
            <p>“{{ result.gentle }}”</p>
          </blockquote>
        </div>

        <div class="tone-item">
          <div class="tone-head">
            <div>
              <strong>감정 빼고 선 긋기</strong>
              <span class="tone-sub">{{ result.channel === 'WRITTEN' ? '흔들리지 않고 기준을 분명히 적을 때' : '화 안 내고 짧고 깔끔하게 안 된다고 말할 때' }}</span>
            </div>
            <button type="button" class="copy-pill" @click="copyPhrase('firm', result.firm)">
              <Check v-if="copiedKey === 'firm'" :size="14" aria-hidden="true" />
              <Copy v-else :size="14" aria-hidden="true" />
              <span>{{ copiedKey === 'firm' ? '복사했어요' : '복사' }}</span>
            </button>
          </div>
          <blockquote class="evidence-quote">
            <p>“{{ result.firm }}”</p>
          </blockquote>
        </div>

        <div class="tone-item">
          <div class="tone-head">
            <div>
              <strong>길어지지 않게 마무리</strong>
              <span class="tone-sub">{{ result.channel === 'WRITTEN' ? '추가 공방 없이 다음 절차로 정리할 때' : '실랑이 끊고 대안·담당자 연결로 끝낼 때' }}</span>
            </div>
            <button type="button" class="copy-pill" @click="copyPhrase('deescalate', result.deescalate)">
              <Check v-if="copiedKey === 'deescalate'" :size="14" aria-hidden="true" />
              <Copy v-else :size="14" aria-hidden="true" />
              <span>{{ copiedKey === 'deescalate' ? '복사했어요' : '복사' }}</span>
            </button>
          </div>
          <blockquote class="evidence-quote">
            <p>“{{ result.deescalate }}”</p>
          </blockquote>
        </div>

        <div class="tip-box">
          <strong>현장 적용 포인트</strong>
          <p>{{ result.tip }}</p>
        </div>

        <p class="laundry-disclaimer">{{ result.disclaimer }}</p>
      </section>
    </div>
  </div>
</template>

<style scoped>
.laundry-root {
  position: relative;
  flex: 1;
}
.laundry-head {
  margin-bottom: 18px;
}
.laundry-first {
  padding-top: 20px;
}
.example-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.example-pill {
  min-height: 38px;
  padding: 6px 14px;
  border-radius: 999px;
  border: 1px solid var(--hairline);
  background: var(--surface-white);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-secondary);
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease, color 0.15s ease;
}
.example-pill:hover:not(:disabled) {
  border-color: var(--ink-primary);
  background: var(--surface-subtle);
  color: var(--ink-primary);
}
.laundry-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.channel-grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 8px;
}
@media (min-width: 480px) {
  .channel-grid {
    grid-template-columns: 1fr 1fr;
  }
}
.channel-card {
  padding: 12px 14px;
  border-radius: 14px;
  border: 1px solid var(--hairline);
  background: var(--surface-white);
  display: flex;
  align-items: center;
  gap: 10px;
  text-align: left;
  font-family: inherit;
  color: var(--ink-secondary);
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease, color 0.15s ease;
}
.channel-card strong {
  display: block;
  font-size: 14px;
  font-weight: 800;
  color: var(--ink-primary);
}
.channel-card span {
  display: block;
  font-size: 12px;
  color: var(--ink-muted);
  margin-top: 1px;
}
.channel-card.is-active {
  border-color: var(--ink-primary);
  background: var(--ink-primary);
  color: #FFFFFF;
}
.channel-card.is-active strong {
  color: #FFFFFF;
}
.channel-card.is-active span {
  color: rgba(255, 255, 255, 0.78);
}
.situation-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.sit-pill {
  min-height: 36px;
  padding: 0 13px;
  border-radius: 999px;
  border: 1px solid var(--hairline);
  background: var(--surface-white);
  font-family: inherit;
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-secondary);
  cursor: pointer;
}
.sit-pill.is-active {
  background: var(--ink-primary);
  border-color: var(--ink-primary);
  color: #FFFFFF;
}
.input-head {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: 8px;
}
.input-label {
  font-size: 14px;
  font-weight: 800;
  color: var(--ink-primary);
}
.char-count {
  font-size: 12px;
  font-weight: 700;
  color: var(--ink-muted);
}
.char-count.is-over {
  color: var(--status-danger-ink);
}
.hint-wrap {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.laundry-note {
  margin: 0;
  font-size: 13px;
  color: var(--ink-muted);
}
.result-wrap {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.badge-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.engine-pill {
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--surface-subtle);
  color: var(--ink-secondary);
  font-size: 11px;
  font-weight: 700;
}
.engine-pill.is-channel {
  background: var(--status-warn-bg);
  color: var(--status-warn-ink);
}
.tone-item {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-top: 14px;
  border-top: 1px solid var(--hairline);
}
.tone-item:first-of-type {
  border-top: none;
  padding-top: 0;
}
.tone-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 10px;
}
.tone-head strong {
  display: block;
  font-size: 15px;
  font-weight: 800;
  color: var(--ink-primary);
}
.tone-sub {
  display: block;
  font-size: 12px;
  color: var(--ink-muted);
  margin-top: 2px;
}
.tip-box {
  padding: 14px 16px;
  border-radius: 16px;
  background: var(--surface-subtle);
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.tip-box strong {
  font-size: 13px;
  font-weight: 800;
  color: var(--ink-primary);
}
.tip-box p {
  margin: 0;
  font-size: 14px;
  line-height: 1.58;
  color: var(--ink-secondary);
}
.laundry-disclaimer {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--ink-muted);
}
</style>
