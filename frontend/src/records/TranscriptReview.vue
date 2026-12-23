<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { privacyHints } from './privacy.js'
import {
  canMergeNext, draftTurns, insertManualTurn, lengthWarning, maxTurns, mergeNext,
  maskAllOccurrences, maskSelection, overlapsMaskToken, undoBatchMask, undoMask, separateSpeech, overlapsPrevious,
  evidenceWarning, removeTurn, restoreTurn, reviewBody, reviewMetrics, splitAt, supplementBody, unchanged,
} from './review.js'
import { clock } from './capture.js'

const props = defineProps({
  transcript: { type: Object, required: true },
  busy: Boolean,
  hasAudio: Boolean,
  playbackError: String,
  mode: { type: String, default: 'initial' },
})
const emit = defineEmits(['confirm', 'discard', 'cancel', 'listen'])
const isSupplement = computed(() => props.mode === 'supplement')
const turns = ref(draftTurns(props.transcript.utterances))
const employee = ref(props.transcript.employeeSpeaker || '')
const self = ref(props.transcript.userSpeaker || '')
const context = ref(props.transcript.contextRedacted ?? '')
const visibleHints = ref(10)
const candidates = computed(() => [...turns.value.map(t => t.redactedText), context.value]
  .flatMap((text, index) => privacyHints(text).map(h => ({ ...h, index }))))

function hideCandidate({ index, start, end, value }) {
  const turn = turns.value[index]
  const text = turn ? turn.redactedText : context.value
  if (text.slice(start, end) !== value || props.busy) return
  if (text.length + 4 - value.length > 2000 || metrics.value.totalChars + 4 - value.length > metrics.value.maxTotal) {
    tip.value = '가리기 후 글자 수 한도를 넘어요.'
    return
  }
  clearBatchNotice()
  if (turn) maskSelection(history.value, turn, start, end)
  else context.value = text.slice(0, start) + '[가림]' + text.slice(end)
  checked.value = false
}

const checked = ref(false)
const tip = ref('')
const requestKey = ref(crypto.randomUUID())
const metrics = computed(() => reviewMetrics(context.value, turns.value))
const warning = computed(() => lengthWarning(context.value, turns.value) || evidenceWarning(turns.value))
const noChange = computed(() => isSupplement.value &&
  unchanged(props.transcript, employee.value, self.value, context.value, turns.value))
const body = computed(() => isSupplement.value
  ? supplementBody(props.transcript.baseVersion, employee.value, self.value, context.value, turns.value, props.transcript)
  : reviewBody(employee.value, self.value, context.value, turns.value))
watch(body, () => {
  checked.value = false
  requestKey.value = crypto.randomUUID()
})
const history = ref(new Map())
const lastBatch = ref(null)
const batchNotice = ref('')
const deletedTurns = ref([])
const active = ref(null)
const fields = new Map()
let selection = null
let pendingSelection = null
const listening = ref(null)

function remember(event, turn) {
  const el = event.target
  if (document.activeElement !== el || el.value !== turn.redactedText) return
  const start = el.selectionStart, end = el.selectionEnd
  if (event.type === 'touchend' && start === end && selection?.id === turn.id && selection.start !== selection.end) return
  selection = { id: turn.id, start, end }
}

function prepare(turn) {
  const field = fields.get(turn.id)
  if (document.activeElement === field && field.selectionStart !== field.selectionEnd) {
    selection = { id: turn.id, start: field.selectionStart, end: field.selectionEnd }
  }
  pendingSelection = selection?.id === turn.id ? selection : null
}

function clearBatchNotice() {
  pendingSelection = selection = null
  lastBatch.value = null
  batchNotice.value = ''
}

function submitForm() {
  if (!body.value || !checked.value || props.busy) return
  emit('confirm', isSupplement.value ? { body: body.value, key: requestKey.value } : body.value)
}

function markEdited(turn) {
  clearBatchNotice()
  history.value.delete(turn.id)
  if (turn.origin !== 'MANUAL') turn.origin = 'CORRECTED'
}

function addTurn(index) {
  clearBatchNotice()
  const neighbor = index === 0 ? turns.value[0]?.speaker : turns.value[index - 1]?.speaker
  if (insertManualTurn(turns.value, index, neighbor === 'A' ? 'B' : 'A')) {
    const id = turns.value[index].id
    nextTick(() => fields.get(id)?.focus())
  }
}

function deleteTurn(index) {
  clearBatchNotice()
  const target = turns.value[index]
  if (!target || turns.value.length <= 1) return
  history.value.delete(target.id)
  const removed = removeTurn(turns.value, index)
  if (removed) {
    deletedTurns.value = [...deletedTurns.value.slice(-9), removed]
  }
}

function undoDeleteTurn() {
  clearBatchNotice()
  const stack = deletedTurns.value
  if (!stack.length) return
  const last = stack[stack.length - 1]
  if (restoreTurn(turns.value, last)) {
    deletedTurns.value = stack.slice(0, -1)
    checked.value = false
    nextTick(() => fields.get(last.turn.id)?.focus())
  }
}

function undoLastBatch() {
  if (!lastBatch.value) return
  const { restoredTurns, restoredContext, nextContext } = undoBatchMask(
    history.value, turns.value, lastBatch.value, context.value,
  )
  if (restoredContext) context.value = nextContext
  if (restoredTurns || restoredContext) checked.value = false
  clearBatchNotice()
}

function undoShortcut(event, turn, index) {
  if ((event.ctrlKey || event.metaKey) && !event.shiftKey && event.key.toLowerCase() === 'z'
      && history.value.has(turn.id) && !event.isComposing) {
    event.preventDefault()
    edit('undo', index)
  }
}

function edit(action, index) {
  const turn = turns.value[index]
  const field = fields.get(turn.id)
  active.value = turn.id
  tip.value = ''
  const saved = pendingSelection?.id === turn.id ? pendingSelection : (selection?.id === turn.id ? selection : null)
  const start = field?.selectionStart !== field?.selectionEnd ? field?.selectionStart : (saved?.start ?? field?.selectionStart)
  const end = field?.selectionStart !== field?.selectionEnd ? field?.selectionEnd : (saved?.end ?? field?.selectionEnd)
  const next = turns.value[index + 1]
  if (action === 'mask') {
    clearBatchNotice()
    if (!maskSelection(history.value, turn, start, end)) tip.value = '가릴 글자를 먼저 선택해 주세요.'
    else nextTick(() => {
      field.focus()
      field.setSelectionRange(start + 4, start + 4)
    })
  } else if (action === 'maskAll') {
    if (!Number.isInteger(start) || !Number.isInteger(end) || start >= end) {
      tip.value = '가릴 글자를 먼저 선택해 주세요.'
      return
    }
    if (overlapsMaskToken(turn.redactedText, start, end)) {
      tip.value = '이미 가린 표시는 일괄 가리기할 수 없어요.'
      return
    }
    const selected = turn.redactedText.slice(start, end)
    const outcome = maskAllOccurrences(history.value, turns.value, selected, context.value)
    if (!outcome.ok) {
      tip.value = outcome.reason === 'SHORT'
        ? '같은 문구 모두 가리기는 2글자 이상 선택해 주세요.'
        : outcome.reason === 'ALREADY_MASKED'
          ? '이미 가린 표시는 일괄 가리기할 수 없어요.'
          : outcome.reason === 'TOO_LONG'
            ? '일괄 가리기 후 글자 수 한도를 넘어 적용하지 않았어요.'
            : '가릴 문구를 찾지 못했어요.'
      return
    }
    context.value = outcome.nextContext
    lastBatch.value = outcome.batch
    batchNotice.value = outcome.affectedTurns === 0 && outcome.contextHits > 0
      ? `상황 설명 ${outcome.contextHits}곳을 가렸어요.`
      : outcome.contextHits > 0
        ? `발언 ${outcome.affectedTurns}곳(${outcome.turnHits}회)과 상황 설명 ${outcome.contextHits}곳을 한꺼번에 가렸어요.`
        : `발언 ${outcome.affectedTurns}곳(총 ${outcome.turnHits}회)을 한꺼번에 가렸어요.`
    checked.value = false
  } else if (action === 'undo') {
    clearBatchNotice()
    undoMask(history.value, turn)
    checked.value = false
  } else if (action === 'merge') {
    clearBatchNotice()
    if (!canMergeNext(turns.value, index)) {
      tip.value = turn.speaker !== next?.speaker || !turn.speaker
        ? '같은 사람이 말한 내용이면 두 발언의 화자를 같게 바꾼 뒤 합쳐 주세요.'
        : '직접 추가한 발언과 녹취 발언은 출처가 달라 합칠 수 없어요.'
    } else if (!mergeNext(turns.value, index)) {
      tip.value = '합친 발언이 2,000자를 넘어요.'
    } else {
      history.value.delete(turn.id)
      history.value.delete(next.id)
    }
  } else {
    clearBatchNotice()
    const overlap = action === 'overlap'
    const ok = overlap ? separateSpeech(turns.value, index, start, end) : splitAt(turns.value, index, start)
    if (ok) {
      history.value.delete(turn.id)
      const added = turns.value[index] === turn ? turns.value[index + 1] : turns.value[index]
      nextTick(() => fields.get(added.id)?.focus())
    } else {
      tip.value = overlap ? '화자를 정하고 상대방이 말한 부분만 선택해 주세요.' : '문장 중간에 커서를 놓아 주세요.'
    }
  }
}
</script>

<template>
  <form @submit.prevent="submitForm">
    <fieldset class="review-form" :disabled="busy">
      <legend style="font-size: 18px; font-weight: 800; margin-bottom: 6px">
        {{ isSupplement ? '빠진 맥락과 발언을 보완해 주세요' : '누가 어떤 말을 했나요?' }}
      </legend>
      <p class="page-desc" style="margin-bottom: 4px">
        <template v-if="isSupplement">
          추측보다는 실제로 오간 말이나 눈에 보인 사실만 적어 주세요. 이름·연락처 같은 개인정보는 직접 가려 주세요.
        </template>
        <template v-else>
          잘못 옮겨진 부분을 고치고, 이름·전화번호·주소처럼 민감한 정보는 드래그해서 직접 가려 주세요.
        </template>
      </p>

      <div class="roles-grid">
        <label>직원 화자
          <select v-model="employee" required aria-label="직원 화자">
            <option value="" disabled>선택</option>
            <option>A</option>
            <option>B</option>
          </select>
        </label>
        <label>고객 화자
          <strong style="line-height: 40px; font-size: 14px">
            {{ employee ? (employee === 'A' ? 'B' : 'A') : '자동 지정' }}
          </strong>
        </label>
        <label>본인(나)
          <select v-model="self" required aria-label="본인 화자">
            <option value="" disabled>선택</option>
            <option>A</option>
            <option>B</option>
          </select>
        </label>
      </div>

      <div class="section-kicker" style="margin-bottom: 0">
        <span class="tabular-nums" role="status">
          발언 {{ metrics.turnCount.toLocaleString('ko-KR') }} / {{ metrics.maxTurns.toLocaleString('ko-KR') }}개 ·
          전체 {{ metrics.totalChars.toLocaleString('ko-KR') }} / {{ metrics.maxTotal.toLocaleString('ko-KR') }}자
        </span>
        <button type="button" class="tool-chip" :disabled="turns.length >= maxTurns" @click="addTurn(0)">
          + 맨 앞에 추가
        </button>
      </div>

      <div v-if="batchNotice" class="undo-banner" role="status">
        <span>{{ batchNotice }}</span>
        <button type="button" class="tool-chip" @click="undoLastBatch">일괄 가리기 되돌리기</button>
      </div>
      <div v-if="deletedTurns.length" class="undo-banner" role="status">
        <span>삭제한 발언 {{ deletedTurns.length }}개를 되돌릴 수 있어요.</span>
        <button type="button" class="tool-chip" :disabled="turns.length >= maxTurns" @click="undoDeleteTurn">
          삭제 되돌리기
        </button>
      </div>

      <div>
        <div v-for="(turn, i) in turns" :key="turn.id" class="turn-item">
          <div class="turn-head">
            <select v-model="turn.speaker" :aria-label="(i + 1) + '번 화자'" @change="markEdited(turn)">
              <option value="" disabled>화자 선택</option>
              <option value="A">화자 A</option>
              <option value="B">화자 B</option>
            </select>
            <strong>
              {{ employee && turn.speaker ? (turn.speaker === employee ? '직원' : '고객') : '' }}
              {{ self && turn.speaker === self ? ' · 나' : '' }}
              {{ turn.origin === 'MANUAL' ? ' · 직접 추가' : '' }}
            </strong>
            <span v-if="overlapsPrevious(turns, i)" style="color: var(--status-warn-ink)">앞 발언과 시간이 겹쳐요 · 원음 확인</span>
            <span class="tabular-nums" style="margin-left: auto">
              <template v-if="turn.startMs != null">{{ clock(turn.startMs) }} · </template>
              {{ turn.redactedText.length.toLocaleString('ko-KR') }}자
            </span>
          </div>

          <textarea
            v-model="turn.redactedText"
            class="turn-textarea"
            :aria-label="(i + 1) + '번 발언'"
            maxlength="2000"
            required
            :ref="el => el ? fields.set(turn.id, el) : fields.delete(turn.id)"
            rows="2"
            @focus="remember($event, turn)"
            @select="remember($event, turn)"
            @selectionchange="remember($event, turn)"
            @touchend="remember($event, turn)"
            @keyup="remember($event, turn)"
            @pointerdown="selection = pendingSelection = null"
            @keydown="undoShortcut($event, turn, i)"
            @input="markEdited(turn); tip = ''"
          />

          <div class="edit-tools">
            <button type="button" class="tool-chip" @pointerdown.prevent="prepare(turn)" @mousedown.prevent @click="edit('mask', i)">선택 가리기</button>
            <button type="button" class="tool-chip" @pointerdown.prevent="prepare(turn)" @mousedown.prevent @click="edit('maskAll', i)">같은 문구 모두 가리기</button>
            <button type="button" class="tool-chip" :disabled="turns.length >= maxTurns" @pointerdown.prevent="prepare(turn)" @mousedown.prevent @click="edit('split', i)">나누기</button>
            <button v-if="history.has(turn.id)" type="button" class="tool-chip" @click="edit('undo', i)">가리기 되돌리기</button>
            <button v-if="hasAudio && turn.startMs != null" type="button" class="tool-chip" @click="listening = turn.id; emit('listen', turn.startMs)">여기부터 듣기</button>
            <button type="button" class="tool-chip" :disabled="turns.length >= maxTurns" @pointerdown.prevent="prepare(turn)" @mousedown.prevent @click="edit('overlap', i)">다른 화자로 분리</button>
            <button v-if="i + 1 < turns.length" type="button" class="tool-chip" @click="edit('merge', i)">다음과 합치기</button>
            <button
              type="button"
              class="tool-chip"
              :disabled="turns.length >= maxTurns"
              :aria-label="(i + 1) + '번 뒤에 발언 추가'"
              @click="addTurn(i + 1)"
            >
              뒤에 추가
            </button>
            <button
              v-if="turns.length > 1"
              type="button"
              class="tool-chip"
              :aria-label="(turn.origin === 'MANUAL' ? '추가 발언 지우기' : '발언 삭제') + ' (' + (i + 1) + '번)'"
              @click="deleteTurn(i)"
            >
              {{ turn.origin === 'MANUAL' ? '추가 발언 지우기' : '삭제' }}
            </button>
          </div>
          <p v-if="listening === turn.id && playbackError" role="alert" class="rec-alert">{{ playbackError }}</p>
          <p v-if="active === turn.id && tip" role="status" class="rec-alert">{{ tip }}</p>
        </div>
      </div>

      <div class="section-block" style="padding-bottom: 0">
        <div class="section-kicker">
          <span>상황 설명 (선택)</span>
          <span class="tabular-nums">{{ metrics.contextChars.toLocaleString('ko-KR') }} / 2,000자</span>
        </div>
        <textarea
          v-model="context"
          class="turn-textarea"
          rows="2"
          maxlength="2000"
          @input="clearBatchNotice()"
          :placeholder="isSupplement ? '추측을 빼고 관찰한 사실만 적어 주세요. 개인정보는 제외해 주세요.' : '개인정보를 제외하고 필요한 맥락만 적어 주세요.'"
        />
      </div>

      <!-- 개인정보 후보 감지 (#55) -->
      <section v-if="candidates.length" class="section-block" style="padding-bottom: 0">
        <p class="page-desc" style="margin-bottom: 10px">
          개인정보로 보이는 곳이 {{ candidates.length }}개 있어요. 가릴 부분만 선택해 주세요. 놓친 곳이 있을 수 있어요.
        </p>
        <div class="edit-tools">
          <button
            v-for="h in candidates.slice(0, visibleHints)"
            :key="h.index + '-' + h.start + h.kind"
            type="button"
            class="tool-chip"
            @click="hideCandidate(h)"
          >
            {{ h.index === turns.length ? '상황 설명' : (h.index + 1) + '번 발언' }} · {{ h.kind }} {{ h.value }} 가리기
          </button>
          <button v-if="candidates.length > visibleHints" type="button" class="tool-chip" @click="visibleHints += 10">
            후보 더 보기
          </button>
        </div>
      </section>

      <p v-if="warning" class="rec-alert" role="alert">{{ warning }}</p>
      <p v-else-if="noChange" class="banner-notice" role="status">발언, 화자 또는 상황 설명을 수정하면 보완할 수 있어요.</p>
      <p v-else-if="!body" class="banner-notice">직원과 본인을 지정하고 A와 B의 발언을 모두 확인해 주세요. 빈 발언은 남길 수 없어요.</p>

      <label class="consent-check">
        <input type="checkbox" v-model="checked" :disabled="!body" />
        <span>
          화자와 개인정보 가림을 확인했어요.
          {{ isSupplement ? '보완한 대본과 상황 설명을 외부 AI에 보내 다시 분석하는 데 동의해요.' : '검토한 대본과 상황 설명을 외부 AI에 보내 분석하는 데 동의해요.' }}
        </span>
      </label>

      <button type="submit" class="btn-grad" :disabled="!body || !checked || busy">
        {{ isSupplement ? '보완 완료하고 다시 분석하기' : '검토 완료하고 분석하기' }}
      </button>

      <div class="action-row" style="justify-content: center">
        <button v-if="isSupplement" type="button" class="btn-text" @click="emit('cancel')">보완 취소</button>
        <button v-else type="button" class="btn-text" @click="emit('discard')">기록 전체 폐기</button>
      </div>
    </fieldset>
  </form>
</template>
