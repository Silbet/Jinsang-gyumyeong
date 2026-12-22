const patterns = [
  ['이메일', /[\w.+-]{1,64}@[\w.-]{1,180}\.[A-Za-z]{2,24}/g],
  ['전화번호', /(?<!\d)(?:\+82[ .-]?|0)(?:1[016789]|2|[3-6]\d|70)[ .-]?\d{3,4}[ .-]?\d{4}(?!\d)/g],
  ['주소', /[가-힣0-9]{1,18}(?:로|길|동)\s?\d{1,5}(?:-\d{1,5})?/g],
  ['이름', /(?:성함|이름|예약자)(?:은|는|이|가|:)?\s*([가-힣]{2,4}?)(?=입니다|이에요|예요|님|[,.!\s]|$)/g],
]

export function privacyHints(text) {
  const hints = []
  for (const [kind, pattern] of patterns) {
    for (const m of text.matchAll(pattern)) {
      const value = m[1] ?? m[0]
      const end = m.index + m[0].length
      hints.push({ kind, start: end - value.length, end, value })
    }
  }
  return hints.sort((a, b) => a.start - b.start)
}

export function maskHint(text, hint) {
  if (!privacyHints(text).some(h => h.kind === hint.kind && h.start === hint.start &&
    h.end === hint.end && h.value === hint.value)) return text
  return text.slice(0, hint.start) + '[가림]' + text.slice(hint.end)
}
