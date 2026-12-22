<script setup>
import { ref, watch } from 'vue'
const props = defineProps({ api: Function, path: String })
const history = ref([])
const question = ref('')
const confirmed = ref(false)
const busy = ref(false)
const ready = ref(false)
const error = ref('')
let token = crypto.randomUUID()
watch(question, () => { token = crypto.randomUUID(); confirmed.value = false })

async function send(ask) {
  if (busy.value || (ask && (!ready.value || !confirmed.value || !question.value.trim()))) return
  busy.value = true
  error.value = ''
  try {
    history.value = await props.api(props.path + '/chat', ask ? {
      method: 'POST', body: { text: question.value.trim(), turnKey: token, confirmed: true }, timeout: 50000,
    } : {})
    ready.value = true
    if (ask) question.value = ''
  } catch {
    error.value = '대화를 확인하지 못했어요. 잠시 후 다시 시도해 주세요.'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <details @toggle="!ready && $event.target.open && send(false)">
    <summary>이 상황에서 어떻게 답하면 좋을까요?</summary>
    <p>추가 답변은 참고용이며 기존 판정은 유지돼요.</p>
    <p v-for="line in history" :key="line.seq" class="reply">
      <strong>{{ line.role === 'USER' ? '나' : 'AI' }}</strong> {{ line.content }}
    </p>
    <form v-if="ready" @submit.prevent="send(true)">
      <textarea v-model="question" :disabled="busy" maxlength="500" required aria-label="이 기록에 추가 질문"
        placeholder="개인정보를 제외하고 질문해 주세요." />
      <label class="check"><input type="checkbox" v-model="confirmed" :disabled="busy">
        개인정보를 확인했어요. 검토한 대본, 결과, 최근 대화와 질문을 외부 AI에 보내고 대화를 저장하는 데 동의해요.</label>
      <button :disabled="busy || !question.trim() || !confirmed">질문 보내기</button>
    </form>
    <p v-if="busy" role="status">대화를 확인하고 있어요.</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <button v-if="error" type="button" @click="send(false)">대화 다시 불러오기</button>
  </details>
</template>
<style scoped>
.reply { white-space: pre-wrap; overflow-wrap: anywhere; }
summary { cursor: pointer; font-weight: 700; padding-block: 1rem; }
textarea { width: 100%; }
</style>
