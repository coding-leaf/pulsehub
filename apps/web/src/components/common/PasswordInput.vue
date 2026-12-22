<script setup lang="ts">
import { ref } from 'vue';

const model = defineModel<string>({ required: true });

withDefaults(
  defineProps<{
    id: string;
    name?: string;
    autocomplete?: string;
    placeholder?: string;
    minlength?: number;
    maxlength?: number;
    enterkeyhint?: 'enter' | 'done' | 'go' | 'next' | 'previous' | 'search' | 'send';
    required?: boolean;
    disabled?: boolean;
    toggleLabel?: string;
  }>(),
  {
    name: undefined,
    autocomplete: undefined,
    placeholder: '',
    minlength: undefined,
    maxlength: undefined,
    enterkeyhint: undefined,
    required: false,
    disabled: false,
    toggleLabel: '密码',
  },
);

const visible = ref(false);
</script>

<template>
  <div class="relative mt-1.5">
    <input
      :id="id"
      v-model="model"
      :name="name"
      :type="visible ? 'text' : 'password'"
      :autocomplete="autocomplete"
      :minlength="minlength"
      :maxlength="maxlength"
      :enterkeyhint="enterkeyhint"
      :required="required"
      :disabled="disabled"
      :placeholder="placeholder"
      class="w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] py-2 pr-14 pl-3.5 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none disabled:opacity-60"
    />
    <button
      type="button"
      :aria-pressed="visible"
      :aria-label="visible ? `隐藏${toggleLabel}` : `显示${toggleLabel}`"
      class="absolute inset-y-0 right-1.5 my-auto rounded-lg px-2 py-1 text-[11px] font-medium text-[var(--ph-text-muted)] transition-colors hover:text-[var(--ph-text)]"
      @click="visible = !visible"
    >
      {{ visible ? '隐藏' : '显示' }}
    </button>
  </div>
</template>
