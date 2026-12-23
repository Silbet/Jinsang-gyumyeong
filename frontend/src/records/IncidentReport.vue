<script setup>
import { onBeforeUnmount, ref } from 'vue'
import { Check, Copy, Download, FileText, Printer, ShieldAlert } from 'lucide-vue-next'
import { levels, message, verdicts } from './api.js'
import {
  downloadReportPdf, formatKoreanDateTime, formatReportText, formatUtteranceTime, originTag, roleLabel,
} from './reportPdf.js'

const props = defineProps({
  api: { type: Function, required: true },
  path: { type: String, required: true },
  disabled: Boolean,
})
const emit = defineEmits(['expired'])

const open = ref(false)
const loading = ref(false)
const exporting = ref(false)
const copied = ref(false)
const error = ref('')
const report = ref(null)
let unmounted = false
let copyTimer = null

onBeforeUnmount(() => {
  unmounted = true
  clearTimeout(copyTimer)
})

async function toggle() {
  if (open.value) {
    open.value = false
    return
  }
  open.value = true
  if (report.value || loading.value) return
  await load()
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const data = await props.api(props.path + '/report')
    if (unmounted) return
    report.value = data
  } catch (err) {
    if (unmounted) return
    if (err?.status === 401) {
      emit('expired')
      return
    }
    error.value = message(err)
  } finally {
    if (!unmounted) loading.value = false
  }
}

async function savePdf() {
  if (!report.value || exporting.value) return
  exporting.value = true
  error.value = ''
  try {
    await downloadReportPdf(report.value)
  } catch {
    error.value = 'PDF 파일을 만들지 못했어요. 인쇄 기능을 이용해 PDF로 저장해 주세요.'
  } finally {
    exporting.value = false
  }
}

function printReport() {
  window.print()
}

async function copyText() {
  if (!report.value) return
  error.value = ''
  try {
    if (!navigator.clipboard?.writeText) throw new Error('Clipboard unavailable')
    await navigator.clipboard.writeText(formatReportText(report.value))
    if (unmounted) return
    copied.value = true
    clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copied.value = false }, 1800)
  } catch {
    error.value = '복사하지 못했어요. 보고서 내용을 직접 선택해 복사해 주세요.'
  }
}
</script>

<template>
  <section class="report-wrap" :class="{ 'is-safety': report?.safetyMode }">
    <button
      type="button"
      class="btn-outline report-trigger"
      :disabled="disabled || loading"
      :aria-expanded="open"
      @click="toggle"
    >
      <FileText :size="16" aria-hidden="true" />
      <span>{{ open ? '고객 응대 사건 보고서 접기' : '사건 보고서 만들기 · PDF 다운로드' }}</span>
    </button>

    <div v-if="open" class="report-sheet animate-pop-in">
      <p v-if="loading" class="page-desc" role="status">사건 보고서를 정리하고 있어요.</p>

      <div v-else-if="error && !report" class="rec-alert" role="alert">
        <span>{{ error }}</span>
        <button type="button" class="btn-text" @click="load">다시 불러오기</button>
      </div>

      <article v-else-if="report" class="report-article" aria-label="고객 응대 상황 보고서">
        <header class="report-head">
          <span class="eyebrow-label">
            <ShieldAlert v-if="report.safetyMode" :size="14" style="color: var(--status-danger-ink)" aria-hidden="true" />
            <span v-else class="brand-dot"></span>
            {{ report.safetyMode ? '안전 우선 · 관리자 공유용' : '관리자·본사 공유용' }}
          </span>
          <h2 class="report-title">고객 응대 상황 보고서</h2>
          <p class="report-sub tabular-nums">
            기록 #{{ report.recordId }} · 검토 대본 v{{ report.transcriptVersion }} · 작성 {{ formatKoreanDateTime(report.generatedAt, true) }}
          </p>
        </header>

        <div class="report-actions no-print">
          <button type="button" class="btn-dark" :disabled="exporting" @click="savePdf">
            <Download :size="15" aria-hidden="true" />
            <span>{{ exporting ? 'PDF 만드는 중…' : 'PDF 다운로드' }}</span>
          </button>
          <button type="button" class="btn-outline" @click="printReport">
            <Printer :size="15" aria-hidden="true" />
            <span>인쇄 / PDF 저장</span>
          </button>
          <button type="button" class="btn-outline" @click="copyText">
            <Check v-if="copied" :size="15" aria-hidden="true" />
            <Copy v-else :size="15" aria-hidden="true" />
            <span>{{ copied ? '복사했어요' : '보고서 복사' }}</span>
          </button>
        </div>

        <p v-if="error" class="rec-alert no-print" role="alert">{{ error }}</p>

        <p v-if="report.safetyMode" class="rec-alert" role="alert">
          위협·심각 표현이 감지됐어요. 현장 안전 확보와 공식 절차 확인을 우선 진행해 주세요.
        </p>

        <dl class="report-meta">
          <div class="meta-row">
            <dt>발생 일시</dt>
            <dd class="tabular-nums">{{ formatKoreanDateTime(report.occurredAt, false) }}</dd>
          </div>
          <div class="meta-row">
            <dt>발생 유형 <span class="source-tag is-ai">AI 참고</span></dt>
            <dd>{{ report.incidentTypes.join(' · ') }}</dd>
          </div>
          <div class="meta-row">
            <dt>판정 참고 <span class="source-tag is-ai">AI 해석</span></dt>
            <dd v-if="report.reportStatus === 'FINAL'">
              {{ verdicts[report.verdict] || report.verdict }}
              (직원 {{ levels[report.employeeLevel] || '-' }} · 고객 {{ levels[report.customerLevel] || '-' }})
            </dd>
            <dd v-else>판단 유보 (추가 확인 필요)</dd>
          </div>
        </dl>

        <div class="report-section">
          <div class="report-section-head">
            <h3>사건 요약</h3>
            <span class="source-tag is-ai">AI 참고 해석</span>
          </div>
          <p class="report-summary-box">{{ report.aiSummary }}</p>
        </div>

        <div class="report-section">
          <div class="report-section-head">
            <h3>주요 발언 및 발생 시각</h3>
            <span class="source-tag is-fact">실제 확인 발언</span>
          </div>
          <div v-for="item in report.keyUtterances" :key="item.turnId" class="utterance-row">
            <div class="utterance-meta">
              <strong>{{ roleLabel(item.role) }}</strong>
              <span class="tabular-nums">{{ formatUtteranceTime(item.startMs, item.endMs, item.origin) }}</span>
              <span class="source-tag" :class="item.origin === 'MANUAL' ? 'is-manual' : 'is-fact'">
                {{ originTag(item.origin) }}
              </span>
            </div>
            <blockquote class="evidence-quote">
              <p>“{{ item.redactedText }}”</p>
            </blockquote>
            <p v-if="item.aiReasons?.length" class="ai-note">
              <strong>AI 참고 해석</strong> · {{ item.aiReasons.join(' / ') }}
            </p>
          </div>
        </div>

        <div class="report-section">
          <div class="report-section-head">
            <h3>직원의 대응 내용</h3>
            <span class="source-tag is-fact">실제 확인 발언</span>
          </div>
          <ul v-if="report.employeeResponses.length" class="response-list">
            <li v-for="resp in report.employeeResponses" :key="resp.turnId" class="response-item">
              <span class="tabular-nums response-time">{{ formatUtteranceTime(resp.startMs, resp.endMs, resp.origin) }}</span>
              <span class="response-text">“{{ resp.redactedText }}”</span>
              <span v-if="resp.origin !== 'STT'" class="source-tag is-manual">{{ originTag(resp.origin) }}</span>
            </li>
          </ul>
          <p v-else class="page-desc">확인된 직원 발언이 없어요.</p>
        </div>

        <div v-if="report.userContextNote" class="report-section">
          <div class="report-section-head">
            <h3>사용자 추가 상황 설명</h3>
            <span class="source-tag is-manual">녹취 원문 아님</span>
          </div>
          <p class="report-copy">{{ report.userContextNote }}</p>
        </div>

        <div class="report-section">
          <div class="report-section-head">
            <h3>추가 확인이 필요한 사항</h3>
            <span class="source-tag is-ai">점검 항목</span>
          </div>
          <ul class="check-list">
            <li v-for="(item, idx) in report.followUpChecks" :key="idx">{{ item }}</li>
          </ul>
        </div>

        <div v-if="report.aiAdvice" class="report-section">
          <div class="report-section-head">
            <h3>대응 참고 가이드</h3>
            <span class="source-tag is-ai">AI 참고 해석</span>
          </div>
          <p class="report-copy">{{ report.aiAdvice }}</p>
        </div>

        <p class="report-disclaimer">{{ report.disclaimer }}</p>
      </article>
    </div>
  </section>
</template>

<style scoped>
.report-wrap {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.report-trigger {
  width: 100%;
  justify-content: center;
}
.report-sheet {
  padding-top: 16px;
  border-top: 1px solid var(--hairline);
}
.report-article {
  display: flex;
  flex-direction: column;
  gap: 20px;
}
.report-head {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.report-title {
  margin: 0;
  font-size: 22px;
  font-weight: 800;
  letter-spacing: -0.03em;
  color: var(--ink-primary);
}
.is-safety .report-title {
  color: var(--status-danger-ink);
}
.report-sub {
  margin: 0;
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-muted);
}
.report-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.report-meta {
  margin: 0;
  display: flex;
  flex-direction: column;
  border-top: 1px solid var(--hairline);
}
.meta-row {
  display: grid;
  grid-template-columns: minmax(112px, 136px) 1fr;
  gap: 12px;
  padding: 12px 0;
  border-bottom: 1px solid var(--hairline);
  align-items: baseline;
}
.meta-row dt {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-muted);
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
.meta-row dd {
  margin: 0;
  font-size: 14px;
  font-weight: 700;
  color: var(--ink-primary);
  line-height: 1.5;
}
.report-section {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 16px;
  border-top: 1px solid var(--hairline);
}
.report-section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.report-section-head h3 {
  margin: 0;
  font-size: 16px;
  font-weight: 800;
  letter-spacing: -0.02em;
  color: var(--ink-primary);
}
.source-tag {
  display: inline-flex;
  align-items: center;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;
  white-space: nowrap;
}
.source-tag.is-fact {
  background: var(--status-safe-bg);
  color: var(--ink-primary);
}
.source-tag.is-ai {
  background: var(--surface-subtle);
  color: var(--ink-secondary);
}
.source-tag.is-manual {
  background: var(--status-warn-bg);
  color: var(--status-warn-ink);
}
.report-summary-box {
  margin: 0;
  padding: 14px 16px;
  border-radius: 16px;
  background: var(--surface-subtle);
  font-size: 14px;
  font-weight: 600;
  line-height: 1.62;
  color: var(--ink-primary);
}
.utterance-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 10px 0;
}
.utterance-row + .utterance-row {
  border-top: 1px solid var(--hairline);
}
.utterance-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--ink-secondary);
}
.utterance-meta strong {
  color: var(--ink-primary);
  font-weight: 800;
}
.ai-note {
  margin: 2px 0 0;
  padding-left: 14px;
  font-size: 13px;
  line-height: 1.5;
  color: var(--ink-muted);
}
.ai-note strong {
  color: var(--ink-secondary);
}
.response-list,
.check-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.response-item {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px;
  font-size: 14px;
  line-height: 1.55;
  color: var(--ink-primary);
}
.response-time {
  font-size: 12px;
  font-weight: 700;
  color: var(--ink-muted);
}
.response-text {
  font-weight: 500;
}
.check-list li {
  position: relative;
  padding-left: 14px;
  font-size: 14px;
  line-height: 1.58;
  color: var(--ink-secondary);
}
.check-list li::before {
  content: '·';
  position: absolute;
  left: 0;
  font-weight: 800;
  color: var(--ink-primary);
}
.report-copy {
  margin: 0;
  font-size: 14px;
  line-height: 1.6;
  color: var(--ink-secondary);
}
.report-disclaimer {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--ink-muted);
}

@media print {
  .no-print,
  .report-trigger {
    display: none !important;
  }
  .report-sheet {
    border-top: none;
    padding-top: 0;
  }
}
</style>
