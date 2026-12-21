<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import {
  canMergeNext, draftTurns, insertManualTurn, lengthWarning, maxTurns, mergeNext, redact,
  reviewBody, splitAt, supplementBody, unchanged,
} from './review.js'
import { clock } from './capture.js'

const props = defineProps({
  transcript: { type: Object, required: true },
  busy: Boolean,
  mode: { type: String, default: 'initial' },
})
const emit = defineEmits(['confirm', 'discard', 'cancel'])
const isSupplement = computed(() => props.mode === 'supplement')
const turns = ref(draftTurns(props.transcript.utterances))
const employee = ref(props.transcript.employeeSpeaker || '')
const self = ref(props.transcript.userSpeaker || '')
const context = ref(props.transcript.contextRedacted ?? '')
const checked = ref(false)
const tip = ref('')
const requestKey = ref(crypto.randomUUID())
const warning = computed(() => lengthWarning(context.value, turns.value))
const noChange = computed(() => isSupplement.value &&
  unchanged(props.transcript, employee.value, self.value, context.value, turns.value))
const body = computed(() => isSupplement.value
  ? supplementBody(props.transcript.baseVersion, employee.value, self.value, context.value, turns.value, props.transcript)
  : reviewBody(employee.value, self.value, context.value, turns.value))
watch(body, () => {
  checked.value = false
  requestKey.value = crypto.randomUUID()
})
const fields = new Map()

function submitForm() {
  if (!body.value || !checked.value || props.busy) return
  emit('confirm', isSupplement.value ? { body: body.value, key: requestKey.value } : body.value)
}

function markEdited(turn) {
  if (turn.origin !== 'MANUAL') turn.origin = 'CORRECTED'
}

function addTurn(index) {
  if (insertManualTurn(turns.value, index, employee.value || 'A')) {
    const id = turns.value[index].id
    nextTick(() => fields.get(id)?.focus())
  }
}

function removeManualTurn(index) {
  if (turns.value[index]?.origin === 'MANUAL' && turns.value.length > 2) {
    turns.value.splice(index, 1)
  }
}

function edit(action, index) {
  const turn = turns.value[index]
  const field = fields.get(turn.id)
  tip.value = ''
  if (action === 'mask' && !redact(turn, field?.selectionStart, field?.selectionEnd)) {
    tip.value = '가릴 글자만 선택한 뒤 ‘선택 가리기’를 눌러 주세요.'
    field?.focus()
  } else if (action === 'split' && !splitAt(turns.value, index, field?.selectionStart)) {
    tip.value = '문장을 나눌 위치에 커서를 놓고 다시 눌러 주세요.'
    field?.focus()
  } else if (action === 'merge' && !mergeNext(turns.value, index)) {
    tip.value = '같은 화자·같은 출처(녹취 또는 직접 추가)의 다음 발언과 2,000자 이내로 합칠 수 있어요.'
  }
}
</script>

<template>
  <form @submit.prevent="submitForm">
    <fieldset class="review" :disabled="busy">
      <legend>{{ isSupplement ? '빠진 맥락과 발언을 보완해 주세요' : '누가 어떤 말을 했나요?' }}</legend>
      <p v-if="isSupplement">실제 발언과 관찰한 사실만 적어 주세요. 추측은 제외하고, 이름·전화번호·주소 등 개인정보는 직접 가려 주세요. 원본 녹음은 바뀌지 않아요.</p>
      <p v-else>녹음과 다른 부분을 고치고 이름, 전화번호, 주소 등은 직접 가려 주세요. 잘못 나뉜 발언은 커서 위치에서 나눌 수 있어요.</p>
      <div class="roles">
        <label>직원
          <select v-model="employee" required aria-label="직원 화자">
            <option value="" disabled>선택</option><option>A</option><option>B</option>
          </select>
        </label>
        <label>고객<strong>{{ employee ? (employee === 'A' ? 'B' : 'A') : '자동 지정' }}</strong></label>
        <label>나
          <select v-model="self" required aria-label="본인 화자">
            <option value="" disabled>선택</option><option>A</option><option>B</option>
          </select>
        </label>
      </div>
      <div v-for="(turn, i) in turns" :key="turn.id" class="turn">
        <div class="speaker-row">
          <select v-model="turn.speaker" :aria-label="(i + 1) + '번 화자'" @change="markEdited(turn)">
            <option value="" disabled>화자 선택</option><option value="A">화자 A</option><option value="B">화자 B</option>
          </select>
          <small>{{ employee && turn.speaker ? (turn.speaker === employee ? '직원' : '고객') : '' }}
            {{ self && turn.speaker === self ? ' · 나' : '' }}
            {{ turn.origin === 'MANUAL' ? ' · 직접 추가' : '' }}</small>
          <small v-if="turn.startMs != null" class="stamp">{{ clock(turn.startMs) }}</small>
        </div>
        <textarea v-model="turn.redactedText" :aria-label="(i + 1) + '번 발언'" maxlength="2000" required
          :ref="el => el ? fields.set(turn.id, el) : fields.delete(turn.id)"
          rows="2" @input="markEdited(turn); tip = ''" />
        <div class="edit-tools">
          <button type="button" @mousedown.prevent @click="edit('mask', i)">선택 가리기</button>
          <button type="button" :disabled="turns.length >= maxTurns" @mousedown.prevent @click="edit('split', i)">나누기</button>
          <button v-if="canMergeNext(turns, i)" type="button" @click="edit('merge', i)">다음과 합치기</button>
          <button v-if="isSupplement" type="button" :disabled="turns.length >= maxTurns"
            :aria-label="(i + 1) + '번 앞에 발언 추가'" @click="addTurn(i)">앞에 발언 추가</button>
          <button v-if="turn.origin === 'MANUAL' && turns.length > 2" type="button" @click="removeManualTurn(i)">추가 발언 지우기</button>
        </div>
      </div>
      <div v-if="isSupplement" class="edit-tools">
        <button type="button" :disabled="turns.length >= maxTurns" @click="addTurn(turns.length)">누락된 발언 추가</button>
      </div>
      <p v-if="tip" role="status" class="rec-alert">{{ tip }}</p>
      <label>상황 설명 <span class="optional">선택</span>
        <textarea v-model="context" rows="2" maxlength="2000"
          :placeholder="isSupplement ? '추측을 빼고 관찰한 사실만 적어 주세요. 개인정보는 제외해 주세요.' : '개인정보를 제외하고 필요한 맥락만 적어 주세요.'" />
      </label>
      <p v-if="warning" role="alert">{{ warning }}</p>
      <p v-else-if="noChange" role="status">발언, 화자 또는 상황 설명을 수정하면 보완할 수 있어요.</p>
      <p v-else-if="!body">직원과 본인을 지정하고 A와 B의 발언을 모두 확인해 주세요. 빈 발언은 남길 수 없어요.</p>
      <label class="check"><input type="checkbox" v-model="checked" :disabled="!body">
        화자와 개인정보 가림을 확인했어요. {{ isSupplement ? '보완한 대본과 상황 설명을 외부 AI에 보내 다시 분석하는 데 동의해요.' : '검토한 대본과 상황 설명을 외부 AI에 보내 분석하는 데 동의해요.' }}</label>
      <button class="wide" :disabled="!body || !checked || busy">
        {{ isSupplement ? '보완 완료하고 다시 분석하기' : '검토 완료하고 분석하기' }}
      </button>
      <button v-if="isSupplement" type="button" class="text-action" @click="emit('cancel')">보완 취소</button>
      <button v-else type="button" class="text-action" @click="emit('discard')">기록 전체 폐기</button>
    </fieldset>
  </form>
</template>
