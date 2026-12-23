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

function hexToRgba(hex: string, alpha: number): string | null {
  const normalized = hex.trim().replace(/^#/, '');
  if (/^[0-9a-f]{3}$/i.test(normalized)) {
    const r = Number.parseInt(normalized[0]! + normalized[0]!, 16);
    const g = Number.parseInt(normalized[1]! + normalized[1]!, 16);
    const b = Number.parseInt(normalized[2]! + normalized[2]!, 16);
    return `rgba(${r}, ${g}, ${b}, ${alpha})`;
  }
  if (/^[0-9a-f]{6}$/i.test(normalized)) {
    const r = Number.parseInt(normalized.slice(0, 2), 16);
    const g = Number.parseInt(normalized.slice(2, 4), 16);
    const b = Number.parseInt(normalized.slice(4, 6), 16);
    return `rgba(${r}, ${g}, ${b}, ${alpha})`;
  }
  return null;
}

export function readChartPalette(dark: boolean): ChartPalette {
  const defaults: ChartPalette = {
    accent: dark ? '#4DB6AC' : '#1A6B7B',
    accentTop: dark ? 'rgba(77, 182, 172, 0.24)' : 'rgba(26, 107, 123, 0.20)',
    accentBottom: dark ? 'rgba(77, 182, 172, 0.01)' : 'rgba(26, 107, 123, 0.01)',
    costLine: dark ? '#FBBF24' : '#B45309',
    gridLine: dark ? '#363B42' : '#E5E7EB',
    textMuted: dark ? '#9AA1AA' : '#5B6472',
    textSecondary: dark ? '#B4BAC2' : '#4B5563',
    surface: dark ? '#26292D' : '#FFFFFF',
    border: dark ? '#4A515A' : '#D1D5DB',
    text: dark ? '#F1F3F4' : '#111827',
  };

  if (typeof window === 'undefined') {
    return defaults;
  }

  const styles = window.getComputedStyle(document.documentElement);
  const accent = styles.getPropertyValue('--ph-accent').trim() || defaults.accent;
  const costLine = styles.getPropertyValue('--ph-warning').trim() || defaults.costLine;
  const accentTop = hexToRgba(accent, dark ? 0.24 : 0.2) ?? defaults.accentTop;
  const accentBottom = hexToRgba(accent, 0.01) ?? defaults.accentBottom;

  return {
    accent,
    accentTop,
    accentBottom,
    costLine,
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
