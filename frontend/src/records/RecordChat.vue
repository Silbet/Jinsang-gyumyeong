<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Bot, Send } from 'lucide-vue-next'
import { privacyHints, maskHint } from './privacy.js'

const emit = defineEmits(['sending'])
const props = defineProps({ blocked: Boolean, api: Function, path: String, embedded: Boolean })
const history = ref([])
const question = ref('')
const pendingQuestion = ref('')
const confirmed = ref(false)
const hints = computed(() => privacyHints(question.value))
const asking = ref(false)
const busy = ref(false)
const ready = ref(false)
const error = ref('')
let token = crypto.randomUUID()

const suggestions = [
  '그때 너무 당황하고 속상했는데, 어떻게 마음을 추스르면 좋을까요?',
  '다음에 비슷한 상황이 오면 부담 없이 어떻게 말하면 좋을까요?',
  '방금 제 응대에서 잘한 점과 아쉬웠던 점을 편하게 짚어줄래요?',
  '관리자나 주변에 도움을 요청해도 되는 상황인가요?',
]

watch(question, () => { token = crypto.randomUUID() }, { flush: 'sync' })

function pickSuggestion(text) {
  if (busy.value || props.blocked) return
  question.value = text
}

const CODE_LABELS = {
  NONE: '없음',
  MILD: '경미',
  CAUTION: '주의',
  SEVERE: '심각',
  EMPLOYEE: '직원',
  CUSTOMER: '고객',
}

function formatAiSegments(raw) {
  if (!raw) return []
  const cleaned = String(raw)
    .replace(/\s*\(근거\s*[:：]\s*[0-9,\s~-]+\)/g, '')
    .replace(/\b(NONE|MILD|CAUTION|SEVERE|EMPLOYEE|CUSTOMER)\b/g, m => CODE_LABELS[m] || m)
  return cleaned.split(/(\*\*[^*]+\*\*)/g).filter(Boolean).map(part => {
    const isBold = part.startsWith('**') && part.endsWith('**') && part.length > 4
    return { text: isBold ? part.slice(2, -2) : part, bold: isBold }
  })
}

async function send(ask, older = false) {
  if (props.blocked || busy.value || (older && !history.value.length)
      || (ask && (!ready.value || !confirmed.value || question.value.length > 500 || !question.value.trim()))) return
  const draftText = ask ? question.value.trim() : ''
  const requestToken = token
  if (ask) {
    emit('sending', true)
    pendingQuestion.value = draftText
    question.value = ''
  }
  asking.value = ask
  busy.value = true
  error.value = ''
  try {
    const cursor = older ? '?before=' + history.value[0].seq : ''
    const page = await props.api(props.path + '/chat' + cursor, ask ? {
      method: 'POST', body: { text: draftText, turnKey: requestToken, confirmed: true }, timeout: 50000,
    } : {})
    const prior = history.value
    if (older) history.value = [...page, ...prior]
    else if (prior.length && page.length && page[0].seq <= prior.at(-1).seq + 1)
      history.value = [...prior.filter(line => line.seq < page[0].seq), ...page]
    else history.value = page
    ready.value = true
    pendingQuestion.value = ''
  } catch {
    if (ask && pendingQuestion.value) {
      question.value = pendingQuestion.value
      pendingQuestion.value = ''
    }
    error.value = '대화를 확인하지 못했어요. 잠시 후 다시 시도해 주세요.'
  } finally {
    busy.value = false
    if (ask) emit('sending', false)
  }
}

onMounted(() => {
  if (props.embedded && !ready.value && !busy.value) send(false)
})

onBeforeUnmount(() => {
  if (asking.value && busy.value) emit('sending', false)
})
</script>

<template>
  <div class="chatbot-shell">
    <div class="chatbot-header">
      <div class="chatbot-avatar" aria-hidden="true">
        <Bot :size="16" />
      </div>
      <div>
        <div class="chatbot-title-row">
          <h2 class="section-heading" style="margin: 0">AI 추가 질문</h2>
          <span class="chatbot-live-dot" aria-hidden="true"></span>
        </div>
        <p class="chatbot-sub">이 대화 대본과 분석 결과를 바탕으로 답해드려요. 기존 판정은 바뀌지 않아요.</p>
      </div>
    </div>

    <div class="chatbot-messages">
      <button
        v-if="history[0]?.seq > 1"
        type="button"
        class="btn-text"
        style="align-self: center; font-size: 13px"
        :disabled="busy || blocked"
        @click="send(false, true)"
      >
        이전 대화 더 보기
      </button>

      <!-- 대화가 없을 때 첫 인사 챗봇 말풍선 + 추천 질문 -->
      <div v-if="!history.length && !pendingQuestion && ready" class="chat-msg is-ai">
        <span class="chat-sender">진상규명 AI</span>
        <div class="chat-bubble-box is-ai">
          그 상황 겪으시느라 정말 많이 지치고 답답하셨죠. 방금 분석한 대화를 바탕으로 속상했던 마음부터 다음에 바로 써볼 수 있는 현실적인 말까지 편하게 같이 이야기해 봐요.
        </div>
        <div class="chat-suggestions">
          <button
            v-for="item in suggestions"
            :key="item"
            type="button"
            class="suggestion-btn"
            :disabled="busy || blocked"
            @click="pickSuggestion(item)"
          >
            {{ item }}
          </button>
        </div>
      </div>

      <div
        v-for="line in history"
        :key="line.seq"
        class="chat-msg"
        :class="line.role === 'USER' ? 'is-user' : 'is-ai'"
      >
        <span class="chat-sender">{{ line.role === 'USER' ? '나' : '진상규명 AI' }}</span>
        <div class="chat-bubble-box" :class="line.role === 'USER' ? 'is-user' : 'is-ai'">
          <template v-if="line.role === 'USER'">{{ line.content }}</template>
          <template v-else>
            <template v-for="(seg, idx) in formatAiSegments(line.content)" :key="idx">
              <strong v-if="seg.bold">{{ seg.text }}</strong>
              <template v-else>{{ seg.text }}</template>
            </template>
          </template>
        </div>
      </div>

      <div v-if="pendingQuestion" class="chat-msg is-user">
        <span class="chat-sender">나</span>
        <div class="chat-bubble-box is-user">
          {{ pendingQuestion }}
        </div>
      </div>

      <div v-if="asking && busy" class="chat-msg is-ai" role="status">
        <span class="chat-sender">진상규명 AI</span>
        <div class="chat-bubble-box is-ai is-typing">
          <span></span><span></span><span></span>
        </div>
      </div>
    </div>

    <form v-if="ready" v-show="!blocked" class="chatbot-composer" @submit.prevent="send(true)">
      <div v-if="hints.length" class="hint-wrap">
        <p class="chat-note" role="status">개인정보일 수 있는 부분이 있어요. 가릴 항목을 선택해 주세요.</p>
        <div class="edit-tools">
          <button
            v-for="hint in hints"
            :key="hint.kind + hint.start"
            type="button"
            class="tool-chip"
            :disabled="busy"
            @click="question = maskHint(question, hint)"
          >
            {{ hint.kind }} · {{ hint.value }} 가리기
          </button>
        </div>
      </div>

      <p v-if="question.length > 500" class="rec-alert" role="alert">가린 문구를 포함해 500자 이내로 줄여 주세요.</p>

      <div class="composer-row">
        <textarea
          v-model="question"
          class="composer-input"
          rows="1"
          :disabled="busy"
          maxlength="500"
          required
          aria-label="이 기록에 추가 질문"
          placeholder="궁금한 점을 입력해 보세요…"
          @keydown.enter.exact.prevent="confirmed && question.trim() && send(true)"
        />
        <button
          type="submit"
          class="composer-send"
          :disabled="busy || question.length > 500 || !question.trim() || !confirmed"
          aria-label="질문 보내기"
        >
          <Send :size="16" aria-hidden="true" />
        </button>
      </div>

      <label class="chat-consent">
        <input type="checkbox" v-model="confirmed" :disabled="busy" />
        <span>개인정보를 확인했고, 이 기록과 질문을 외부 AI에 보내 대화를 저장하는 데 동의해요.</span>
      </label>
    </form>

    <p v-if="busy && !asking" class="chat-note" role="status">이전 대화를 불러오고 있어요.</p>
    <div v-if="error" class="rec-alert" role="alert">
      <span>{{ error }}</span>
      <button v-if="!blocked" type="button" class="btn-text" @click="send(false)">다시 불러오기</button>
    </div>
  </div>
</template>

<style scoped>
.chatbot-shell {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.chatbot-header {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}
.chatbot-avatar {
  width: 32px;
  height: 32px;
  border-radius: 999px;
  background: var(--ink-primary);
  color: #FFFFFF;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  margin-top: 2px;
}
.chatbot-title-row {
  display: flex;
  align-items: center;
  gap: 7px;
}
.chatbot-live-dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
  background: #22C55E;
}
.chatbot-sub {
  margin: 4px 0 0;
  font-size: 13px;
  line-height: 1.45;
  color: var(--ink-muted);
}
.chatbot-messages {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 6px 0;
}
.chat-msg {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-width: 90%;
}
.chat-msg.is-user {
  align-self: flex-end;
  align-items: flex-end;
}
.chat-msg.is-ai {
  align-self: flex-start;
  align-items: flex-start;
}
.chat-sender {
  font-size: 11px;
  font-weight: 700;
  color: var(--ink-muted);
  padding: 0 2px;
}
.chat-bubble-box {
  padding: 11px 14px;
  font-size: 14px;
  line-height: 1.58;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.chat-bubble-box.is-ai {
  background: var(--surface-subtle);
  color: var(--ink-primary);
  border-radius: 4px 16px 16px 16px;
}
.chat-bubble-box.is-user {
  background: var(--ink-primary);
  color: #FFFFFF;
  border-radius: 16px 4px 16px 16px;
}
.chat-bubble-box.is-typing {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 14px 16px;
}
.chat-bubble-box.is-typing span {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--ink-muted);
  animation: chatPulse 1.2s ease-in-out infinite;
}
.chat-bubble-box.is-typing span:nth-child(2) { animation-delay: 0.2s; }
.chat-bubble-box.is-typing span:nth-child(3) { animation-delay: 0.4s; }
@keyframes chatPulse {
  0%, 80%, 100% { opacity: 0.3; transform: translateY(0); }
  40% { opacity: 1; transform: translateY(-2px); }
}

.chat-suggestions {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
  margin-top: 6px;
}
.suggestion-btn {
  border: 1px solid var(--hairline);
  background: #FFFFFF;
  color: var(--ink-primary);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  padding: 8px 12px;
  border-radius: 999px;
  text-align: left;
  cursor: pointer;
  transition: background 0.15s ease, border-color 0.15s ease;
}
.suggestion-btn:hover:not(:disabled) {
  background: var(--surface-subtle);
  border-color: rgba(20, 20, 22, 0.22);
}

.chatbot-composer {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-top: 12px;
  border-top: 1px solid var(--hairline);
}
.composer-row {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  padding: 6px 6px 6px 14px;
  border: 1px solid rgba(20, 20, 22, 0.14);
  border-radius: 22px;
  background: #FFFFFF;
}
.composer-row:focus-within {
  border-color: var(--ink-primary);
}
.composer-input {
  flex: 1;
  border: none;
  background: transparent;
  padding: 7px 0;
  font-family: inherit;
  font-size: 14px;
  line-height: 1.5;
  color: var(--ink-primary);
  resize: none;
  outline: none;
  min-height: 36px;
}
.composer-send {
  width: 38px;
  height: 38px;
  border-radius: 999px;
  border: none;
  background: var(--ink-primary);
  color: #FFFFFF;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  cursor: pointer;
  transition: opacity 0.15s ease;
}
.composer-send:disabled {
  opacity: 0.28;
  cursor: not-allowed;
}
.chat-consent {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 2px 2px 0;
  font-size: 12px;
  line-height: 1.45;
  color: var(--ink-muted);
  cursor: pointer;
}
.chat-consent input {
  width: 15px;
  height: 15px;
  margin-top: 2px;
  accent-color: var(--ink-primary);
  flex-shrink: 0;
}
.chat-note {
  margin: 0;
  font-size: 13px;
  color: var(--ink-muted);
  line-height: 1.5;
}
.hint-wrap {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
</style>
