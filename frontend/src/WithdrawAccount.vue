<script setup>
import { ref } from 'vue'
import PasswordField from './PasswordField.vue'
import { authMessage, authRequest } from './auth.js'

const props = defineProps({ member: { type: Object, required: true }, disabled: Boolean })
const emit = defineEmits(['removed', 'expired'])
const dialog = ref(null)
const password = ref('')
const confirmation = ref('')
const pending = ref(false)
const error = ref('')
const revision = ref(0)

function clear() {
  password.value = confirmation.value = error.value = ''
  revision.value++
}

async function withdraw() {
  if (pending.value || confirmation.value !== '회원 탈퇴' || props.disabled) return
  pending.value = true
  error.value = ''
  try {
    await authRequest('/members/me', { method: 'DELETE', body: {
      memberId: props.member.memberId, confirmation: confirmation.value, currentPassword: password.value,
    } })
    dialog.value.close()
    emit('removed')
  } catch (err) {
    if (err.status === 401 || err.code === 'AUTH_REQUIRED') {
      dialog.value.close()
      emit('expired')
    } else {
      error.value = err.code ? authMessage(err) : '탈퇴 완료 여부를 확인하지 못했어요. 다시 로그인해 확인해 주세요.'
    }
  } finally {
    pending.value = false
    password.value = ''
    revision.value++
  }
}
</script>

<template>
  <button type="button" class="inline-link" :disabled="disabled" @click="dialog.showModal()">회원 탈퇴</button>
  <dialog ref="dialog" aria-labelledby="withdraw-heading" @cancel="pending && $event.preventDefault()" @close="clear">
    <form class="auth-form" @submit.prevent="withdraw">
      <h2 id="withdraw-heading">계정을 삭제할까요?</h2>
      <p>계정과 원본 음성, 대본, 분석 결과, 채팅, 소셜 연결이 모두 삭제돼요. 삭제 후에는 복구할 수 없어요.</p>
      <template v-if="member.email">
        <label for="withdraw-password">현재 비밀번호</label>
        <PasswordField id="withdraw-password" v-model="password" toggle-label="탈퇴용 비밀번호 표시"
          autocomplete="current-password" :revision="revision" :disabled="pending" />
      </template>
      <p v-else>소셜 로그인 후 5분 안에 탈퇴할 수 있어요. 소셜 서비스의 계정은 유지돼요.</p>
      <label for="withdraw-confirm">확인을 위해 ‘회원 탈퇴’를 입력해 주세요.</label>
      <input id="withdraw-confirm" v-model="confirmation" required autocomplete="off" :disabled="pending" />
      <p v-if="error" role="alert">{{ error }}</p>
      <button type="button" class="secondary" :disabled="pending" @click="dialog.close()">탈퇴 취소</button>
      <button class="danger" type="submit" :disabled="pending || confirmation !== '회원 탈퇴'">
        {{ pending ? '삭제 중…' : '계정과 모든 기록 삭제' }}
      </button>
    </form>
  </dialog>
</template>

<style scoped src="./shell.css"></style>
<style scoped>
.inline-link { border: 0; cursor: pointer; }
.auth-form { grid-template-columns: minmax(0, 1fr); }
.auth-form input { font-size: 16px; }
dialog { box-sizing: border-box; }
dialog .danger { background: #a43729; color: white; }
dialog .secondary { background: #edf3eb; color: #163d34; }
dialog { width: min(92vw, 420px); max-height: 90dvh; border: 0; border-radius: 18px; padding: 22px; color: #163d34; }
dialog::backdrop { background: #112f2ab3; }
dialog p { line-height: 1.6; }
dialog input, dialog button { min-height: 44px; min-width: 0; }
dialog [role=alert] { color: #942f29; }
</style>
