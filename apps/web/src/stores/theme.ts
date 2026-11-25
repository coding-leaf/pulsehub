import { defineStore } from 'pinia';
import { computed, ref } from 'vue';

export type ThemeMode = 'light' | 'dark';

const STORAGE_KEY = 'pulsehub-theme';

function detectInitialTheme(): ThemeMode {
  if (typeof window === 'undefined') return 'light';
  try {
    const saved = window.localStorage.getItem(STORAGE_KEY);
    if (saved === 'light' || saved === 'dark') {
      return saved;
    }
  } catch {
    // Ignore storage access errors in restricted environments.
  }
  return window.matchMedia?.('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
}

function applyThemeClass(mode: ThemeMode): void {
  if (typeof document === 'undefined') return;
  const root = document.documentElement;
  root.classList.toggle('dark', mode === 'dark');
  root.style.colorScheme = mode;
}

export const useThemeStore = defineStore('theme', () => {
  const mode = ref<ThemeMode>(detectInitialTheme());
  const isDark = computed(() => mode.value === 'dark');

  applyThemeClass(mode.value);

  function setTheme(next: ThemeMode): void {
    mode.value = next;
    applyThemeClass(next);
    if (typeof window !== 'undefined') {
      try {
        window.localStorage.setItem(STORAGE_KEY, next);
      } catch {
        // Ignore storage write errors.
      }
    }
  }

  function toggle(): void {
    setTheme(mode.value === 'dark' ? 'light' : 'dark');
  }

  return {
    mode,
    isDark,
    setTheme,
    toggle,
  };
});
