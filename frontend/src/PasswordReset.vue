<script setup>
import { computed, nextTick, ref } from 'vue'
import PasswordField from './PasswordField.vue'
import { authRequest, authMessage, passwordChecks, validPassword } from './auth.js'

const props = defineProps({
  token: { type: String, default: '' },
  initialEmail: { type: String, default: '' },
  cancelLabel: { type: String, default: '로그인으로 돌아가기' },
})
const emit = defineEmits(['cancel', 'completed'])
const email = ref(props.initialEmail || '')
const replacement = ref('')
const confirmation = ref('')
const busy = ref(false)
const error = ref('')
const sent = ref(false)
const heading = ref(null)
const alert = ref(null)
const revision = ref(0)
const checks = computed(() => passwordChecks(replacement.value))

defineExpose({ focus: () => heading.value?.focus() })

async function submit() {
  if (busy.value || sent.value) return
  error.value = ''
  revision.value++
  if (props.token && (!validPassword(replacement.value) || replacement.value !== confirmation.value)) {
    error.value = '새 비밀번호는 공백 없이 영문과 숫자를 포함해 8~32자로 입력하고, 확인란에도 동일하게 입력해 주세요.'
    await nextTick()
    alert.value?.focus()
    return
  }
  busy.value = true
  try {
    if (props.token) {
      await authRequest('/password-resets/complete', {
        method: 'POST', body: { token: props.token, newPassword: replacement.value },
      })
      replacement.value = ''
      confirmation.value = ''
      emit('completed')
    } else {
      await authRequest('/password-resets', { method: 'POST', body: { email: email.value.trim() } })
      sent.value = true
      email.value = ''
      await nextTick()
      heading.value?.focus()
    }
  } catch (e) {
    error.value = authMessage(e)
    await nextTick()
    alert.value?.focus()
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section class="auth-panel centered-panel animate-pop-in">
    <span class="eyebrow-tag"><span class="brand-dot"></span> 계정 복구</span>
    <h1 ref="heading" tabindex="-1">{{ token ? '새 비밀번호 설정' : '비밀번호 재설정' }}</h1>
    <p class="auth-sub">
      {{ token ? '사용할 새 비밀번호를 입력해 주세요.' : '가입한 이메일을 입력하시면 재설정 링크를 보내드려요.' }}
    </p>

    <p v-if="sent" class="banner-notice" role="status">
      요청을 받았어요. 가입한 주소라면 메일함에서 링크를 확인해 주세요.
    </p>
    <p v-if="error" class="banner-alert" id="reset-error" ref="alert" role="alert" tabindex="-1">{{ error }}</p>

    <form v-if="!sent" class="auth-form" :aria-busy="busy" @submit.prevent="submit">
      <template v-if="token">
        <div class="field-group">
          <label for="reset-new">새 비밀번호</label>
          <PasswordField
            id="reset-new"
            :invalid="!!error && !validPassword(replacement)"
            :describedby="error ? 'reset-rule reset-error' : 'reset-rule'"
            v-model="replacement"
            :revision="revision"
            toggle-label="새 비밀번호 표시"
            autocomplete="new-password"
            :disabled="busy"
            @edit="error = ''"
          />
          <div id="reset-rule" class="pw-checklist" aria-live="polite">
            <span class="pw-chip" :class="{ ok: checks.length }">8~32자</span>
            <span class="pw-chip" :class="{ ok: checks.letter }">영문</span>
            <span class="pw-chip" :class="{ ok: checks.number }">숫자</span>
            <span class="pw-chip" :class="{ ok: checks.noSpace }">공백 없음</span>
          </div>
        </div>

        <div class="field-group">
          <label for="reset-confirmation">새 비밀번호 확인</label>
          <PasswordField
            id="reset-confirmation"
            :invalid="!!error && replacement !== confirmation"
            :describedby="error ? 'reset-error' : undefined"
            v-model="confirmation"
            :revision="revision"
            toggle-label="새 비밀번호 확인 표시"
            autocomplete="new-password"
            :disabled="busy"
            @edit="error = ''"
          />
        </div>
      </template>

      <div v-else class="field-group">
        <label for="reset-email">가입한 이메일</label>
        <input
          id="reset-email"
          v-model="email"
          class="field-input"
          type="email"
          autocomplete="email"
          placeholder="name@example.com"
          maxlength="254"
          :aria-invalid="error && !email.includes('@') ? 'true' : undefined"
          :aria-describedby="error ? 'reset-error' : undefined"
          required
          :disabled="busy"
          @input="error = ''"
        />
      </div>

      <button class="btn-pill-primary" type="submit" :disabled="busy">
        {{ token ? '새 비밀번호 저장하기' : '재설정 링크 요청하기' }}
      </button>
    </form>

    <button type="button" class="inline-link" style="align-self: flex-start" :disabled="busy" @click="emit('cancel')">
      {{ cancelLabel }}
    </button>
  </section>
</template>

<style scoped src="./shell.css"></style>
