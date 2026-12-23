import { validId } from './api.js'

export function route(hash) {
  const match = /^#history\/([1-9]\d*)$/.exec(hash)
  if (match && validId(Number(match[1]))) return { tab: 'detail', id: Number(match[1]) }
  return { tab: ['#account', '#history', '#daily', '#worldcup', '#simulator', '#laundry', '#dex'].includes(hash) ? hash.slice(1) : 'record' }
}

export function activeJobs(rows) {
  if (!Array.isArray(rows)) throw new Error('Invalid jobs')
  return new Map(rows.map(({ recordId, jobId, phase, state }) => {
    if (!validId(recordId) || typeof jobId !== 'string' || !jobId.trim()
        || !['STT', 'ANALYSIS'].includes(phase) || !['QUEUED', 'RUNNING'].includes(state)) {
      throw new Error('Invalid job')
    }
    const label = (phase === 'STT' ? '전사' : '분석') + (state === 'QUEUED' ? ' 대기 중' : ' 진행 중')
    return [recordId, { recordId, jobId, phase, state, label }]
  }))
}

export function jobLabels(rows) {
  return new Map([...activeJobs(rows)].map(([recordId, info]) => [recordId, info.label]))
}
