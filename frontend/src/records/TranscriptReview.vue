<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import {
  ArrowLeft, ArrowLeftRight, ArrowRight, Check, ChevronDown, ChevronUp, EyeOff, Pencil, Play, Plus, Scissors, ShieldAlert, Trash2, Undo2,
} from 'lucide-vue-next'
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
const emit = defineEmits(['confirm', 'discard', 'cancel', 'listen', 'step-change'])
const isSupplement = computed(() => props.mode === 'supplement')
const turns = ref(draftTurns(props.transcript.utterances))
const employee = ref(props.transcript.employeeSpeaker || '')
const self = ref(props.transcript.userSpeaker || '')
const step = ref(props.mode === 'supplement' || (employee.value && self.value) ? 2 : 1)
watch(step, value => emit('step-change', value), { immediate: true })
const context = ref(props.transcript.contextRedacted ?? '')
const showContext = ref(Boolean((props.transcript.contextRedacted ?? '').trim()) || props.mode === 'supplement')
const visibleHints = ref(8)
const editingId = ref(null)

const candidates = computed(() => [...turns.value.map(t => t.redactedText), context.value]
  .flatMap((text, index) => privacyHints(text).map(h => ({ ...h, index }))))

const samplesBySpeaker = computed(() => {
  const map = { A: [], B: [] }
  for (const t of turns.value) {
    if ((t.speaker === 'A' || t.speaker === 'B') && map[t.speaker].length < 3 && t.redactedText?.trim()) {
      const clean = t.redactedText.trim()
      map[t.speaker].push(clean.length > 34 ? clean.slice(0, 34) + '…' : clean)
    }
    if (map.A.length >= 3 && map.B.length >= 3) break
  }
  return map
})

const customerSpeaker = computed(() => (employee.value === 'A' ? 'B' : employee.value === 'B' ? 'A' : ''))

function selectEmployee(speaker) {
  if (props.busy) return
  const prevSelfWasEmployee = employee.value && self.value === employee.value
  const prevSelfWasCustomer = employee.value && self.value === customerSpeaker.value
  employee.value = speaker
  if (prevSelfWasEmployee) self.value = speaker
  else if (prevSelfWasCustomer) self.value = speaker === 'A' ? 'B' : 'A'
}

function selectSelfRole(role) {
  if (props.busy) return
  if (employee.value) {
    self.value = role === 'EMPLOYEE' ? employee.value : customerSpeaker.value
  } else {
    self.value = role === 'EMPLOYEE' ? 'A' : 'B'
  }
}

function speakerDisplay(speaker) {
  if (!speaker) return '화자 선택'
  if (employee.value) {
    const role = speaker === employee.value ? '직원' : '고객'
    return self.value === speaker ? `${role}(나)` : role
  }
  return speaker === 'A' ? '화자 A' : '화자 B'
}

function toggleTurnSpeaker(turn) {
  if (props.busy) return
  turn.speaker = turn.speaker === 'A' ? 'B' : 'A'
  markEdited(turn)
}

function openEditor(turn) {
  if (props.busy) return
  editingId.value = turn.id
  active.value = turn.id
  tip.value = ''
  nextTick(() => {
    const el = fields.get(turn.id)
    if (el) el.focus()
  })
}

function closeEditor() {
  editingId.value = null
  tip.value = ''
}

function splitMaskTokens(text) {
  if (!text) return [{ text: '', masked: false }]
  return text.split(/(\[가림\])/g).filter(Boolean).map(part => ({
    text: part,
    masked: part === '[가림]',
  }))
}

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
    editingId.value = id
    active.value = id
    nextTick(() => fields.get(id)?.focus())
  }
}

function deleteTurn(index) {
  clearBatchNotice()
  const target = turns.value[index]
  if (!target || turns.value.length <= 1) return
  history.value.delete(target.id)
  if (editingId.value === target.id) editingId.value = null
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
    editingId.value = last.turn.id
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
    if (!maskSelection(history.value, turn, start, end)) tip.value = '가릴 글자를 먼저 드래그해 선택해 주세요.'
    else nextTick(() => {
      field?.focus()
      field?.setSelectionRange(start + 4, start + 4)
    })
  } else if (action === 'maskAll') {
    if (!Number.isInteger(start) || !Number.isInteger(end) || start >= end) {
      tip.value = '가릴 글자를 먼저 드래그해 선택해 주세요.'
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
      editingId.value = added.id
      active.value = added.id
      nextTick(() => fields.get(added.id)?.focus())
    } else {
      tip.value = overlap ? '화자를 정하고 상대방이 말한 부분만 드래그해 선택해 주세요.' : '나눌 위치에 커서를 놓아 주세요.'
    }
  }
}
</script>

<template>
  <form @submit.prevent="submitForm">
    <fieldset class="review-form" :disabled="busy">
      <!-- 1단계: 화자 역할 지정 전용 화면 -->
      <section v-if="step === 1" class="rv-role-section">
        <div class="rv-step-head">
          <span class="rv-step-pill">1 / 2단계 · 화자 역할 지정</span>
          <h2 class="section-heading">누가 직원이고, 나는 누구인가요?</h2>
          <p class="rv-step-desc">
            각 화자의 첫 발언을 보고 역할을 골라 주세요. 다음 화면에서 대본을 직원·고객으로 바로 보여드려요.
          </p>
        </div>

        <div class="rv-role-group" role="group" aria-label="직원 화자">
          <span class="rv-role-label">직원인 화자</span>
          <div class="rv-seg-grid">
            <button
              v-for="sp in ['A', 'B']"
              :key="sp"
              type="button"
              class="rv-seg-btn"
              :class="{ active: employee === sp }"
              :aria-pressed="employee === sp"
              @click="selectEmployee(sp)"
            >
              <span class="rv-seg-top">
                <span class="rv-sp-dot" :class="'is-' + sp" aria-hidden="true"></span>
                <strong>화자 {{ sp }}</strong>
                <Check v-if="employee === sp" :size="15" class="rv-seg-check" aria-hidden="true" />
              </span>
              <div v-if="samplesBySpeaker[sp].length" class="rv-seg-samples">
                <span v-for="(line, idx) in samplesBySpeaker[sp]" :key="idx" class="rv-seg-sample">
                  “{{ line }}”
                </span>
              </div>
            </button>
          </div>
        </div>

        <div class="rv-role-group" role="group" aria-label="본인 화자">
          <span class="rv-role-label">이 중 나는 누구인가요?</span>
          <div class="rv-seg-grid is-compact">
            <button
              type="button"
              class="rv-seg-btn is-compact"
              :class="{ active: employee ? self === employee : self === 'A' }"
              :aria-pressed="employee ? self === employee : self === 'A'"
              @click="selectSelfRole('EMPLOYEE')"
            >
              <strong>{{ employee ? '직원 (나)' : '화자 A (나)' }}</strong>
              <Check v-if="employee ? self === employee : self === 'A'" :size="15" class="rv-seg-check" aria-hidden="true" />
            </button>
            <button
              type="button"
              class="rv-seg-btn is-compact"
              :class="{ active: employee ? self === customerSpeaker : self === 'B' }"
              :aria-pressed="employee ? self === customerSpeaker : self === 'B'"
              @click="selectSelfRole('CUSTOMER')"
            >
              <strong>{{ employee ? '고객 (나)' : '화자 B (나)' }}</strong>
              <Check v-if="employee ? self === customerSpeaker : self === 'B'" :size="15" class="rv-seg-check" aria-hidden="true" />
            </button>
          </div>
        </div>

        <button
          type="button"
          class="btn-grad"
          style="margin-top: 8px"
          :disabled="!employee || !self"
          @click="step = 2"
        >
          <span>다음: 대본 확인하기</span>
          <ArrowRight :size="16" aria-hidden="true" />
        </button>

        <div class="action-row" style="justify-content: center; margin-top: 4px">
          <button v-if="isSupplement" type="button" class="btn-text" @click="emit('cancel')">보완 취소</button>
          <button v-else type="button" class="btn-text" @click="emit('discard')">기록 전체 폐기</button>
        </div>
      </section>

      <!-- 2단계: 대본 확인·수정·가리기 전용 화면 -->
      <template v-else>
        <div class="rv-step2-bar">
          <button type="button" class="rv-back-step-btn" @click="step = 1">
            <ArrowLeft :size="14" aria-hidden="true" />
            <span>화자 다시 고르기</span>
          </button>
          <span class="rv-role-summary">
            직원: 화자 {{ employee }} · 나: {{ self === employee ? '직원' : '고객' }}
          </span>
        </div>

      <!-- 개인정보 후보 감지 (대본 최상단 우선 노출) -->
      <section v-if="candidates.length" class="rv-privacy-banner">
        <div class="rv-privacy-head">
          <ShieldAlert :size="16" style="color: var(--status-warn-ink); flex-shrink: 0" aria-hidden="true" />
          <span>개인정보로 보이는 곳 <strong>{{ candidates.length }}개</strong>를 찾았어요. 눌러서 바로 가릴 수 있어요.</span>
        </div>
        <div class="rv-privacy-chips">
          <button
            v-for="h in candidates.slice(0, visibleHints)"
            :key="h.index + '-' + h.start + h.kind"
            type="button"
            class="rv-privacy-chip"
            @click="hideCandidate(h)"
          >
            <EyeOff :size="12" aria-hidden="true" />
            <span>{{ h.kind }} · {{ h.value }}</span>
          </button>
          <button v-if="candidates.length > visibleHints" type="button" class="rv-link-btn" @click="visibleHints += 10">
            +{{ candidates.length - visibleHints }}개 더 보기
          </button>
        </div>
      </section>

      <!-- 2단계: 대화 대본 확인 & 탭해서 수정 -->
      <section class="rv-turns-section">
        <div class="section-heading-row" style="margin-bottom: 6px">
          <h2 class="section-heading">대본을 확인하고 필요한 곳만 고치세요</h2>
          <span class="section-meta tabular-nums" role="status">
            {{ metrics.turnCount.toLocaleString('ko-KR') }}개 · {{ metrics.totalChars.toLocaleString('ko-KR') }}자
          </span>
        </div>
        <p class="rv-step-desc" style="margin-bottom: 12px">
          발언을 누르면 문장 수정·가리기·나누기 도구가 열려요. 화자 이름을 누르면 A↔B가 바로 바뀌어요.
        </p>

        <div class="rv-top-actions">
          <button type="button" class="rv-link-btn" :disabled="turns.length >= maxTurns" @click="addTurn(0)">
            <Plus :size="14" aria-hidden="true" />
            <span>맨 앞에 발언 추가</span>
          </button>
        </div>

        <div v-if="batchNotice" class="rv-undo-strip" role="status">
          <span>{{ batchNotice }}</span>
          <button type="button" class="rv-link-btn" @click="undoLastBatch">
            <Undo2 :size="13" aria-hidden="true" /> 되돌리기
          </button>
        </div>
        <div v-if="deletedTurns.length" class="rv-undo-strip" role="status">
          <span>삭제한 발언 {{ deletedTurns.length }}개를 되돌릴 수 있어요.</span>
          <button type="button" class="rv-link-btn" :disabled="turns.length >= maxTurns" @click="undoDeleteTurn">
            <Undo2 :size="13" aria-hidden="true" /> 삭제 되돌리기
          </button>
        </div>

        <div class="rv-turn-list">
          <div
            v-for="(turn, i) in turns"
            :key="turn.id"
            class="rv-turn"
            :class="{ 'is-editing': editingId === turn.id, 'is-missing-speaker': !turn.speaker }"
          >
            <div class="rv-turn-head">
              <button
                type="button"
                class="rv-speaker-toggle"
                :class="turn.speaker ? 'is-' + turn.speaker : 'is-empty'"
                :aria-label="(i + 1) + '번 화자 변경 (현재 ' + speakerDisplay(turn.speaker) + ')'"
                @click="toggleTurnSpeaker(turn)"
              >
                <span class="rv-sp-dot" :class="turn.speaker ? 'is-' + turn.speaker : ''" aria-hidden="true"></span>
                <span>{{ speakerDisplay(turn.speaker) }}</span>
                <ArrowLeftRight :size="11" class="rv-swap-icon" aria-hidden="true" />
              </button>

              <span v-if="turn.origin === 'MANUAL'" class="rv-origin-tag">직접 추가</span>
              <span v-else-if="turn.origin === 'CORRECTED'" class="rv-origin-tag">수정됨</span>
              <span v-if="overlapsPrevious(turns, i)" class="rv-overlap-tag">앞 발언과 겹침</span>

              <div class="rv-head-right">
                <button
                  v-if="hasAudio && turn.startMs != null"
                  type="button"
                  class="rv-icon-btn tabular-nums"
                  :aria-label="(i + 1) + '번 발언 듣기'"
                  @click="listening = turn.id; emit('listen', turn.startMs, turn.endMs)"
                >
                  <Play :size="11" aria-hidden="true" />
                  <span>{{ clock(turn.startMs) }}</span>
                </button>
                <button
                  v-if="editingId !== turn.id"
                  type="button"
                  class="rv-icon-btn"
                  :aria-label="(i + 1) + '번 발언 수정'"
                  @click="openEditor(turn)"
                >
                  <Pencil :size="12" aria-hidden="true" />
                  <span>수정</span>
                </button>
                <button
                  v-else
                  type="button"
                  class="rv-done-btn"
                  @click="closeEditor"
                >
                  완료
                </button>
              </div>
            </div>

            <!-- 읽기 모드: 깔끔한 일반 텍스트 (탭하면 바로 편집) -->
            <div
              v-if="editingId !== turn.id"
              class="rv-turn-read"
              role="button"
              tabindex="0"
              :aria-label="(i + 1) + '번 발언 편집 열기'"
              @click="openEditor(turn)"
              @keydown.enter.prevent="openEditor(turn)"
            >
              <template v-if="turn.redactedText">
                <template v-for="(part, idx) in splitMaskTokens(turn.redactedText)" :key="idx">
                  <span v-if="part.masked" class="rv-mask-token">[가림]</span>
                  <template v-else>{{ part.text }}</template>
                </template>
              </template>
              <span v-else class="rv-empty-placeholder">빈 발언이에요. 눌러서 내용을 입력하거나 삭제해 주세요.</span>
            </div>

            <!-- 편집 모드: 선택한 1개 발언에만 입력창 + 정돈된 도구바 표시 -->
            <div v-else class="rv-turn-editor">
              <textarea
                v-model="turn.redactedText"
                class="rv-textarea"
                :aria-label="(i + 1) + '번 발언'"
                maxlength="2000"
                required
                :ref="el => el ? fields.set(turn.id, el) : fields.delete(turn.id)"
                rows="3"
                @focus="remember($event, turn)"
                @select="remember($event, turn)"
                @selectionchange="remember($event, turn)"
                @touchend="remember($event, turn)"
                @keyup="remember($event, turn)"
                @pointerdown="selection = pendingSelection = null"
                @keydown="undoShortcut($event, turn, i)"
                @input="markEdited(turn); tip = ''"
              />

              <p class="rv-edit-guide">가릴 글자를 드래그하거나, 문장을 나눌 위치에 커서를 두세요.</p>

              <div class="rv-tool-row">
                <button type="button" class="rv-tool-btn is-primary" @pointerdown.prevent="prepare(turn)" @mousedown.prevent @click="edit('mask', i)">
                  <EyeOff :size="13" aria-hidden="true" />
                  <span>선택 가리기</span>
                </button>
                <button v-if="history.has(turn.id)" type="button" class="rv-tool-btn" @click="edit('undo', i)">
                  <Undo2 :size="13" aria-hidden="true" />
                  <span>가리기 되돌리기</span>
                </button>
                <button type="button" class="rv-tool-btn" :disabled="turns.length >= maxTurns" @pointerdown.prevent="prepare(turn)" @mousedown.prevent @click="edit('split', i)">
                  <Scissors :size="13" aria-hidden="true" />
                  <span>나누기</span>
                </button>
                <button type="button" class="rv-tool-btn" :disabled="turns.length >= maxTurns" @pointerdown.prevent="prepare(turn)" @mousedown.prevent @click="edit('overlap', i)">
                  <span>다른 화자로 분리</span>
                </button>
              </div>

              <div class="rv-subtool-row">
                <button v-if="i + 1 < turns.length" type="button" class="rv-link-btn" @click="edit('merge', i)">
                  다음과 합치기
                </button>
                <button
                  type="button"
                  class="rv-link-btn"
                  :disabled="turns.length >= maxTurns"
                  :aria-label="(i + 1) + '번 뒤에 발언 추가'"
                  @click="addTurn(i + 1)"
                >
                  <Plus :size="13" aria-hidden="true" /> 뒤에 추가
                </button>
                <button
                  v-if="turns.length > 1"
                  type="button"
                  class="rv-link-btn is-danger"
                  style="margin-left: auto"
                  :aria-label="(turn.origin === 'MANUAL' ? '추가 발언 지우기' : '발언 삭제') + ' (' + (i + 1) + '번)'"
                  @click="deleteTurn(i)"
                >
                  <Trash2 :size="13" aria-hidden="true" />
                  <span>{{ turn.origin === 'MANUAL' ? '지우기' : '삭제' }}</span>
                </button>
              </div>
            </div>

            <p v-if="listening === turn.id && playbackError" role="alert" class="rec-alert">{{ playbackError }}</p>
            <p v-if="active === turn.id && tip" role="status" class="rec-alert">{{ tip }}</p>
          </div>
        </div>
      </section>

      <!-- 상황 설명 (기본 접힘, 내용 있거나 보완 모드일 때 자동 열림) -->
      <section class="section-block" style="padding-bottom: 0">
        <button
          type="button"
          class="rv-context-toggle"
          :aria-expanded="showContext"
          @click="showContext = !showContext"
        >
          <span>상황 설명 추가하기 (선택)</span>
          <ChevronUp v-if="showContext" :size="16" aria-hidden="true" />
          <ChevronDown v-else :size="16" aria-hidden="true" />
        </button>

        <div v-if="showContext" style="margin-top: 10px">
          <textarea
            v-model="context"
            class="rv-textarea"
            rows="2"
            maxlength="2000"
            @input="clearBatchNotice()"
            :placeholder="isSupplement ? '추측을 빼고 관찰한 사실만 적어 주세요. 개인정보는 제외해 주세요.' : '말로 나오지 않은 앞뒤 상황이 있다면 짧게 적어 주세요. 개인정보는 제외해 주세요.'"
          />
          <span class="section-meta tabular-nums" style="display: block; text-align: right; margin-top: 4px">
            {{ metrics.contextChars.toLocaleString('ko-KR') }} / 2,000자
          </span>
        </div>
      </section>

      <p v-if="warning" class="rec-alert" role="alert">{{ warning }}</p>
      <p v-else-if="noChange" class="rv-notice-line" role="status">발언, 화자 또는 상황 설명을 수정하면 보완할 수 있어요.</p>
      <p v-else-if="!body" class="rv-notice-line">위에서 직원과 본인을 고르고, 빈 발언이 없는지 확인해 주세요.</p>

      <label class="rv-consent">
        <input type="checkbox" v-model="checked" :disabled="!body" />
        <span>
          화자와 개인정보 가림을 확인했어요.
          {{ isSupplement ? '보완한 대본과 상황 설명을 외부 AI에 보내 다시 분석하는 데 동의해요.' : '검토한 대본과 상황 설명을 외부 AI에 보내 분석하는 데 동의해요.' }}
        </span>
      </label>

      <button type="submit" class="btn-grad" :disabled="!body || !checked || busy">
        {{ isSupplement ? '보완 완료하고 다시 분석하기' : '검토 완료하고 분석하기' }}
      </button>

      <div class="action-row" style="justify-content: center; margin-top: 4px">
        <button v-if="isSupplement" type="button" class="btn-text" @click="emit('cancel')">보완 취소</button>
        <button v-else type="button" class="btn-text" @click="emit('discard')">기록 전체 폐기</button>
      </div>
      </template>
    </fieldset>
  </form>
</template>

<style scoped>
.rv-role-section {
  display: flex;
  flex-direction: column;
  gap: 18px;
  padding-bottom: 12px;
}
.rv-step-pill {
  font-size: 12px;
  font-weight: 800;
  color: var(--accent-coral);
  margin-bottom: 2px;
}
.rv-step2-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--hairline);
}
.rv-back-step-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: none;
  background: transparent;
  padding: 4px 0;
  color: var(--ink-primary);
  font-family: inherit;
  font-size: 13px;
  font-weight: 700;
  cursor: pointer;
}
.rv-back-step-btn:hover {
  text-decoration: underline;
  text-underline-offset: 4px;
}
.rv-role-summary {
  font-size: 12px;
  font-weight: 700;
  color: var(--ink-muted);
}
.rv-step-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.rv-step-desc {
  margin: 0;
  font-size: 14px;
  line-height: 1.5;
  color: var(--ink-secondary);
}
.rv-role-group {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.rv-role-label {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-secondary);
}
.rv-seg-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 10px;
}
.rv-seg-btn {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
  min-height: 68px;
  padding: 12px 14px;
  border: 1.5px solid var(--hairline);
  border-radius: 12px;
  background: #FFFFFF;
  color: var(--ink-primary);
  font-family: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease;
}
.rv-seg-btn.is-compact {
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
  min-height: 46px;
  padding: 10px 14px;
}
.rv-seg-btn:hover {
  border-color: rgba(20, 20, 22, 0.28);
}
.rv-seg-btn.active {
  border-color: var(--ink-primary);
  background: var(--surface-subtle);
}
.rv-seg-top {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 14px;
}
.rv-seg-check {
  margin-left: auto;
  color: var(--ink-primary);
}
.rv-seg-samples {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin-top: 2px;
}
.rv-seg-sample {
  font-size: 12px;
  line-height: 1.45;
  color: var(--ink-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.rv-sp-dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
  background: var(--ink-muted);
  flex-shrink: 0;
}
.rv-sp-dot.is-A { background: var(--ink-primary); }
.rv-sp-dot.is-B { background: var(--accent-coral); }

.rv-privacy-banner {
  padding: 12px 0 12px 14px;
  border-left: 3px solid var(--accent-coral);
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.rv-privacy-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  line-height: 1.45;
  color: var(--ink-primary);
}
.rv-privacy-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.rv-privacy-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 6px 11px;
  border: 1px solid rgba(255, 92, 57, 0.28);
  border-radius: 999px;
  background: rgba(255, 92, 57, 0.06);
  color: var(--status-warn-ink);
  font-family: inherit;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
}
.rv-privacy-chip:hover {
  background: rgba(255, 92, 57, 0.12);
}

.rv-turns-section {
  display: flex;
  flex-direction: column;
}
.rv-top-actions {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 4px;
}
.rv-undo-strip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 0;
  border-bottom: 1px solid var(--hairline);
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-primary);
}

.rv-turn-list {
  display: flex;
  flex-direction: column;
}
.rv-turn {
  padding: 14px 0;
  border-bottom: 1px solid var(--hairline);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.rv-turn.is-editing {
  padding-left: 14px;
  border-left: 3px solid var(--ink-primary);
}
.rv-turn.is-missing-speaker {
  padding-left: 14px;
  border-left: 3px solid var(--accent-coral);
}
.rv-turn-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.rv-speaker-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px 4px 8px;
  border: 1px solid var(--hairline);
  border-radius: 999px;
  background: #FFFFFF;
  color: var(--ink-primary);
  font-family: inherit;
  font-size: 12px;
  font-weight: 800;
  cursor: pointer;
  transition: background 0.15s ease, border-color 0.15s ease;
}
.rv-speaker-toggle:hover {
  background: var(--surface-subtle);
  border-color: rgba(20, 20, 22, 0.25);
}
.rv-speaker-toggle.is-empty {
  border-color: var(--accent-coral);
  color: var(--status-warn-ink);
}
.rv-swap-icon {
  color: var(--ink-muted);
}
.rv-origin-tag {
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-muted);
}
.rv-overlap-tag {
  font-size: 12px;
  font-weight: 700;
  color: var(--status-warn-ink);
}
.rv-head-right {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 10px;
}
.rv-icon-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: none;
  background: transparent;
  padding: 4px 2px;
  color: var(--ink-muted);
  font-family: inherit;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
}
.rv-icon-btn:hover {
  color: var(--ink-primary);
}
.rv-done-btn {
  border: none;
  background: var(--ink-primary);
  color: #FFFFFF;
  font-family: inherit;
  font-size: 12px;
  font-weight: 700;
  padding: 4px 11px;
  border-radius: 999px;
  cursor: pointer;
}

.rv-turn-read {
  font-size: 15px;
  line-height: 1.62;
  color: var(--ink-primary);
  cursor: pointer;
  padding: 2px 0;
  word-break: keep-all;
}
.rv-turn-read:hover {
  color: #000000;
}
.rv-mask-token {
  display: inline-block;
  padding: 0 5px;
  border-radius: 4px;
  background: rgba(20, 20, 22, 0.08);
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-secondary);
}
.rv-empty-placeholder {
  color: var(--status-danger-ink);
  font-size: 14px;
}

.rv-turn-editor {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.rv-textarea {
  width: 100%;
  padding: 10px 12px;
  border-radius: 10px;
  border: 1.5px solid rgba(20, 20, 22, 0.22);
  background: #FFFFFF;
  font-family: inherit;
  font-size: 15px;
  line-height: 1.58;
  color: var(--ink-primary);
  resize: vertical;
  outline: none;
}
.rv-textarea:focus {
  border-color: var(--ink-primary);
}
.rv-edit-guide {
  margin: 0;
  font-size: 12px;
  color: var(--ink-muted);
}
.rv-tool-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.rv-tool-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 34px;
  padding: 5px 11px;
  border: 1px solid var(--hairline);
  border-radius: 8px;
  background: #FFFFFF;
  color: var(--ink-primary);
  font-family: inherit;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
}
.rv-tool-btn:hover:not(:disabled) {
  background: var(--surface-subtle);
  border-color: rgba(20, 20, 22, 0.24);
}
.rv-tool-btn.is-primary {
  background: var(--ink-primary);
  border-color: var(--ink-primary);
  color: #FFFFFF;
}
.rv-tool-btn.is-primary:hover:not(:disabled) {
  opacity: 0.9;
}
.rv-tool-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
.rv-subtool-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 14px;
  padding-top: 4px;
  border-top: 1px dashed var(--hairline);
}
.rv-link-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: none;
  background: transparent;
  padding: 4px 0;
  color: var(--ink-secondary);
  font-family: inherit;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
}
.rv-link-btn:hover:not(:disabled) {
  color: var(--ink-primary);
}
.rv-link-btn.is-danger {
  color: var(--status-danger-ink);
}
.rv-link-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.rv-context-toggle {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 0;
  border: none;
  background: transparent;
  color: var(--ink-primary);
  font-family: inherit;
  font-size: 14px;
  font-weight: 700;
  cursor: pointer;
}
.rv-notice-line {
  margin: 0;
  padding: 6px 0 6px 12px;
  border-left: 2px solid var(--ink-muted);
  font-size: 13px;
  line-height: 1.5;
  color: var(--ink-secondary);
}
.rv-consent {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 8px 0;
  font-size: 13px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--ink-primary);
  cursor: pointer;
}
.rv-consent input {
  width: 17px;
  height: 17px;
  margin-top: 2px;
  accent-color: var(--ink-primary);
  flex-shrink: 0;
}
</style>
