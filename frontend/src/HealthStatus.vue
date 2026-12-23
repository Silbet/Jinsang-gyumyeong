<script setup>
import { computed, onMounted, ref } from 'vue'
import { checkHealth } from './health.js'

const state = ref('checking')
const lastCheck = ref('')
const messages = {
  checking: ['연결을 확인하고 있어요', 'API를 통해 데이터베이스의 점검 값을 읽습니다.'],
  ready: ['개발 환경이 준비됐어요', 'Vue에서 Spring Boot를 거쳐 MySQL의 점검 값을 읽었어요.'],
  database: ['데이터베이스를 확인해 주세요', '서버는 응답했어요. MySQL 실행 상태와 마이그레이션을 확인하세요.'],
  api: ['서버 응답을 확인할 수 없어요', '백엔드 실행 로그와 8080 포트, Vite 프록시 설정을 확인하세요.'],
}
const services = computed(() => {
  const pending = state.value === 'checking'
  const offline = state.value === 'api'
  return [
    ['Vue', '웹 화면', '실행 중'],
    ['Spring Boot', 'REST API', pending ? '확인 중' : offline ? '응답 오류' : '연결됨'],
    ['MySQL', '데이터베이스', pending ? '확인 중' : offline ? '미확인' : state.value === 'database' ? '점검 필요' : '연결됨'],
  ]
})

async function refresh() {
  state.value = 'checking'
  state.value = await checkHealth()
  lastCheck.value = new Date().toLocaleTimeString('ko-KR')
}

onMounted(refresh)
</script>

<template>
  <main>
    <header>
      <svg width="32" height="32" viewBox="0 0 32 32" aria-hidden="true">
        <rect width="32" height="32" rx="10" fill="currentColor" />
        <path d="M7 14v4m4-8v12m5-16v20m5-16v12m4-8v4" stroke="#d9ffac" stroke-width="2.4" stroke-linecap="round" />
      </svg>
      진상규명
      <span>로컬 개발 환경</span>
    </header>
    <section role="status">
      <h1>{{ messages[state][0] }}</h1>
      <p>{{ messages[state][1] }}</p>
    </section>
    <ul>
      <li v-for="[service, description, status] in services" :key="service">
        <div><strong>{{ service }}</strong><small>{{ description }}</small></div>
        <span :class="{ ok: ['실행 중', '연결됨'].includes(status), error: ['응답 오류', '점검 필요'].includes(status) }">
          {{ status }}
        </span>
      </li>
    </ul>
    <footer>
      <small>{{ lastCheck ? '마지막 확인 ' + lastCheck : '최초 연결 중' }}</small>
      <button type="button" :disabled="state === 'checking'" @click="refresh">다시 확인</button>
    </footer>
  </main>
</template>

<style scoped>
main { width: min(600px, 88%); margin: clamp(32px, 11vh, 120px) auto; }
header, footer, li, li span { display: flex; align-items: center; }
header { gap: 10px; font-size: 19px; font-weight: 800; }
header span {
  color: #536965;
  border-left: 1px solid #bccdc7;
  padding-left: 12px;
  margin-left: 2px;
  font-size: 13px;
  font-weight: 500;
}
section { margin: 44px 0 32px; }
h1 { margin: 0; font-size: clamp(25px, 5vw, 34px); letter-spacing: -0.05em; }
p { margin: 10px 0 0; color: #516360; line-height: 1.75; font-size: 15px; }
ul {
  list-style: none;
  padding: 0 24px;
  margin: 0;
  border: 1px solid #dde7e2;
  border-radius: 20px;
  background: white;
}
li, footer { justify-content: space-between; gap: 12px; padding: 20px 0; }
li + li { border-top: 1px solid #e6efeb; }
li span { gap: 7px; font-weight: 600; font-size: 14px; color: #637375; }
li span::before { content: ""; width: 8px; height: 8px; border-radius: 50%; background: currentColor; }
li .ok { color: #097254; }
li .error { color: #b4401a; }
small { display: block; margin-top: 4px; font-size: 13px; color: #5a6d6b; }
button {
  padding: 12px 20px;
  cursor: pointer;
  border: none;
  border-radius: 12px;
  background: #192e30;
  font: inherit;
  font-size: 14px;
  font-weight: 700;
  color: white;
}
button:hover { background: #235257; }
button:focus-visible { outline: 3px solid #008d70; outline-offset: 4px; }
button:disabled { cursor: not-allowed; opacity: 0.55; }
</style>
