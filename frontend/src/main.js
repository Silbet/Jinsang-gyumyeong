import { createApp } from 'vue'
import App from './App.vue'
import './style.css'

const local = ['127.0.0.1', 'localhost', '[::1]'].includes(location.hostname)
if (location.protocol === 'https:' || (local && location.protocol === 'http:')) {
  createApp(App).mount('#app')
} else {
  document.querySelector('#app').textContent = '개인정보 보호를 위해 신뢰할 수 있는 HTTPS 주소로 열어 주세요.'
}
