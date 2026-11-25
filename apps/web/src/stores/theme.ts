import { defineStore } from 'pinia';
import { computed, ref } from 'vue';

export type ThemeMode = 'light' | 'dark';

const STORAGE_KEY = 'pulsehub-theme-v2';

function readInitialTheme(): ThemeMode {
  if (typeof window === 'undefined') return 'light';
  try {
    const saved = window.localStorage.getItem(STORAGE_KEY);
    if (saved === 'light' || saved === 'dark') {
      return saved;
    }
  } catch {
    // Ignore storage access errors in restricted environments.
  }
  return 'light';
}

let themeSwitchRaf: number | null = null;

function applyTheme(next: ThemeMode, disableTransitions = false): void {
  if (typeof document === 'undefined') return;
  const root = document.documentElement;
  const meta = document.querySelector<HTMLMetaElement>('meta[name="color-scheme"]');
  if (meta) {
    meta.content = next;
  }
  if (disableTransitions) {
    if (themeSwitchRaf !== null) {
      window.cancelAnimationFrame(themeSwitchRaf);
      themeSwitchRaf = null;
    }
    root.classList.add('ph-theme-switching');
  }
  root.classList.toggle('dark', next === 'dark');
  if (disableTransitions) {
    void root.offsetHeight;
    themeSwitchRaf = window.requestAnimationFrame(() => {
      root.classList.remove('ph-theme-switching');
      themeSwitchRaf = null;
    });
  }
}

export const useThemeStore = defineStore('theme', () => {
  const mode = ref<ThemeMode>(readInitialTheme());
  const isDark = computed<boolean>(() => mode.value === 'dark');

  applyTheme(mode.value, false);

  if (typeof window !== 'undefined') {
    window.addEventListener('storage', (ev) => {
      if (ev.key !== STORAGE_KEY) return;
      const synced: ThemeMode = ev.newValue === 'dark' ? 'dark' : 'light';
      mode.value = synced;
      applyTheme(synced, true);
    });
  }

  function setTheme(next: ThemeMode): void {
    mode.value = next;
    applyTheme(next, true);
    if (typeof window === 'undefined') return;
    try {
      window.localStorage.setItem(STORAGE_KEY, next);
    } catch {
      // Ignore storage write errors while keeping current page theme applied.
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
