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
    await authRequest('/members/me', {
      method: 'DELETE',
      body: {
        memberId: props.member.memberId,
        confirmation: confirmation.value,
        currentPassword: password.value,
      },
    })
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
  <button type="button" class="inline-link danger-link" :disabled="disabled" @click="dialog.showModal()">회원 탈퇴</button>
  <dialog ref="dialog" aria-labelledby="withdraw-heading" @cancel="pending && $event.preventDefault()" @close="clear">
    <form class="withdraw-form" @submit.prevent="withdraw">
      <h2 id="withdraw-heading">계정을 삭제할까요?</h2>
      <p>계정과 원본 음성, 대본, 분석 결과, 채팅, 소셜 연결이 모두 삭제돼요. 삭제 후에는 복구할 수 없어요.</p>
      <template v-if="member.email">
        <label for="withdraw-password">현재 비밀번호</label>
        <PasswordField
          id="withdraw-password"
          v-model="password"
          toggle-label="탈퇴용 비밀번호 표시"
          autocomplete="current-password"
          :maxlength="128"
          :revision="revision"
          :disabled="pending"
        />
      </template>
      <p v-else>소셜 로그인 후 5분 안에 탈퇴할 수 있어요. 소셜 서비스의 계정은 유지돼요.</p>
      <label for="withdraw-confirm">확인을 위해 ‘회원 탈퇴’를 입력해 주세요.</label>
      <input id="withdraw-confirm" v-model="confirmation" required autocomplete="off" :disabled="pending" />
      <p v-if="error" role="alert" class="withdraw-error">{{ error }}</p>
      <div class="withdraw-actions">
        <button type="button" class="cancel-btn" :disabled="pending" @click="dialog.close()">탈퇴 취소</button>
        <button class="confirm-danger" type="submit" :disabled="pending || confirmation !== '회원 탈퇴'">
          {{ pending ? '삭제 중…' : '계정과 모든 기록 삭제' }}
        </button>
      </div>
    </form>
  </dialog>
</template>

<style scoped>
.danger-link {
  color: var(--status-danger-ink);
}
dialog {
  width: min(92vw, 420px);
  max-height: 90dvh;
  border: 0;
  border-radius: 24px;
  padding: 28px;
  background: #FFFFFF;
  color: var(--ink-primary);
  box-shadow: 0 24px 64px rgba(20, 20, 22, 0.18);
}
dialog::backdrop {
  background: rgba(20, 20, 22, 0.45);
  backdrop-filter: blur(6px);
}
.withdraw-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.withdraw-form h2 {
  margin: 0;
  font-size: 20px;
  font-weight: 800;
  letter-spacing: -0.02em;
}
.withdraw-form p {
  margin: 0;
  font-size: 14px;
  line-height: 1.58;
  color: var(--ink-secondary);
}
.withdraw-form label {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-secondary);
}
.withdraw-form input {
  min-height: 46px;
  padding: 10px 14px;
  border-radius: 12px;
  border: 1px solid var(--hairline);
  background: var(--surface-subtle);
  font-family: inherit;
  font-size: 16px;
}
.withdraw-error {
  color: var(--status-danger-ink) !important;
  font-weight: 600;
}
.withdraw-actions {
  display: flex;
  gap: 8px;
  margin-top: 8px;
}
.cancel-btn {
  min-height: 44px;
  padding: 10px 16px;
  border-radius: 999px;
  border: 1px solid var(--hairline);
  background: #FFFFFF;
  color: var(--ink-primary);
  font-family: inherit;
  font-size: 14px;
  font-weight: 700;
  cursor: pointer;
}
.confirm-danger {
  flex: 1;
  min-height: 44px;
  padding: 10px 16px;
  border-radius: 999px;
  border: none;
  background: var(--status-danger-ink);
  color: #FFFFFF;
  font-family: inherit;
  font-size: 14px;
  font-weight: 700;
  cursor: pointer;
}
.confirm-danger:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
</style>
