// @vitest-environment happy-dom
import { afterEach, describe, expect, it } from 'vitest';
import { createApp, defineComponent, h, nextTick, ref, type App } from 'vue';
import { createMemoryHistory, createRouter } from 'vue-router';
import CitationSourceList from '@/components/event/CitationSourceList.vue';
import type { CitationItem } from '@/types/events';

const GROUPED_CITATIONS: CitationItem[] = [
  {
    cite_id: 'A1-S1',
    article_id: 'art_1',
    url: 'https://example.com/article-1',
    source_name: '财经日报',
    title: '算力投资加速落地',
    verbatim_quote: '第一句原文摘录。',
    event_id: 'evt_1',
  },
  {
    cite_id: 'A1-S2',
    article_id: 'art_1',
    url: 'https://example.com/article-1',
    source_name: '财经日报',
    title: '算力投资加速落地',
    verbatim_quote: '第二句原文摘录。',
    event_id: 'evt_1',
  },
  {
    cite_id: 'A1-S3',
    article_id: 'art_1',
    url: 'https://example.com/article-1',
    source_name: '财经日报',
    title: '算力投资加速落地',
    verbatim_quote: '第三句原文摘录。',
    event_id: 'evt_1',
  },
];

describe('CitationSourceList', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;

  afterEach(() => {
    if (app) {
      app.unmount();
      app = null;
    }
    container?.remove();
  });

  async function mountWithReactiveActive(
    citations: CitationItem[],
    initialActive: string | null = null,
    idPrefix = 'cite',
    currentEventId: string | null = null,
  ) {
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', component: defineComponent({ template: '<div />' }) },
        { path: '/events/:id', component: defineComponent({ template: '<div />' }) },
      ],
    });
    await router.push('/');
    await router.isReady();

    const activeCiteId = ref<string | null>(initialActive);
    container = document.createElement('div');
    document.body.appendChild(container);
    const Wrapper = defineComponent({
      setup() {
        return () =>
          h(CitationSourceList, {
            citations,
            activeCiteId: activeCiteId.value,
            idPrefix,
            currentEventId,
          });
      },
    });
    app = createApp(Wrapper);
    app.use(router);
    app.mount(container);
    return { activeCiteId, container };
  }

  it('aggregates multiple sentence quotes from one article into one card with range badge 1–3', async () => {
    await mountWithReactiveActive(GROUPED_CITATIONS);
    await nextTick();

    const cards = container.querySelectorAll('[data-testid="citation-article-card"]');
    expect(cards).toHaveLength(1);
    expect(container.querySelector('[data-testid="citation-range-badge"]')?.textContent?.trim()).toBe(
      '1–3',
    );
    expect(container.querySelector('[data-testid="citation-count-summary"]')?.textContent?.trim()).toBe(
      '1 篇来源 · 3 条摘录',
    );

    // By default only the first excerpt is shown
    const excerpts = container.querySelectorAll('[data-testid="citation-excerpt"]');
    expect(excerpts).toHaveLength(1);
    expect(excerpts[0]?.textContent).toContain('第一句原文摘录。');
    expect(container.textContent).not.toContain('第二句原文摘录。');

    // Expand toggle reveals all excerpts and collapses back
    const toggleBtn = container.querySelector<HTMLButtonElement>(
      '[data-testid="citation-group-toggle"]',
    );
    expect(toggleBtn).not.toBeNull();
    expect(toggleBtn?.textContent?.trim()).toBe('展开全部 3 条摘录');

    toggleBtn?.click();
    await nextTick();

    const expandedExcerpts = container.querySelectorAll('[data-testid="citation-excerpt"]');
    expect(expandedExcerpts).toHaveLength(3);
    expect(expandedExcerpts[1]?.id).toBe('cite-A1-S2');
    expect(expandedExcerpts[2]?.id).toBe('cite-A1-S3');
    expect(toggleBtn?.textContent?.trim()).toBe('收起摘录');

    toggleBtn?.click();
    await nextTick();
    expect(container.querySelectorAll('[data-testid="citation-excerpt"]')).toHaveLength(1);
  });

  it('auto-expands and highlights collapsed excerpt case-insensitively when activeCiteId targets it', async () => {
    const { activeCiteId } = await mountWithReactiveActive(GROUPED_CITATIONS, null, 'rpt');
    await nextTick();

    expect(container.querySelectorAll('[data-testid="citation-excerpt"]')).toHaveLength(1);

    activeCiteId.value = 'a1-s2';
    await nextTick();

    const expanded = container.querySelectorAll('[data-testid="citation-excerpt"]');
    expect(expanded).toHaveLength(3);
    const target = container.querySelector('#rpt-A1-S2');
    expect(target).not.toBeNull();
    expect(target?.className).toContain('bg-[var(--ph-accent-soft)]');
    expect(target?.textContent).toContain('[2]');
    expect(target?.textContent).toContain('第二句原文摘录。');
  });

  it('omits empty blockquote when verbatim_quote is blank and keeps 1:1 anchor', async () => {
    await mountWithReactiveActive(
      [
        {
          cite_id: 'A1-S1',
          article_id: 'art_blank',
          url: 'https://example.com/blank',
          source_name: '科技快讯',
          title: '无摘录来源标题',
          verbatim_quote: '   ',
          event_id: 'evt_self',
        },
      ],
      null,
      'cite',
      'evt_self',
    );
    await nextTick();

    expect(container.querySelector('[data-testid="citation-count-summary"]')?.textContent?.trim()).toBe(
      '1 篇来源',
    );
    expect(container.querySelector('#cite-A1-S1')).not.toBeNull();
    expect(container.querySelector('blockquote')).toBeNull();
    // Self-linking event link should be suppressed
    expect(container.textContent).not.toContain('查看事件脉络');
  });
});
