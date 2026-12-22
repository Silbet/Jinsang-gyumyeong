// 대본, 음성, ID, 파일명, 오류 본문은 측정 결과에 넣지 않는다.
export function evidenceCheck(detail) {
  if (detail?.status === 'NEEDS_INFO') return detail.result ? 'invalid' : 'deferred'
  const t = detail?.transcript
  const findings = detail?.result?.findings
  if (!['A', 'B'].includes(t?.employeeSpeaker) || !Array.isArray(t.turns)
      || !Array.isArray(findings) || !findings.length) return 'invalid'
  const turns = new Map(t.turns.filter(t => t.origin !== 'MANUAL').map(x => [x.turnId, x.speaker]))
  const roles = new Set()
  for (const finding of findings) {
    if (!['EMPLOYEE', 'CUSTOMER'].includes(finding.role) || !Array.isArray(finding.evidenceIds)
        || !finding.evidenceIds.length) return 'invalid'
    roles.add(finding.role)
    for (const id of finding.evidenceIds) {
      const speaker = turns.get(id)
      if (!Number.isSafeInteger(id) || !['A', 'B'].includes(speaker)
          || (speaker === t.employeeSpeaker) !== (finding.role === 'EMPLOYEE')) return 'invalid'
    }
  }
  return roles.size === 2 ? 'matched' : 'invalid'
}

export function statistics(runs) {
  const groups = {}
  for (const run of runs) {
    const group = groups[run.group] ??= {}
    for (const { stage, ms, ok } of run.requests) {
      const data = group[stage] ??= { attempts: 0, failures: 0, successMs: [] }
      data.attempts++
      if (ok) data.successMs.push(ms)
      else data.failures++
      data.failureRate = data.failures / data.attempts
    }
  }
  return groups
}

async function digest(file) {
  return new Uint8Array(await crypto.subtle.digest('SHA-256', await file.arrayBuffer()))
}

export function measurement(runs) {
  let current, original, size, record
  function reset() {
    current = original = size = record = null
  }
  function begin({ audio, imported }, durationMs) {
    reset()
    const ms = Number.isFinite(durationMs) ? Math.round(durationMs) : null
    runs.push({
      group: ms === null ? 'unknown' : ms >= 599000 && ms <= 601000 ? '10min' : ms <= 60000 ? 'short' : 'other',
      durationMs: ms, source: imported ? 'file' : 'microphone',
      played: false, downloadClicked: false, bytesMatch: null, requests: [],
      evidence: null, verdict: null, expected: '', listeningReview: '',
    })
    current = runs.at(-1)
    size = audio.size
    original = digest(audio).catch(() => null)
  }
  async function measure(stage, work) {
    const run = current
    if (!run) return work()
    const start = performance.now()
    let ok = false
    try {
      const data = await work()
      ok = true
      if (stage === 'upload' && run === current) record = data.recordId
      return data
    } finally {
      run.requests.push({ stage, ms: Math.round(performance.now() - start), ok })
    }
  }
  async function compare(file) {
    const run = current
    if (!run?.downloadClicked || !file) return
    run.bytesMatch = null
    const expected = await original
    if (!expected) return
    try {
      const actual = file.size === size ? await digest(file) : null
      run.bytesMatch = !!actual && actual.every((value, i) => value === expected[i])
    } catch { run.bytesMatch = null }
  }
  function result(detail) {
    if (!current || detail.recordId !== record || !['COMPLETED', 'NEEDS_INFO'].includes(detail.status)) return
    current.evidence = evidenceCheck(detail)
    const level = value => ['NONE', 'MILD', 'CAUTION', 'SEVERE'].includes(value) ? value : null
    current.employeeLevel = level(detail.result?.employeeLevel)
    current.customerLevel = level(detail.result?.customerLevel)
    const employee = detail.transcript?.employeeSpeaker
    current.roleMatches = current.reference && ['A', 'B'].includes(employee)
      ? current.reference[employee === 'A' ? 'employeeA' : 'employeeB'] : null
    current.verdict = detail.status === 'NEEDS_INFO' ? 'NEEDS_INFO' : detail.result?.verdict
    if (current.version !== detail.transcript?.version) current.listeningReview = ''
    current.version = detail.transcript?.version
  }
  return { reset, begin, measure, compare, result, forRecord: id => record && record === id ? current : null }
}
