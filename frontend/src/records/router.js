import { validId } from './api.js'

export function route(hash) {
  const match = /^#history\/([1-9]\d*)$/.exec(hash)
  if (match && validId(Number(match[1]))) return { tab: 'detail', id: Number(match[1]) }
  return { tab: ['#account', '#history'].includes(hash) ? hash.slice(1) : 'record' }
}

export function jobLabels(rows) {
  return new Map(rows.map(({ recordId, jobId, phase, state }) => {
    if (!validId(recordId) || !jobId || !['STT', 'ANALYSIS'].includes(phase)
        || !['QUEUED', 'RUNNING'].includes(state)) throw new Error('Invalid job')
    return [recordId, (phase === 'STT' ? '전사' : '분석') + (state === 'QUEUED' ? ' 대기 중' : ' 진행 중')]
  }))
}
