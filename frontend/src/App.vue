<script setup>
import { computed, nextTick, onMounted, ref } from 'vue'
import WithdrawAccount from './WithdrawAccount.vue'
import RecordFlow from './records/RecordFlow.vue'
import HealthStatus from './HealthStatus.vue'
import { providers, providerStatus, beginSocial, readSocialOutcome, sessionCheckedSocialOutcome } from './social.js'
import PasswordField from './PasswordField.vue'
import PasswordReset from './PasswordReset.vue'
import { readRememberedEmail, storeRememberedEmail } from './rememberedEmail.js'
import {
  authRequest,
  authMessage,
  fetchAccountProfile,
  unlinkSocialProvider,
  passwordChecks,
  validPassword,
} from './auth.js'

const diagnostic = import.meta.env.DEV
  && new URLSearchParams(window.location.search).get('view') === 'health'
const member = ref(null)
const accountProfile = ref(null)
const profileLoading = ref(false)
const unlinkingProvider = ref('')
const flow = ref(null)
const initialReset = diagnostic ? '' : new URLSearchParams(window.location.hash.slice(1)).get('reset')
const resetToken = ref(initialReset || '')
const resetInitialEmail = ref('')
const resetForm = ref(null)
const resetOpen = ref(initialReset !== null && initialReset !== '')
if (initialReset !== null && initialReset !== '') {
  const clean = new URL(window.location.href)
  clean.hash = ''
  window.history.replaceState(null, '', clean)
}
const mode = ref('login')
const state = ref('loading')
const remembered = diagnostic ? '' : readRememberedEmail()
const email = ref(remembered)
const remember = ref(Boolean(remembered))
const hideRevision = ref(0)
const changeOpen = ref(false)
const currentPassword = ref('')
const currentField = ref(null)
const password = ref('')
const confirmation = ref('')
const newPasswordChecks = computed(() => passwordChecks(password.value))
const error = ref('')
const errorField = ref('')
const notice = ref('')
const socialAvailability = ref({})
const socialStatus = ref('loading')
const socialConfigured = computed(() => Object.values(socialAvailability.value).some(Boolean))
const linkedProviders = computed(() => accountProfile.value?.linkedProviders ?? [])
const canUnlinkSocial = computed(() => Boolean(member.value?.email) || linkedProviders.value.length > 1)
const visibleSocialProviders = computed(() =>
  Object.entries(providers).filter(([provider]) =>
    socialAvailability.value[provider] || linkedProviders.value.includes(provider)),
)
const socialPasswordField = ref(null)
const socialTrigger = ref(null)
const socialLink = ref('')
const socialPassword = ref('')
const socialMessage = ref('')
const socialMessages = {
  linked: '소셜 계정을 연결했어요. 다음부터 이 제공자로 로그인할 수 있어요.',
  'signed-in': '연결한 소셜 계정으로 로그인했어요.',
  'link-conflict': '이미 다른 계정에 연결되어 있거나 기존 연결과 일치하지 않아요.',
  failed: '소셜 로그인을 완료하지 못했어요. 다시 시도해 주세요.',
}
const busy = ref(false)
const emailField = ref(null)
const passwordField = ref(null)
const confirmationField = ref(null)
const heading = computed(() => mode.value === 'signup' ? '계정을 만들어 볼까요?' : '이메일로 로그인해 주세요')

function formatJoinDate(iso) {
  if (!iso) return ''
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return ''
  return `${date.getFullYear()}년 ${date.getMonth() + 1}월 ${date.getDate()}일 가입`
}

async function loadAccountProfile() {
  if (!member.value) {
    accountProfile.value = null
    return
  }
  profileLoading.value = true
  try {
    accountProfile.value = await fetchAccountProfile()
  } catch (e) {
    if (e?.status === 401) {
      await returnToLogin('로그인 상태가 바뀌었어요. 다시 로그인해 주세요.')
    }
  } finally {
    profileLoading.value = false
  }
}

function onNavigate(tab) {
  resetSocialLink()
  if (tab === 'account') loadAccountProfile()
}

function clearError() {
  error.value = ''
  errorField.value = ''
}

function onEdit(field) {
  if (!errorField.value || errorField.value === field
      || field === 'password' && errorField.value === 'confirmation') clearError()
}

async function fieldError(field, message) {
  const fields = { email: emailField, current: currentField, password: passwordField, confirmation: confirmationField }
  error.value = message
  errorField.value = field
  await nextTick()
  fields[field]?.value?.focus()
}

async function restore() {
  if (diagnostic) return
  state.value = 'loading'
  clearError()
  try {
    member.value = await authRequest('/sessions/current')
    state.value = 'ready'
    loadAccountProfile()
  } catch (e) {
    if (e.status === 401) state.value = 'ready'
    else {
      state.value = 'unavailable'
      error.value = authMessage(e)
    }
  }
}

async function switchMode(value, message = '') {
  resetSocialLink()
  mode.value = value
  hideRevision.value++
  password.value = ''
  confirmation.value = ''
  clearError()
  notice.value = message
  await nextTick()
  emailField.value?.focus()
}

async function openReset(prefillEmail = '') {
  resetSocialLink()
  hideRevision.value++
  password.value = ''
  confirmation.value = ''
  clearError()
  notice.value = ''
  resetToken.value = ''
  resetInitialEmail.value = typeof prefillEmail === 'string' ? prefillEmail : ''
  resetOpen.value = true
  await nextTick()
  resetForm.value?.focus()
}

async function closeReset(completed = false) {
  resetToken.value = ''
  resetInitialEmail.value = ''
  resetOpen.value = false
  if (completed) {
    state.value = 'ready'
    await returnToLogin('비밀번호를 재설정했어요. 새 비밀번호로 로그인해 주세요.')
  } else {
    if (state.value === 'loading') await restore()
    await nextTick()
    if (member.value) flow.value?.focusPanel()
    else emailField.value?.focus()
  }
}

async function submit() {
  if (busy.value) return
  hideRevision.value++
  clearError()
  notice.value = ''
  const signup = mode.value === 'signup'
  if (signup && !validPassword(password.value)) {
    await fieldError('password', '비밀번호는 공백 없이 8~32자이며 영문과 숫자를 각각 하나 이상 포함해야 해요.')
    return
  }
  if (signup && password.value !== confirmation.value) {
    await fieldError('confirmation', '비밀번호가 서로 달라요. 확인 칸을 다시 입력해 주세요.')
    return
  }
  busy.value = true
  try {
    const credentials = { email: email.value.trim(), password: password.value }
    if (signup) {
      await authRequest('/members', { method: 'POST', body: credentials })
      busy.value = false
      await switchMode('login', '가입했어요. 이메일과 비밀번호로 로그인해 주세요.')
    } else {
      resetSocialLink()
      member.value = await authRequest('/sessions', { method: 'POST', body: credentials })
      storeRememberedEmail(remember.value, member.value.email)
      password.value = ''
      confirmation.value = ''
      loadAccountProfile()
      await nextTick()
      flow.value?.focusPanel()
    }
  } catch (e) {
    busy.value = false
    const field = signup && { INVALID_EMAIL: 'email', DUPLICATE_EMAIL: 'email', INVALID_PASSWORD: 'password' }[e.code]
    if (field) await fieldError(field, authMessage(e))
    else error.value = authMessage(e)
  } finally {
    busy.value = false
  }
}

async function removed() {
  remember.value = false
  storeRememberedEmail(false, '')
  await returnToLogin('계정과 모든 기록을 삭제했어요.')
}

async function logout() {
  if (busy.value || flow.value?.leave() === false) return
  busy.value = true
  error.value = ''
  try {
    await authRequest('/sessions/current', { method: 'DELETE' })
    await returnToLogin('로그아웃했어요.')
  } catch (e) {
    error.value = authMessage(e)
  } finally {
    busy.value = false
  }
}

function setRemember(event) {
  remember.value = event.target.checked
  if (!remember.value) storeRememberedEmail(false, '')
}

function setAccountRemember(event) {
  remember.value = event.target.checked
  storeRememberedEmail(remember.value, member.value?.email || '')
}

function resetSocialLink() {
  socialLink.value = ''
  socialPassword.value = ''
  socialTrigger.value = null
  socialMessage.value = ''
}

async function returnToLogin(message) {
  if (location.hash.startsWith('#history')
      || ['#account', '#daily', '#worldcup', '#simulator', '#laundry', '#dex'].includes(location.hash)) {
    history.replaceState(null, '', '#record')
  }
  member.value = null
  accountProfile.value = null
  resetInitialEmail.value = ''
  email.value = remember.value ? readRememberedEmail() : ''
  await changeView(false)
  busy.value = false
  await switchMode('login', message)
}

async function changeView(open) {
  resetSocialLink()
  changeOpen.value = open
  hideRevision.value++
  currentPassword.value = ''
  password.value = ''
  confirmation.value = ''
  clearError()
  await nextTick()
  if (open) currentField.value?.focus()
  else flow.value?.focusPanel()
}

async function changePassword() {
  if (busy.value) return
  clearError()
  hideRevision.value++
  if (!validPassword(password.value)) {
    await fieldError('password', '새 비밀번호는 공백 없이 8~32자이며 영문과 숫자가 각각 필요해요.')
    return
  }
  if (password.value !== confirmation.value) {
    await fieldError('confirmation', '새 비밀번호가 서로 달라요.')
    return
  }
  busy.value = true
  try {
    await authRequest('/members/me/password', {
      method: 'PATCH',
      body: { currentPassword: currentPassword.value, newPassword: password.value },
    })
    await returnToLogin('비밀번호를 변경했어요. 새 비밀번호로 로그인해 주세요.')
  } catch (e) {
    busy.value = false
    if (e.status === 401) {
      await returnToLogin('로그인 시간이 만료됐어요. 다시 로그인해 주세요.')
    } else if (e.code === 'WRONG_CURRENT_PASSWORD') await fieldError('current', authMessage(e))
    else if (e.code === 'SAME_PASSWORD' || e.code === 'INVALID_PASSWORD') await fieldError('password', authMessage(e))
    else error.value = authMessage(e)
  } finally {
    busy.value = false
  }
}

async function refreshSocialStatus() {
  socialStatus.value = 'loading'
  socialAvailability.value = {}
  try {
    socialAvailability.value = await providerStatus()
    socialStatus.value = 'ready'
  } catch {
    socialStatus.value = 'error'
  }
}

async function openSocialLink(provider, trigger) {
  resetSocialLink()
  socialTrigger.value = trigger
  socialLink.value = provider
  socialPassword.value = ''
  hideRevision.value++
  await nextTick()
  socialPasswordField.value?.focus()
}

async function closeSocialLink() {
  const trigger = socialTrigger.value
  resetSocialLink()
  await nextTick()
  trigger?.focus()
}

async function unlinkSocial(provider) {
  if (busy.value || unlinkingProvider.value || !canUnlinkSocial.value) return
  const label = providers[provider] ?? provider
  if (!window.confirm(`${label} 간편 로그인 연결을 해제할까요?`)) return
  unlinkingProvider.value = provider
  clearError()
  socialMessage.value = ''
  try {
    await unlinkSocialProvider(provider)
    await loadAccountProfile()
    socialMessage.value = `${label} 간편 로그인 연결을 해제했어요.`
  } catch (e) {
    if (e?.status === 401) {
      await returnToLogin('로그인 시간이 만료됐어요. 다시 로그인해 주세요.')
    } else {
      error.value = authMessage(e)
    }
  } finally {
    unlinkingProvider.value = ''
  }
}

async function showSocialOutcome(restoration) {
  const unavailable = '소셜 로그인·연결 결과를 확인하지 못했어요. 다시 시도해 주세요.'
  try {
    const outcome = await readSocialOutcome(); await restoration
    socialMessage.value = socialMessages[sessionCheckedSocialOutcome(outcome, member.value)] ?? unavailable
    if (member.value) loadAccountProfile()
  } catch {
    socialMessage.value = unavailable
  }
}

async function socialStart(provider, mode) {
  if (busy.value || !socialAvailability.value[provider]) return
  busy.value = true
  socialMessage.value = ''
  hideRevision.value++
  try {
    const next = await beginSocial(provider, mode, socialPassword.value)
    socialPassword.value = ''
    window.location.assign(next)
  } catch (e) {
    if (mode === 'link' && e?.status === 401) {
      await returnToLogin('로그인 시간이 만료됐어요. 다시 로그인해 주세요.')
    } else {
      socialMessage.value = e?.code === 'WRONG_CURRENT_PASSWORD' ? '현재 비밀번호를 확인해 주세요.'
        : mode === 'login' ? '소셜 로그인을 시작하지 못했어요. 잠시 뒤 다시 시도해 주세요.'
          : '소셜 연결을 시작하지 못했어요. 잠시 뒤 다시 시도해 주세요.'
    }
  } finally {
    busy.value = false
  }
}

onMounted(() => {
  const restoration = resetOpen.value ? Promise.resolve() : restore()
  if (resetOpen.value) nextTick(() => resetForm.value?.focus())
  if (diagnostic) return
  refreshSocialStatus()
  const url = new URL(window.location.href)
  const result = url.searchParams.get('social')
  if (result === 'return') showSocialOutcome(restoration)
  if (result !== null) {
    url.searchParams.delete('social')
    window.history.replaceState(null, '', url)
  }
})
</script>

<template>
  <HealthStatus v-if="diagnostic" />

  <RecordFlow
    v-else-if="member && !changeOpen && !resetOpen"
    ref="flow"
    :member-id="member.memberId"
    :key="member.memberId"
    @navigate="onNavigate"
    @expired="returnToLogin('로그인 상태가 바뀌었어요. 다시 로그인해 주세요.')"
    @logout="logout"
  >
    <div class="account-page animate-pop-in">
      <div>
        <span class="eyebrow-tag"><span class="brand-dot"></span> 내 정보</span>
        <h1 tabindex="-1" style="margin: 8px 0 6px; font-size: 28px; font-weight: 800; letter-spacing: -0.03em">
          계정 관리
        </h1>
        <p class="account-identity">
          내 계정 정보와 로그인 보안, 간편 로그인 연결을 한곳에서 관리할 수 있어요.
        </p>
      </div>

      <p v-if="error" role="alert" class="banner-alert">{{ error }}</p>
      <p v-if="socialMessage" role="status" class="banner-notice">
        {{ socialMessage }}
        <button class="inline-link" type="button" style="margin-left: 8px" @click="socialMessage = ''">안내 닫기</button>
      </p>

      <!-- 1. 프로필 & 활동 요약 -->
      <section class="account-profile-card" aria-label="계정 정보 요약">
        <div class="account-profile-top">
          <span class="account-type-badge">{{ member.email ? '이메일 계정' : '간편 로그인 계정' }}</span>
          <span v-if="accountProfile?.createdAt" class="account-join-date">{{ formatJoinDate(accountProfile.createdAt) }}</span>
        </div>
        <strong class="account-email-title">
          {{ member.email ? member.email : '연결된 소셜 계정으로 이용 중이에요' }}
        </strong>
        <div class="account-stats-grid" :aria-busy="profileLoading">
          <div class="account-stat-item">
            <span class="account-stat-label">저장한 대화</span>
            <strong class="account-stat-value">{{ accountProfile?.recordCount ?? 0 }}건</strong>
          </div>
          <div class="account-stat-item">
            <span class="account-stat-label">분석 완료</span>
            <strong class="account-stat-value">{{ accountProfile?.completedAnalysisCount ?? 0 }}건</strong>
          </div>
          <div class="account-stat-item">
            <span class="account-stat-label">진상 도감</span>
            <strong class="account-stat-value">
              {{ accountProfile?.unlockedDexCount ?? 0 }}/{{ accountProfile?.totalDexCount ?? 32 }}종
            </strong>
          </div>
        </div>
      </section>

      <!-- 2. 로그인 및 보안 -->
      <section class="account-section" aria-label="로그인 및 보안">
        <strong class="account-section-title">로그인 및 보안</strong>

        <div v-if="member.email" class="account-row">
          <div class="account-row-copy">
            <strong>비밀번호 변경</strong>
            <small>보안을 위해 주기적으로 바꾸는 것을 권장해요. 변경하면 모든 기기에서 로그아웃돼요.</small>
          </div>
          <button class="btn-pill-secondary" type="button" :disabled="busy" @click="changeView(true)">
            비밀번호 변경
          </button>
        </div>

        <div v-if="member.email" class="account-row">
          <div class="account-row-copy">
            <strong>비밀번호 재설정 메일</strong>
            <small>비밀번호가 기억나지 않을 때 가입 이메일로 복구 링크를 받을 수 있어요.</small>
          </div>
          <button class="btn-pill-secondary" type="button" :disabled="busy" @click="openReset(member.email)">
            재설정 메일 받기
          </button>
        </div>

        <div v-if="member.email" class="account-row">
          <div class="account-row-copy">
            <label for="account-remember-email" class="account-row-label">이 기기에서 이메일 기억하기</label>
            <small>다음에 로그인할 때 이메일 주소를 자동으로 채워 줘요.</small>
          </div>
          <input
            id="account-remember-email"
            type="checkbox"
            class="account-checkbox"
            :checked="remember"
            :disabled="busy"
            @change="setAccountRemember"
          />
        </div>

        <div class="account-row">
          <div class="account-row-copy">
            <strong>현재 기기 로그아웃</strong>
            <small>공용 기기나 다른 사람의 기기에서는 사용 후 로그아웃해 주세요.</small>
          </div>
          <button type="button" class="btn-pill-secondary" :disabled="busy" @click="logout">로그아웃</button>
        </div>
      </section>

      <!-- 3. 간편 로그인 연결 -->
      <section class="account-section" aria-label="간편 로그인 연결">
        <strong class="account-section-title">간편 로그인 연결</strong>
        <p class="account-identity" style="font-size: 13px">
          {{ member.email ? '이메일 계정에 간편 로그인을 연결하거나 해제할 수 있어요.' : '현재 연결된 간편 로그인 계정을 확인할 수 있어요.' }}
        </p>

        <div v-if="visibleSocialProviders.length" class="social-provider-list">
          <div v-for="[provider, label] in visibleSocialProviders" :key="provider" class="social-provider-row">
            <div class="social-provider-info">
              <strong>{{ label }}</strong>
              <span class="provider-pill" :class="{ linked: linkedProviders.includes(provider) }">
                {{ linkedProviders.includes(provider) ? '연결됨' : '미연결' }}
              </span>
            </div>
            <div class="social-provider-actions">
              <template v-if="linkedProviders.includes(provider)">
                <button
                  v-if="canUnlinkSocial"
                  type="button"
                  class="btn-pill-secondary btn-compact"
                  :disabled="busy || unlinkingProvider === provider"
                  @click="unlinkSocial(provider)"
                >
                  {{ unlinkingProvider === provider ? '해제 중…' : '연결 해제' }}
                </button>
                <span v-else class="provider-lock-note">유일한 로그인 수단</span>
              </template>
              <button
                v-else-if="member.email && socialAvailability[provider]"
                type="button"
                class="btn-pill-secondary btn-compact"
                :disabled="busy"
                @click="openSocialLink(provider, $event.currentTarget)"
              >
                {{ label }} 연결
              </button>
            </div>
          </div>
        </div>

        <small v-if="socialStatus === 'ready' && !socialConfigured && !linkedProviders.length" class="field-help">
          외부 제공자 설정이 없어 연결할 수 없어요.
        </small>
        <small v-if="socialStatus === 'loading'" role="status" class="field-help">소셜 제공자 상태를 확인하고 있어요.</small>
        <div v-if="socialStatus === 'error'" class="account-links">
          <small role="status" class="field-help">지금은 소셜 제공자 상태를 확인할 수 없어요.</small>
          <button class="inline-link" type="button" @click="refreshSocialStatus">제공자 상태 다시 확인</button>
        </div>

        <form v-if="socialLink" class="auth-form" @submit.prevent="socialStart(socialLink, 'link')">
          <div class="field-group">
            <label for="link-password">{{ providers[socialLink] }} 연결을 위한 현재 비밀번호</label>
            <PasswordField
              id="link-password"
              toggle-label="소셜 연결용 현재 비밀번호 표시"
              ref="socialPasswordField"
              v-model="socialPassword"
              autocomplete="current-password"
              :maxlength="128"
              :revision="hideRevision"
              :disabled="busy"
            />
          </div>
          <div class="account-links">
            <button type="submit" class="btn-pill-primary" style="width: auto; padding: 0 22px" :disabled="busy">
              {{ providers[socialLink] }} 연결 계속하기
            </button>
            <button type="button" class="inline-link" :disabled="busy" @click="closeSocialLink">취소</button>
          </div>
        </form>
      </section>

      <!-- 4. 개인정보 및 기록 보관 -->
      <section class="account-section" aria-label="개인정보 및 기록 보관">
        <strong class="account-section-title">개인정보 및 기록 보관</strong>
        <ul class="account-info-list">
          <li>저장한 녹음 원본과 대화 대본은 본인 계정에서만 비공개로 보관돼요.</li>
          <li>내 기록 상세 화면에서 녹음 원본만 따로 삭제하거나 기록 전체를 언제든 지울 수 있어요.</li>
        </ul>
      </section>

      <!-- 5. 계정 탈퇴 -->
      <section class="account-section" aria-label="계정 탈퇴">
        <div class="account-row">
          <div class="account-row-copy">
            <strong>계정 탈퇴</strong>
            <small>탈퇴하면 계정과 저장된 모든 녹음·대본·분석 기록이 영구 삭제되며 복구할 수 없어요.</small>
          </div>
          <WithdrawAccount
            :member="member"
            :disabled="busy"
            @removed="removed"
            @expired="returnToLogin('로그인 상태가 바뀌었어요. 다시 로그인해 주세요.')"
          />
        </div>
      </section>
    </div>
  </RecordFlow>

  <div v-else class="auth-shell">
    <a class="skip" href="#main-content">본문으로 바로가기</a>
    <div class="aura-backdrop" aria-hidden="true"></div>

    <header class="auth-header">
      <a href="/" class="brand-link">
        <span class="brand-dot"></span>
        <span>진상규명</span>
      </a>
      <button v-if="member" type="button" class="header-ghost" :disabled="busy" @click="logout">로그아웃</button>
    </header>

    <main id="main-content" class="auth-main" tabindex="-1">
      <p v-if="socialMessage" role="status" class="banner-notice" style="margin-bottom: 16px">
        {{ socialMessage }}
        <button class="inline-link" type="button" style="margin-left: 8px" @click="socialMessage = ''">안내 닫기</button>
      </p>

      <PasswordReset
        v-if="resetOpen"
        ref="resetForm"
        :token="resetToken"
        :initial-email="resetInitialEmail"
        :cancel-label="member ? '내 정보로 돌아가기' : '로그인으로 돌아가기'"
        @cancel="closeReset()"
        @completed="closeReset(true)"
      />

      <section v-else-if="state === 'loading'" class="auth-panel centered-panel" aria-busy="true">
        <h1>로그인 상태를 확인하고 있어요</h1>
        <p class="auth-sub">잠시만 기다려 주세요.</p>
      </section>

      <section v-else-if="state === 'unavailable'" class="auth-panel centered-panel">
        <h1>서버 연결을 확인해 주세요</h1>
        <p role="alert" class="banner-alert">{{ error }}</p>
        <button type="button" class="btn-pill-primary" @click="restore">다시 확인</button>
      </section>

      <section v-else-if="member && changeOpen" class="auth-panel centered-panel animate-pop-in">
        <h1>비밀번호 변경</h1>
        <p class="auth-sub">현재 비밀번호를 확인한 뒤 변경해요. 변경하면 다시 로그인해야 해요.</p>
        <p v-if="error" id="change-error" role="alert" class="banner-alert">{{ error }}</p>
        <form class="auth-form" :aria-busy="busy" @submit.prevent="changePassword">
          <div class="field-group">
            <label for="change-current">현재 비밀번호</label>
            <PasswordField
              id="change-current"
              toggle-label="현재 비밀번호 표시"
              ref="currentField"
              v-model="currentPassword"
              autocomplete="current-password"
              :maxlength="128"
              :revision="hideRevision"
              :disabled="busy"
              :invalid="errorField === 'current'"
              :describedby="errorField === 'current' ? 'change-error' : undefined"
              @edit="onEdit('current')"
            />
          </div>
          <div class="field-group">
            <label for="change-new">새 비밀번호</label>
            <PasswordField
              id="change-new"
              toggle-label="새 비밀번호 표시"
              ref="passwordField"
              v-model="password"
              autocomplete="new-password"
              :revision="hideRevision"
              :disabled="busy"
              :invalid="errorField === 'password'"
              :describedby="errorField === 'password' ? 'change-pw-rule change-error' : 'change-pw-rule'"
              @edit="onEdit('password')"
            />
            <div id="change-pw-rule" class="pw-checklist" aria-live="polite">
              <span class="pw-chip" :class="{ ok: newPasswordChecks.length }">8~32자</span>
              <span class="pw-chip" :class="{ ok: newPasswordChecks.letter }">영문</span>
              <span class="pw-chip" :class="{ ok: newPasswordChecks.number }">숫자</span>
              <span class="pw-chip" :class="{ ok: newPasswordChecks.noSpace }">공백 없음</span>
            </div>
          </div>
          <div class="field-group">
            <label for="change-confirmation">새 비밀번호 확인</label>
            <PasswordField
              id="change-confirmation"
              toggle-label="새 비밀번호 확인 표시"
              ref="confirmationField"
              v-model="confirmation"
              autocomplete="new-password"
              :revision="hideRevision"
              :disabled="busy"
              :invalid="errorField === 'confirmation'"
              :describedby="errorField === 'confirmation' ? 'change-error' : undefined"
              @edit="onEdit('confirmation')"
            />
          </div>
          <button class="btn-pill-primary" type="submit" :disabled="busy">
            {{ busy ? '변경 중…' : '비밀번호 변경' }}
          </button>
        </form>
        <button class="inline-link" type="button" :disabled="busy" @click="changeView(false)">내 정보로 돌아가기</button>
      </section>

      <div v-else class="auth-grid animate-pop-in">
        <section class="auth-intro">
          <span class="eyebrow-tag"><span class="brand-dot"></span> 진상규명 · AI 대화 판정</span>
          <h2>
            방금 그 말,<br />
            <span class="text-accent-gradient">진상일까</span><br />
            판정해 드려요
          </h2>
          <p>
            직원도 고객도 같은 기준으로 살펴, 누가 선을 넘었는지 근거와 대응 문구까지 정리해요.
          </p>
        </section>

        <section class="auth-panel">
          <h1 class="auth-panel-title">{{ heading }}</h1>
          <p v-if="mode === 'signup'" class="auth-sub">이메일과 비밀번호만 있으면 바로 시작해요.</p>
          <p v-if="notice" role="status" class="banner-notice">{{ notice }}</p>
          <p v-if="error" id="auth-error" role="alert" class="banner-alert">{{ error }}</p>

          <form class="auth-form" :aria-busy="busy" @submit.prevent="submit">
            <div class="field-group">
              <label for="email">이메일</label>
              <input
                id="email"
                ref="emailField"
                v-model="email"
                class="field-input"
                type="email"
                inputmode="email"
                autocomplete="username"
                maxlength="254"
                required
                :disabled="busy"
                placeholder="name@example.com"
                :aria-invalid="errorField === 'email' ? 'true' : undefined"
                :aria-describedby="errorField === 'email' ? 'auth-error' : undefined"
                @input="onEdit('email')"
              />
            </div>

            <div class="field-group">
              <label for="password">비밀번호</label>
              <PasswordField
                id="password"
                toggle-label="비밀번호 표시"
                ref="passwordField"
                v-model="password"
                :maxlength="mode === 'signup' ? 32 : 128"
                :revision="hideRevision"
                :disabled="busy"
                :invalid="errorField === 'password'"
                :describedby="mode === 'signup' ? (errorField === 'password' ? 'password-help auth-error' : 'password-help') : undefined"
                :autocomplete="mode === 'signup' ? 'new-password' : 'current-password'"
                @edit="onEdit('password')"
              />
              <template v-if="mode === 'signup'">
                <div class="pw-checklist" aria-live="polite">
                  <span class="pw-chip" :class="{ ok: newPasswordChecks.length }">8~32자</span>
                  <span class="pw-chip" :class="{ ok: newPasswordChecks.letter }">영문</span>
                  <span class="pw-chip" :class="{ ok: newPasswordChecks.number }">숫자</span>
                  <span class="pw-chip" :class="{ ok: newPasswordChecks.noSpace }">공백 없음</span>
                </div>
                <small id="password-help" class="field-help">영문·숫자 필수, 8~32자 (특수문자 가능, 공백 제외)</small>
              </template>
            </div>

            <div v-if="mode === 'signup'" class="field-group">
              <label for="confirmation">비밀번호 확인</label>
              <PasswordField
                id="confirmation"
                toggle-label="비밀번호 확인 표시"
                ref="confirmationField"
                v-model="confirmation"
                autocomplete="new-password"
                :revision="hideRevision"
                :disabled="busy"
                :invalid="errorField === 'confirmation'"
                :describedby="errorField === 'confirmation' ? 'auth-error' : undefined"
                @edit="onEdit('confirmation')"
              />
            </div>

            <div v-else class="remember-row">
              <input id="remember-email" type="checkbox" :checked="remember" :disabled="busy" @change="setRemember" />
              <label for="remember-email">이 기기에서 이메일 기억하기</label>
            </div>

            <button class="btn-pill-primary" type="submit" :disabled="busy">
              {{ busy ? '확인 중…' : mode === 'signup' ? '가입하기' : '로그인' }}
            </button>
          </form>

          <div class="account-links auth-link-row">
            <button v-if="mode === 'login'" type="button" class="inline-link" :disabled="busy" @click="openReset()">
              비밀번호를 잊으셨나요?
            </button>
            <span v-else></span>
            <button type="button" class="inline-link" :disabled="busy" @click="switchMode(mode === 'signup' ? 'login' : 'signup')">
              {{ mode === 'signup' ? '이미 계정이 있어요' : '처음이신가요?' }}
            </button>
          </div>

          <div class="social-block">
            <div class="social-divider"><span>간편 로그인</span></div>
            <div v-if="socialConfigured" class="social-icon-row">
              <button
                v-for="(label, provider) in providers"
                :key="provider"
                type="button"
                class="social-icon-btn"
                :class="'is-' + provider"
                :disabled="busy || !socialAvailability[provider]"
                :aria-label="label + '로 계속하기'"
                :title="label + '로 계속하기'"
                @click="socialStart(provider, 'login')"
              >
                <svg v-if="provider === 'google'" viewBox="0 0 24 24" width="22" height="22" aria-hidden="true">
                  <path fill="#4285F4" d="M21.8 12.2c0-.7-.1-1.4-.2-2H12v3.8h5.5c-.2 1.2-1 2.3-2.1 3v2.5h3.4c2-1.8 3-4.5 3-7.3z" />
                  <path fill="#34A853" d="M12 22c2.8 0 5.1-.9 6.8-2.5l-3.4-2.5c-.9.6-2.1 1-3.4 1-2.6 0-4.9-1.8-5.7-4.2H2.8v2.6C4.5 19.8 8 22 12 22z" />
                  <path fill="#FBBC05" d="M6.3 13.8c-.2-.6-.3-1.2-.3-1.8s.1-1.2.3-1.8V7.6H2.8C2.1 9 1.8 10.5 1.8 12s.3 3 1 4.4l3.5-2.6z" />
                  <path fill="#EA4335" d="M12 6c1.5 0 2.9.5 3.9 1.5l2.9-2.9C17.1 3 14.8 2 12 2 8 2 4.5 4.2 2.8 7.6l3.5 2.6C7.1 7.8 9.4 6 12 6z" />
                </svg>
                <svg v-else-if="provider === 'kakao'" viewBox="0 0 24 24" width="22" height="22" aria-hidden="true">
                  <path fill="#191919" d="M12 3.5C6.8 3.5 2.5 6.8 2.5 10.9c0 2.6 1.7 4.9 4.3 6.2l-1 3.7c-.1.3.2.5.5.4l4.4-2.9c.4.1.9.1 1.3.1 5.2 0 9.5-3.3 9.5-7.5S17.2 3.5 12 3.5z" />
                </svg>
                <svg v-else-if="provider === 'naver'" viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
                  <path fill="#FFFFFF" d="M15.6 12.6L8.2 3H3v18h5.4v-9.6L15.8 21H21V3h-5.4v9.6z" />
                </svg>
                <span v-else>{{ label[0] }}</span>
              </button>
            </div>
            <small v-if="socialStatus === 'ready' && !socialConfigured" class="social-hint">외부 로그인 설정이 없어 이메일 로그인을 사용해 주세요.</small>
            <small v-if="socialStatus === 'loading'" class="social-hint" role="status">간편 로그인 상태를 확인하고 있어요.</small>
            <div v-if="socialStatus === 'error'" class="social-hint">
              <small role="status">간편 로그인 상태를 확인하지 못했어요.</small>
              <button class="inline-link" type="button" @click="refreshSocialStatus">다시 확인</button>
            </div>
          </div>
        </section>
      </div>
    </main>

    <footer class="auth-footer">
      <span>진상규명</span>
      <span>개인정보가 없는 대화로 안전하게 이용해 주세요.</span>
    </footer>
  </div>
</template>

<style scoped src="./shell.css"></style>
