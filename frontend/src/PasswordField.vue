<script setup>
import { ref, watch } from 'vue'

const props = defineProps({
  id: { type: String, required: true },
  toggleLabel: { type: String, required: true },
  autocomplete: { type: String, required: true },
  revision: { type: Number, default: 0 },
  disabled: Boolean,
  invalid: Boolean,
  describedby: { type: String, default: undefined },
  minlength: { type: Number, default: undefined },
})
const emit = defineEmits(['edit'])
const value = defineModel({ type: String, required: true })
const shown = ref(false)
const input = ref(null)
watch(() => props.revision, () => { shown.value = false })
defineExpose({ focus: () => input.value?.focus() })
</script>

<template>
  <div class="secret-row">
    <input :id="id" ref="input" v-model="value" :type="shown ? 'text' : 'password'"
      :autocomplete="autocomplete" :disabled="disabled" :minlength="minlength" maxlength="128"
      :aria-invalid="invalid ? 'true' : undefined" :aria-describedby="describedby" required
      @input="emit('edit')" />
    <button type="button" :disabled="disabled" :aria-controls="id" :aria-pressed="shown"
      :aria-label="toggleLabel" @click="shown = !shown">
      {{ shown ? '숨기기' : '보기' }}
    </button>
  </div>
</template>

<style scoped>
.secret-row { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: 8px; }
.secret-row input { min-width: 0; width: 100%; min-height: 44px; box-sizing: border-box; font: inherit;
  padding: 10px 12px; color: #18382c; background: #fbfcfa; border: 1px solid #a7baac; border-radius: 9px; }
.secret-row button { min-height: 44px; padding: 0 11px; color: #1d4a39; background: #e8f0e5; border: 1px solid #bbcbbd; }
.secret-row button:hover { color: #16342b; background: #d9e9d4; }
.secret-row input:focus-visible { outline: 3px solid #067954; outline-offset: 2px; }
</style>
