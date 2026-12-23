<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { MessageCircle, Send } from 'lucide-vue-next'
import { privacyHints, maskHint } from './privacy.js'

const emit = defineEmits(['sending'])
const props = defineProps({ blocked: Boolean, api: Function, path: String, embedded: Boolean })
const history = ref([])
const question = ref('')
const confirmed = ref(false)
const hints = computed(() => privacyHints(question.value))
const asking = ref(false)
const busy = ref(false)
const ready = ref(false)
const error = ref('')
let token = crypto.randomUUID()
watch(question, () => { token = crypto.randomUUID(); confirmed.value = false }, { flush: 'sync' })

async function send(ask, older = false) {
  if (props.blocked || busy.value || (older && !history.value.length)
      || (ask && (!ready.value || !confirmed.value || question.value.length > 500 || !question.value.trim()))) return
  if (ask) emit('sending', true)
  asking.value = ask
  busy.value = true
  error.value = ''
  try {
    const cursor = older ? '?before=' + history.value[0].seq : ''
    const page = await props.api(props.path + '/chat' + cursor, ask ? {
      method: 'POST', body: { text: question.value.trim(), turnKey: token, confirmed: true }, timeout: 50000,
    } : {})
    // A second tab can advance beyond our current page. Reset to the latest contiguous window.
    const prior = history.value
    if (older) history.value = [...page, ...prior]
    else if (prior.length && page.length && page[0].seq <= prior.at(-1).seq + 1)
      history.value = [...prior.filter(line => line.seq < page[0].seq), ...page]
    else history.value = page
    ready.value = true
    if (ask) question.value = ''
  } catch {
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
  <div v-if="embedded" class="chat-panel">
    <div class="chat-body" style="padding-top: 0">
      <p class="chat-note">추가 답변은 참고용이며 기존 판정은 유지돼요.</p>

      <button
        v-if="history[0]?.seq > 1"
        type="button"
        class="btn-outline"
        :disabled="busy || blocked"
        @click="send(false, true)"
      >
        이전 대화 보기
      </button>

      <div v-if="history.length" class="chat-thread">
        <div
          v-for="line in history"
          :key="line.seq"
          class="chat-entry"
          :class="line.role === 'USER' ? 'is-user' : 'is-ai'"
        >
          <span class="chat-role">{{ line.role === 'USER' ? '나' : '진상규명 AI' }}</span>
          <p class="chat-text">{{ line.content }}</p>
        </div>
      </div>

      <form v-if="ready" v-show="!blocked" class="chat-form" @submit.prevent="send(true)">
        <textarea
          v-model="question"
          class="turn-textarea"
          rows="2"
          :disabled="busy"
          maxlength="500"
          required
          aria-label="이 기록에 추가 질문"
          placeholder="개인정보를 제외하고 궁금한 점을 물어보세요."
        />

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

        <label class="chat-consent">
          <input type="checkbox" v-model="confirmed" :disabled="busy" />
          <span>개인정보를 확인했어요. 검토한 대본, 결과, 최근 대화와 질문을 외부 AI에 보내고 대화를 저장하는 데 동의해요.</span>
        </label>

        <button
          type="submit"
          class="btn-grad"
          :disabled="busy || question.length > 500 || !question.trim() || !confirmed"
        >
          <Send :size="15" aria-hidden="true" />
          <span>{{ asking && busy ? '답변을 기다리고 있어요…' : '질문 보내기' }}</span>
        </button>
      </form>

      <p v-if="busy" class="chat-note" role="status">
        {{ asking ? '답변을 기다리고 있어요. 최대 50초 정도 걸릴 수 있어요.' : '이전 대화를 불러오고 있어요.' }}
      </p>
      <div v-if="error" class="rec-alert" role="alert">
        <span>{{ error }}</span>
        <button v-if="!blocked" type="button" class="btn-text" @click="send(false)">다시 불러오기</button>
      </div>
    </div>
  </div>

  <details v-else class="chat-panel" @toggle="!ready && $event.target.open && send(false)">
    <summary class="chat-summary">
      <MessageCircle :size="17" aria-hidden="true" />
      <span>이 상황에서 어떻게 답하면 좋을까요? (추가 질문)</span>
    </summary>

    <div class="chat-body">
      <p class="chat-note">추가 답변은 참고용이며 기존 판정은 유지돼요.</p>

      <button
        v-if="history[0]?.seq > 1"
        type="button"
        class="btn-outline"
        :disabled="busy || blocked"
        @click="send(false, true)"
      >
        이전 대화 보기
      </button>

      <div v-if="history.length" class="chat-thread">
        <div
          v-for="line in history"
          :key="line.seq"
          class="chat-bubble"
          :class="line.role === 'USER' ? 'is-user' : 'is-ai'"
        >
          <span class="chat-role">{{ line.role === 'USER' ? '나' : '진상규명 AI' }}</span>
          <p class="chat-text">{{ line.content }}</p>
        </div>
      </div>

      <form v-if="ready" v-show="!blocked" class="chat-form" @submit.prevent="send(true)">
        <textarea
          v-model="question"
          class="turn-textarea"
          rows="2"
          :disabled="busy"
          maxlength="500"
          required
          aria-label="이 기록에 추가 질문"
          placeholder="개인정보를 제외하고 궁금한 점을 물어보세요."
        />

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

        <label class="consent-check" style="margin: 4px 0">
          <input type="checkbox" v-model="confirmed" :disabled="busy" />
          <span>개인정보를 확인했어요. 검토한 대본, 결과, 최근 대화와 질문을 외부 AI에 보내고 대화를 저장하는 데 동의해요.</span>
        </label>

        <button
          type="submit"
          class="btn-grad"
          :disabled="busy || question.length > 500 || !question.trim() || !confirmed"
        >
          <Send :size="15" aria-hidden="true" />
          <span>{{ asking && busy ? '답변을 기다리고 있어요…' : '질문 보내기' }}</span>
        </button>
      </form>

      <p v-if="busy" class="chat-note" role="status">
        {{ asking ? '답변을 기다리고 있어요. 최대 50초 정도 걸릴 수 있어요.' : '이전 대화를 불러오고 있어요.' }}
      </p>
      <div v-if="error" class="rec-alert" role="alert">
        <span>{{ error }}</span>
        <button v-if="!blocked" type="button" class="btn-text" @click="send(false)">다시 불러오기</button>
      </div>
    </div>
  </details>
</template>

<style scoped>
.chat-panel {
  width: 100%;
}
.chat-summary {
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
.chat-summary::-webkit-details-marker {
  display: none;
}
.chat-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding-top: 12px;
}
.chat-note {
  margin: 0;
  font-size: 13px;
  color: var(--ink-muted);
  line-height: 1.5;
}
.chat-thread {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.chat-bubble {
  padding: 12px 15px;
  border-radius: 16px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.chat-bubble.is-user {
  background: var(--ink-primary);
  color: #FFFFFF;
  align-self: flex-end;
  max-width: 88%;
}
.chat-bubble.is-ai {
  background: var(--surface-subtle);
  color: var(--ink-primary);
  align-self: flex-start;
  max-width: 92%;
}
.chat-entry {
  padding: 12px 0;
  border-bottom: 1px solid var(--hairline);
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.chat-entry.is-user {
  padding-left: 12px;
  border-left: 2px solid var(--ink-primary);
}
.chat-consent {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 6px 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--ink-secondary);
  cursor: pointer;
}
.chat-consent input {
  width: 17px;
  height: 17px;
  margin-top: 2px;
  accent-color: var(--ink-primary);
  flex-shrink: 0;
}
.chat-role {
  font-size: 11px;
  font-weight: 700;
  opacity: 0.7;
}
.chat-text {
  margin: 0;
  font-size: 14px;
  line-height: 1.58;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.chat-form {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.hint-wrap {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
</style>
