// 비교 대상은 짧은 합성 대화다. 내보내는 것은 수치뿐이다.
export function referenceScore(script, turns) {
  const rows = [...script.matchAll(/^\[(\d+(?:\.\d+)?)–(\d+(?:\.\d+)?)초\]\s*(손님|직원):\s*(.+)$/gm)]
  if (!rows.length || !turns?.length) return null
  const normalize = text => text.normalize('NFC').replace(/[^\p{Letter}\p{Number}]/gu, '')
  const a = normalize(rows.map(r => r[4]).join(''))
  const b = normalize(turns.map(t => t.redactedText).join(''))
  if (!a.length || !b.length || Math.max(a.length, b.length) > 3000) return null
  const costs = Array.from({ length: b.length + 1 }, (_, i) => i)
  for (let i = 1; i <= a.length; i++) {
    let diagonal = costs[0]
    costs[0] = i
    for (let j = 1; j <= b.length; j++) {
      const above = costs[j]
      costs[j] = Math.min(above + 1, costs[j - 1] + 1, diagonal + Number(a[i - 1] !== b[j - 1]))
      diagonal = above
    }
  }
  let aligned = 0, employeeA = 0
  for (const [, start, end, role] of rows) {
    const mid = (Number(start) + Number(end)) * 500
    const matches = turns.filter(t => Number.isFinite(t.startMs) && Number.isFinite(t.endMs)
      && t.startMs <= mid && mid < t.endMs && ['A', 'B'].includes(t.speaker))
    if (matches.length !== 1) continue
    aligned++
    if ((role === '직원') === (matches[0].speaker === 'A')) employeeA++
  }
  return { characters: a.length, errors: costs[b.length], cerPercent: Math.round(1000 * costs[b.length] / a.length) / 10,
    total: rows.length, aligned, employeeA, employeeB: aligned - employeeA }
}
