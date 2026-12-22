<script setup>
import { Eye, EyeOff } from 'lucide-vue-next'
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
      <component :is="shown ? EyeOff : Eye" :size="20" />
    </button>
  </div>
</template>
