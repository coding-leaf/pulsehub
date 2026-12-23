// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, h, nextTick, ref, type App } from 'vue';
import ReportBody from '@/components/reports/ReportBody.vue';
import type { CitationItem } from '@/types/events';
import type { ReportBulletPoint, ReportSection } from '@/types/reports';

const RouterLinkStub = defineComponent({
  name: 'RouterLink',
  props: { to: { type: [String, Object], required: true } },
  setup(props, { slots }) {
    return () =>
      h('a', { href: typeof props.to === 'string' ? props.to : '#' }, slots.default?.());
  },
});

const REPORT_CITATIONS: CitationItem[] = [
  {
    cite_id: 'A1-S1',
    article_id: 'art_1',
    url: 'https://example.com/a1',
    source_name: '来源甲',
    title: '行业动态报道甲',
    verbatim_quote: '来源甲第一句摘录。',
  },
  {
    cite_id: 'A1-S2',
    article_id: 'art_1',
    url: 'https://example.com/a1',
    source_name: '来源甲',
    title: '行业动态报道甲',
    verbatim_quote: '来源甲第二句摘录。',
  },
  {
    cite_id: 'A2-S1',
    article_id: 'art_2',
    url: 'https://example.com/a2',
    source_name: '来源乙',
    title: '政策解读报道乙',
    verbatim_quote: '来源乙关键摘录。',
  },
];

describe('ReportBody', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;

  beforeEach(() => {
    vi.useFakeTimers();
    Element.prototype.scrollIntoView = vi.fn();
  });

  afterEach(() => {
    vi.useRealTimers();
    if (app) {
      app.unmount();
      app = null;
    }
    container?.remove();
  });

  function mountBody(options?: {
    reportId?: string;
    executiveSummary?: string;
    sections?: ReportSection[];
    keyTakeaways?: ReportBulletPoint[];
    citations?: CitationItem[];
    idPrefix?: string;
  }) {
    const reportId = ref(options?.reportId ?? 'rpt_1');
    container = document.createElement('div');
    document.body.appendChild(container);
    const Wrapper = defineComponent({
      setup() {
        return () =>
          h(ReportBody, {
            reportId: reportId.value,
            executiveSummary: options?.executiveSummary ?? '综合观察【A1-S1, A2-S1】。',
            sections: options?.sections ?? [
              {
                heading: '市场动态',
                content: '整体需求稳健。',
                bullet_points: [
                  {
                    text: '要点一已内联引用 [A1-S1]。',
                    cite_id: 'A1-S1, A1-S2, A2-S1',
                  },
                ],
              },
            ],
            keyTakeaways: options?.keyTakeaways ?? [
              {
                text: '关键结论无内联引用。',
                cite_id: '【A1-S2、A2-S1】',
              },
            ],
            citations: options?.citations ?? REPORT_CITATIONS,
            idPrefix: options?.idPrefix ?? 'report-cite',
          });
      },
    });
    app = createApp(Wrapper);
    app.component('RouterLink', RouterLinkStub);
    app.mount(container);
    return { reportId, container };
  }

  it('renders full-width inline citations and multiple deduplicated trailing CiteChips', async () => {
    mountBody();
    await nextTick();

    const summaryEl = container.querySelector('[data-testid="report-executive-summary"]');
    const summaryButtons = Array.from(summaryEl?.querySelectorAll('button') ?? []).map((b) =>
      b.textContent?.trim(),
    );
    expect(summaryButtons).toEqual(['[1]', '[3]']);

    // Bullet point has [A1-S1] inline and trailing cite_id "A1-S1, A1-S2, A2-S1" -> inline [1] + trailing [2], [3] (no duplicate [1])
    const sectionBullet = container.querySelector('section ul li');
    const bulletButtons = Array.from(sectionBullet?.querySelectorAll('button') ?? []).map((b) =>
      b.textContent?.trim(),
    );
    expect(bulletButtons).toEqual(['[1]', '[2]', '[3]']);

    // Key takeaway has full-width grouped cite_id "【A1-S2、A2-S1】" -> trailing [2], [3]
    const takeaway = container.querySelector('[data-testid="report-key-takeaways"] li');
    const takeawayButtons = Array.from(takeaway?.querySelectorAll('button') ?? []).map((b) =>
      b.textContent?.trim(),
    );
    expect(takeawayButtons).toEqual(['[2]', '[3]']);
  });

  it('clicks trailing chip to auto-expand collapsed source excerpt, highlight, scroll, auto-clear, and reset on reportId change', async () => {
    const { reportId } = mountBody();
    await nextTick();

    // Collapsed initially
    expect(container.querySelector('#report-cite-A1-S2')).toBeNull();

    const takeawayButtons = Array.from(
      container.querySelectorAll<HTMLButtonElement>('[data-testid="report-key-takeaways"] button'),
    );
    expect(takeawayButtons[0]?.textContent?.trim()).toBe('[2]');
    takeawayButtons[0]?.click();
    await nextTick();
    await nextTick();

    const targetExcerpt = container.querySelector('#report-cite-A1-S2');
    expect(targetExcerpt).not.toBeNull();
    expect(targetExcerpt?.className).toContain('bg-[var(--ph-accent-soft)]');
    expect(Element.prototype.scrollIntoView).toHaveBeenCalledTimes(1);

    // Changing reportId resets active highlight immediately
    reportId.value = 'rpt_2';
    await nextTick();
    expect(targetExcerpt?.className).not.toContain('bg-[var(--ph-accent-soft)]');

    // Click again and verify auto-clear timer
    takeawayButtons[0]?.click();
    await nextTick();
    expect(container.querySelector('#report-cite-A1-S2')?.className).toContain(
      'bg-[var(--ph-accent-soft)]',
    );
    vi.advanceTimersByTime(5600);
    await nextTick();
    expect(container.querySelector('#report-cite-A1-S2')?.className).not.toContain(
      'bg-[var(--ph-accent-soft)]',
    );
  });
});
