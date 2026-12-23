<script setup>
import { ref, watch } from 'vue'
import { Eye, EyeOff } from 'lucide-vue-next'

const props = defineProps({
  id: { type: String, required: true },
  toggleLabel: { type: String, required: true },
  autocomplete: { type: String, required: true },
  revision: { type: Number, default: 0 },
  disabled: Boolean,
  invalid: Boolean,
  describedby: { type: String, default: undefined },
  minlength: { type: Number, default: undefined },
  maxlength: { type: Number, default: 32 },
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
    <input
      :id="id"
      ref="input"
      v-model="value"
      :type="shown ? 'text' : 'password'"
      :autocomplete="autocomplete"
      :disabled="disabled"
      :minlength="minlength"
      :maxlength="maxlength"
      :aria-invalid="invalid ? 'true' : undefined"
      :aria-describedby="describedby"
      required
      @input="emit('edit')"
    />
    <button
      type="button"
      :disabled="disabled"
      :aria-controls="id"
      :aria-pressed="shown"
      :aria-label="toggleLabel"
      @click="shown = !shown"
    >
      <EyeOff v-if="shown" :size="18" aria-hidden="true" />
      <Eye v-else :size="18" aria-hidden="true" />
    </button>
  </div>
</template>

<style scoped>
.secret-row {
  position: relative;
  display: flex;
  align-items: center;
}
.secret-row input {
  width: 100%;
  min-height: 48px;
  padding: 12px 48px 12px 16px;
  border-radius: 14px;
  border: 1px solid var(--hairline);
  background: var(--surface-subtle);
  color: var(--ink-primary);
  font-family: inherit;
  font-size: 15px;
  transition: border-color 0.2s ease, background 0.2s ease;
}
.secret-row input:focus {
  background: #FFFFFF;
  border-color: var(--ink-primary);
  outline: none;
}
.secret-row button {
  position: absolute;
  right: 4px;
  width: 40px;
  height: 40px;
  border: none;
  border-radius: 10px;
  background: transparent;
  color: var(--ink-muted);
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}
.secret-row button:hover {
  color: var(--ink-primary);
}
</style>
