import { readdirSync, readFileSync } from 'node:fs';
import { join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const SRC_ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));

function collectSourceFiles(dir: string): string[] {
  const results: string[] = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const fullPath = join(dir, entry.name);
    if (entry.isDirectory()) {
      results.push(...collectSourceFiles(fullPath));
    } else if (
      entry.isFile() &&
      (entry.name.endsWith('.vue') || entry.name.endsWith('.ts')) &&
      !entry.name.endsWith('.test.ts')
    ) {
      results.push(fullPath);
    }
  }
  return results;
}

interface SourceFile {
  relPath: string;
  content: string;
}

const sourceFiles: SourceFile[] = collectSourceFiles(SRC_ROOT).map((filePath) => ({
  relPath: relative(SRC_ROOT, filePath).replaceAll('\\', '/'),
  content: readFileSync(filePath, 'utf8'),
}));

function findLineMatches(pattern: RegExp, filter?: (file: SourceFile) => boolean): string[] {
  const hits: string[] = [];
  const regex = new RegExp(pattern.source, pattern.flags.includes('g') ? pattern.flags : `${pattern.flags}g`);
  for (const file of sourceFiles) {
    if (filter && !filter(file)) continue;
    const lines = file.content.split(/\r?\n/);
    for (let i = 0; i < lines.length; i += 1) {
      regex.lastIndex = 0;
      if (regex.test(lines[i])) {
        hits.push(`${file.relPath}:${i + 1}: ${lines[i].trim()}`);
      }
    }
  }
  return hits;
}

function findTokenBgWhiteTextHits(): string[] {
  const hits: string[] = [];
  const bgTokenPattern = /bg-\[var\(--ph-(accent|danger|warning|success)\)\]/;
  const textWhitePattern = /\btext-white\b/;
  const attrPattern = /(?:class|:[a-z-]*class)\s*=\s*(?:"([^"]*)"|'([^']*)')/gs;

  for (const file of sourceFiles) {
    attrPattern.lastIndex = 0;
    let match: RegExpExecArray | null;
    while ((match = attrPattern.exec(file.content)) !== null) {
      const value = match[1] ?? match[2] ?? '';
      if (bgTokenPattern.test(value) && textWhitePattern.test(value)) {
        const line = file.content.slice(0, match.index).split(/\r?\n/).length;
        hits.push(`${file.relPath}:${line}: ${value.replace(/\s+/g, ' ').trim()}`);
      }
    }
  }
  return hits;
}

describe('Design System Static Guard', () => {
  it('bans hardcoded dark hex text colors (use --ph-on-* tokens)', () => {
    expect(findLineMatches(/dark:(?:hover:)?text-\[#/)).toEqual([]);
  });

  it('bans bare focus:outline-none / outline-none (use .ph-focus-safe or transparent outline)', () => {
    expect(findLineMatches(/\b(?:focus:)?outline-none\b/)).toEqual([]);
  });

  it('bans text-white paired with solid --ph-(accent|danger|warning|success) backgrounds', () => {
    expect(findTokenBgWhiteTextHits()).toEqual([]);
  });

  it('restricts aria-modal="true" to PhDialog.vue', () => {
    expect(
      findLineMatches(/aria-modal=["']true["']/, (file) => file.relPath !== 'components/common/PhDialog.vue'),
    ).toEqual([]);
  });

  it('bans hardcoded Tailwind palette classes (use --ph-* semantic tokens)', () => {
    expect(
      findLineMatches(/\b(?:bg|text|border)-(?:rose|amber|emerald|slate|gray|zinc|red|green|blue)-\d{2,3}\b/),
    ).toEqual([]);
  });

  it('bans legacy adversarial wording', () => {
    expect(findLineMatches(/真相脉冲|辟谣|打假|反转|口径分歧|盲区预警/)).toEqual([]);
  });
});
