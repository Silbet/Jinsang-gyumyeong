// 지정한 사설 IPv4에서만 TLS로 빌드된 Vue와 Spring REST를 함께 제공한다.
import { X509Certificate, createPrivateKey } from 'node:crypto'
import { readFileSync, realpathSync } from 'node:fs'
import { networkInterfaces } from 'node:os'
import { isIPv4 } from 'node:net'
import { isAbsolute, relative, resolve } from 'node:path'
import { spawnSync } from 'node:child_process'
import { fileURLToPath, pathToFileURL } from 'node:url'

const root = fileURLToPath(new URL('../', import.meta.url))
const [ip, certPath, keyPath, option] = process.argv.slice(2)
const windows = process.platform === 'win32'
const dir = name => resolve(root, name)
const asUrl = path => pathToFileURL(path).href

function stop(message) {
  console.error(message)
  process.exit(1)
}

function run(program, args, directory, env = process.env) {
  const result = spawnSync(program, args, {
    cwd: dir(directory), env, stdio: 'inherit', shell: windows,
  })
  if (result.status !== 0) stop(program + ' 실행을 완료하지 못했습니다. 위의 오류를 확인하세요.')
}

if (!ip || !certPath || !keyPath || option && option !== '--check') {
  stop('사용법  node scripts/phone.mjs <PC 사설 IPv4> <인증서 PEM> <개인 키 PEM> [--check]')
}
if (!isIPv4(ip) || !/^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(ip)) {
  stop('이 컴퓨터의 Wi-Fi 또는 LAN에 할당된 사설 IPv4 주소를 지정하세요.')
}
let network
try {
  network = Object.values(networkInterfaces()).flat().filter(Boolean)
} catch {
  stop('네트워크 어댑터를 읽을 수 없어요. 휴대폰과 같은 망의 개발 PC에서 실행하세요.')
}
if (!network.some(n => n.address === ip && !n.internal)) {
  stop('이 컴퓨터의 Wi-Fi 또는 LAN에 할당된 사설 IPv4 주소를 지정하세요.')
}
let certificate, privateKey
try {
  certificate = realpathSync(certPath)
  privateKey = realpathSync(keyPath)
  for (const file of [certificate, privateKey]) {
    const part = relative(root, file)
    if (part !== '..' && !part.startsWith('..' + (windows ? '\\' : '/')) && !isAbsolute(part)) stop('인증서와 키는 프로젝트 폴더 밖에 보관하세요.')
  }
  const cert = new X509Certificate(readFileSync(certificate))
  if (!cert.checkIP(ip) || !cert.checkPrivateKey(createPrivateKey(readFileSync(privateKey)))
      || Date.now() > Date.parse(cert.validTo) || Date.now() < Date.parse(cert.validFrom)) {
    stop('인증서의 IP, 유효기간과 키 쌍을 확인하세요.')
  }
} catch {
  stop('인증서와 개인 키를 읽을 수 없습니다. PEM 파일 경로와 형식을 확인하세요.')
}

let settings
try {
  settings = readFileSync(dir('.env'), 'utf8')
} catch {
  stop('먼저 저장소 루트에서 node scripts/init.mjs 로 개발 DB 설정을 만드세요.')
}
const configured = name => process.env[name]?.trim() || new RegExp('^' + name + '=[ \\t]*[^\\s#]', 'm').test(settings)
const missing = ['DB_NAME', 'DB_USERNAME', 'DB_PASSWORD', 'DB_ROOT_PASSWORD'].filter(k => !configured(k))
if (missing.length) stop('기존 DB 설정을 확인하세요. 누락 항목  ' + missing.join(', '))
for (const key of ['JG_STT_ASSEMBLYAI_API_KEY', 'JG_ANALYSIS_ENDPOINT', 'JG_ANALYSIS_API_KEY', 'JG_ANALYSIS_MODEL']) {
  if (!configured(key)) console.warn('미설정  ' + key + ' — 해당 외부 처리 단계에서 중단됩니다.')
}
console.log('기기 주소와 인증서 일치 확인. 휴대폰의 인증서 신뢰 상태는 기기에서 확인해야 합니다.')
if (option === '--check') process.exit(0)

run('docker', ['compose', 'up', '-d', '--wait', '--wait-timeout', '240', 'db'], '.')
run(windows ? 'npm.cmd' : 'npm', ['ci'], 'frontend')
run(windows ? 'npm.cmd' : 'npm', ['run', 'build'], 'frontend')
console.log('Spring 시작 후 같은 사설망의 휴대폰에서 https://' + ip + ':8443 을 열어 주세요.')
run(windows ? 'mvnw.cmd' : 'sh', windows ? ['spring-boot:run'] : ['mvnw', 'spring-boot:run'], 'backend', {
  ...process.env,
  SERVER_ADDRESS: ip,
  SERVER_PORT: '8443',
  SERVER_SSL_ENABLED: 'true',
  SERVER_SSL_CERTIFICATE: asUrl(certificate),
  SERVER_SSL_CERTIFICATEPRIVATEKEY: asUrl(privateKey),
  SERVER_SERVLET_SESSION_COOKIE_SECURE: 'true',
  SPRING_WEB_RESOURCES_STATICLOCATIONS: asUrl(dir('frontend/dist')) + '/',
})
