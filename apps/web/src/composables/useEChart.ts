import * as echarts from 'echarts/core';
import { onMounted, onUnmounted, watch, type Ref, type WatchSource } from 'vue';
import { useThemeStore } from '@/stores/theme';

export interface ChartPalette {
  accent: string;
  accentTop: string;
  accentBottom: string;
  costLine: string;
  gridLine: string;
  textMuted: string;
  textSecondary: string;
  surface: string;
  border: string;
  text: string;
}

export function escapeChartHtml(raw: string): string {
  return raw
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

export function readChartPalette(dark: boolean): ChartPalette {
  const defaults: ChartPalette = {
    accent: dark ? '#4DB6AC' : '#1F7A8C',
    accentTop: dark ? 'rgba(59, 163, 184, 0.24)' : 'rgba(31, 122, 140, 0.20)',
    accentBottom: dark ? 'rgba(59, 163, 184, 0.01)' : 'rgba(31, 122, 140, 0.01)',
    costLine: dark ? '#F59E0B' : '#D97706',
    gridLine: dark ? '#363B42' : '#E5E7EB',
    textMuted: dark ? '#868E96' : '#6B7280',
    textSecondary: dark ? '#B4BAC2' : '#4B5563',
    surface: dark ? '#26292D' : '#FFFFFF',
    border: dark ? '#4A515A' : '#D1D5DB',
    text: dark ? '#F1F3F4' : '#111827',
  };

  if (typeof window === 'undefined') {
    return defaults;
  }

  const styles = window.getComputedStyle(document.documentElement);
  return {
    ...defaults,
    accent: styles.getPropertyValue('--ph-accent').trim() || defaults.accent,
    gridLine: styles.getPropertyValue('--ph-border').trim() || defaults.gridLine,
    textMuted: styles.getPropertyValue('--ph-text-muted').trim() || defaults.textMuted,
    textSecondary: styles.getPropertyValue('--ph-text-secondary').trim() || defaults.textSecondary,
    surface: styles.getPropertyValue('--ph-surface').trim() || defaults.surface,
    border: styles.getPropertyValue('--ph-border-strong').trim() || defaults.border,
    text: styles.getPropertyValue('--ph-text').trim() || defaults.text,
  };
}

export interface UseEChartOptions<TOption extends echarts.EChartsCoreOption> {
  containerEl: Ref<HTMLElement | null>;
  hasData: () => boolean;
  buildOption: (palette: ChartPalette) => TOption;
  watchSources: WatchSource[];
  deep?: boolean;
}

export function useEChart<TOption extends echarts.EChartsCoreOption>(
  options: UseEChartOptions<TOption>,
) {
  const themeStore = useThemeStore();
  let chart: echarts.ECharts | null = null;
  let resizeObserver: ResizeObserver | null = null;

  function isDarkMode(): boolean {
    if (themeStore.isDark) return true;
    if (typeof document !== 'undefined') {
      return document.documentElement.classList.contains('dark');
    }
    return false;
  }

  function renderChart(): void {
    const el = options.containerEl.value;
    if (!el) return;
    if (!options.hasData()) {
      chart?.clear();
      return;
    }

    if (!chart) {
      chart = echarts.init(el);
    }

    const palette = readChartPalette(isDarkMode());
    chart.setOption(options.buildOption(palette), true);
  }

  function observeContainer(): void {
    if (resizeObserver) {
      resizeObserver.disconnect();
      resizeObserver = null;
    }
    const el = options.containerEl.value;
    if (el && typeof ResizeObserver !== 'undefined') {
      resizeObserver = new ResizeObserver(() => {
        if (!chart || !options.containerEl.value) return;
        if (
          options.containerEl.value.clientWidth > 0 &&
          options.containerEl.value.clientHeight > 0
        ) {
          chart.resize();
        }
      });
      resizeObserver.observe(el);
    }
  }

  onMounted(() => {
    renderChart();
    observeContainer();
  });

  watch(
    options.watchSources,
    () => {
      renderChart();
    },
    { deep: options.deep ?? true },
  );

  watch(options.containerEl, (nextEl, prevEl) => {
    if (nextEl !== prevEl) {
      if (chart) {
        chart.dispose();
        chart = null;
      }
      renderChart();
      observeContainer();
    }
  });

  watch(
    () => themeStore.isDark,
    () => {
      renderChart();
    },
  );

  onUnmounted(() => {
    if (resizeObserver) {
      resizeObserver.disconnect();
      resizeObserver = null;
    }
    if (chart) {
      chart.dispose();
      chart = null;
    }
  });

  return {
    renderChart,
  };
}
