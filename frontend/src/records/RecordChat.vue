<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { privacyHints, maskHint } from './privacy.js'
const emit = defineEmits(['sending'])
const props = defineProps({ blocked: Boolean, api: Function, path: String })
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

onBeforeUnmount(() => {
  if (asking.value && busy.value) emit('sending', false)
})
</script>

<template>
  <details @toggle="!ready && $event.target.open && send(false)">
    <summary>이 상황에서 어떻게 답하면 좋을까요?</summary>
    <p>추가 답변은 참고용이며 기존 판정은 유지돼요.</p>
    <button v-if="history[0]?.seq > 1" type="button" :disabled="busy || blocked" @click="send(false, true)">이전 대화 보기</button>
    <p v-for="line in history" :key="line.seq" class="reply">
      <strong>{{ line.role === 'USER' ? '나' : 'AI' }}</strong> {{ line.content }}
    </p>
    <form v-if="ready" v-show="!blocked" @submit.prevent="send(true)">
      <textarea v-model="question" :disabled="busy" maxlength="500" required aria-label="이 기록에 추가 질문"
        placeholder="개인정보를 제외하고 질문해 주세요." />
      <p v-if="hints.length" role="status">개인정보일 수 있는 부분이 있어요. 가릴 항목을 선택해 주세요.</p>
      <div v-if="hints.length" class="candidates">
        <button v-for="hint in hints" :key="hint.kind + hint.start" type="button" class="secondary"
          :disabled="busy" @click="question = maskHint(question, hint)">
          {{ hint.kind }} · {{ hint.value }} 가리기
        </button>
      </div>
      <p v-if="question.length > 500" role="alert">가린 문구를 포함해 500자 이내로 줄여 주세요.</p>
      <label class="check"><input type="checkbox" v-model="confirmed" :disabled="busy">
        개인정보를 확인했어요. 검토한 대본, 결과, 최근 대화와 질문을 외부 AI에 보내고 대화를 저장하는 데 동의해요.</label>
      <button :disabled="busy || question.length > 500 || !question.trim() || !confirmed">질문 보내기</button>
    </form>
    <p v-if="busy" role="status">{{ asking ? '답변을 기다리고 있어요. 최대 50초 정도 걸릴 수 있어요.' : '대화를 확인하고 있어요.' }}</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <button v-if="error && !blocked" type="button" @click="send(false)">대화 다시 불러오기</button>
  </details>
</template>
<style scoped>
.reply { white-space: pre-wrap; overflow-wrap: anywhere; }
summary { cursor: pointer; font-weight: 700; padding-block: 1rem; }
textarea { width: 100%; }
.candidates { display: flex; gap: 8px; flex-wrap: wrap; }
.candidates button { min-height: 44px; max-width: 100%; overflow-wrap: anywhere; white-space: normal; }
</style>
