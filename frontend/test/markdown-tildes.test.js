import assert from 'node:assert/strict'
import { readdirSync, readFileSync } from 'node:fs'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..')
const SKIP_DIRS = new Set(['.git', 'node_modules', 'target', 'dist'])

function collectMarkdownFiles(dir, out = []) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    if (entry.isDirectory()) {
      if (!SKIP_DIRS.has(entry.name)) collectMarkdownFiles(path.join(dir, entry.name), out)
    } else if (entry.isFile() && entry.name.endsWith('.md')) {
      out.push(path.join(dir, entry.name))
    }
  }
  return out
}

function findUnescapedMultiTildeBlocks(content) {
  const lines = content.split(/\r?\n/)
  let inFence = false
  const blocks = []
  let cur = []
  const flush = () => { if (cur.length) { blocks.push(cur); cur = [] } }

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    const trimmed = line.trimStart()
    if (trimmed.startsWith('```') || trimmed.startsWith('~~~')) {
      flush()
      inFence = !inFence
      continue
    }
    if (inFence) continue
    if (!line.trim()) { flush(); continue }
    if (trimmed.startsWith('|') || trimmed.startsWith('#') || /^[-*+]\s/.test(trimmed) || /^\d+\.\s/.test(trimmed)) {
      flush()
      cur.push({ lineNo: i + 1, text: line })
      if (trimmed.startsWith('|') || trimmed.startsWith('#')) flush()
      continue
    }
    cur.push({ lineNo: i + 1, text: line })
  }
  flush()

  const violations = []
  for (const block of blocks) {
    const joined = block.map(b => b.text).join('\n')
    const cleaned = joined
      .replace(/`[^`\n]*`/g, '')
      .replace(/\]\([^)\n]+\)/g, '')
      .replace(/\\~/g, '')
      .replace(/~~/g, '')
    const matches = cleaned.match(/~/g)
    if (matches && matches.length >= 2) {
      violations.push({ lineNo: block[0].lineNo, preview: joined.replace(/\s+/g, ' ').slice(0, 100) })
    }
  }
  return violations
}

test('저장소 마크다운 문서에 GFM 취소선으로 오렌더링되는 미이스케이프 물결표(~) 쌍이 없다', () => {
  const files = collectMarkdownFiles(REPO_ROOT)
  assert.ok(files.length > 0, '마크다운 파일을 1개 이상 검사해야 합니다')
  const failures = []
  for (const file of files) {
    const violations = findUnescapedMultiTildeBlocks(readFileSync(file, 'utf8'))
    for (const v of violations) {
      failures.push(`${path.relative(REPO_ROOT, file)}:${v.lineNo} — ${v.preview}`)
    }
  }
  assert.deepEqual(failures, [])
})
