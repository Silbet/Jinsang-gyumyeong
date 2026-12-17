import { randomBytes } from 'node:crypto'
import { readFileSync, writeFileSync } from 'node:fs'

const template = readFileSync(new URL('../.env.example', import.meta.url), 'utf8')
const path = new URL('../.env', import.meta.url)
const config = template.replace(/^(DB_(?:ROOT_)?PASSWORD)=$/gm, (_, key) => {
  return key + '=' + randomBytes(24).toString('hex')
})
if (config === template) throw new Error('.env.example의 비밀번호 항목을 확인하세요.')

try {
  writeFileSync(path, config, { flag: 'wx', mode: 0o600 })
  console.log('개발용 .env를 만들었습니다. 이 파일은 공유하거나 커밋하지 마세요.')
} catch (error) {
  if (error.code !== 'EEXIST') throw error
  console.log('기존 .env를 그대로 사용합니다. 빈 비밀번호 항목이 있다면 직접 설정하세요.')
}
