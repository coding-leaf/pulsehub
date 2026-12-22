---
covers:
  - apps/web/src/**
watch:
  - apps/web/src/style.css
---

# PulseHub Visual Design System (`design-system.md`)

> **Aesthetic Direction**: **Perplexity-Style 64px Slim Icon Rail + Centered Editorial Research Canvas** — crisp solid light-first theme, zero neon glow or decorative gradients, calm neutral surfaces, and consumer-clean ready-only plaza feed.
> **Scope**: Authoritative visual tokens, layout architecture, typography, and component patterns for all `apps/web` views.

---

## 1. Visual Principles

1. **Always-On 64px Slim Icon Rail (True Perplexity Shell)**: A `w-16` (`64px`) vertical icon+caption rail stays pinned on the left from `sm` (`>= 640px`, including ~900px split-pane windows) up to wide desktop, reserving maximum viewport height for content without stacked top bars.
2. **Clean Solid Surfaces — Zero Glow & Zero Pitch-Black Void**:
   - Default to crisp, bright **Light Mode** (`#F8F9FA` canvas / `#FFFFFF` cards / `#111827` ink / `#1F7A8C` muted teal accent).
   - Optional **Dark Mode** uses soft neutral graphite (`#1F2124` canvas / `#26292D` cards / `#4DB6AC` calm teal) — never pitch-black voids, never radial ambient glows, never neon top gradient strips.
3. **Consumer-Ready Feed Only**: Public plaza shows completed, summarized multi-source stories by default (`summary_status === "ready"`). Incomplete/pending test clusters stay hidden behind a discreet footer toggle for local testing rather than polluting the primary consumer feed.
4. **Open Editorial Detail View**: No nested boxes-inside-boxes on Event Detail; single column below `1280px` (`xl`), `8/4` split with borderless sticky citations rail on wide desktops, adaptive 3-tier metric font sizing, and instant zero-lag `[cite_id]` highlight.

---

## 2. Semantic Color Tokens (`apps/web/src/style.css`)

| Semantic Token | Light (Default) | Dark (Soft Graphite) | Usage |
| :--- | :--- | :--- | :--- |
| `--ph-bg` | `#F8F9FA` | `#1F2124` | Page canvas |
| `--ph-surface` | `#FFFFFF` | `#26292D` | Rail, cards, hero search box |
| `--ph-surface-subtle` | `#F1F3F5` | `#2E3237` | Pills, hover fills, skeletons |
| `--ph-surface-recessed` | `#ECEFF2` | `#1A1C1F` | Segmented control track |
| `--ph-surface-elevated` | `#FFFFFF` | `#343940` | Active segmented pill |
| `--ph-border` | `#E5E7EB` | `#363B42` | 1px hairlines & card borders |
| `--ph-border-strong` | `#D1D5DB` | `#4A515A` | Hover borders, inputs, active ring |
| `--ph-text` | `#111827` | `#F1F3F4` | Primary headings & body copy |
| `--ph-text-secondary` | `#4B5563` | `#B4BAC2` | Leads & secondary text |
| `--ph-text-muted` | `#6B7280` | `#868E96` | Timestamps & footer metadata |
| `--ph-accent` | `#1F7A8C` | `#4DB6AC` | Active indicator, CTA, `[cite_id]` |
| `--ph-accent-soft` | `#E8F4F6` | `#223838` | Active pill & citation highlight tint |

> Interactive hover/ring (`--ph-accent-hover`, `--ph-accent-ring`) and semantic status tokens (`--ph-success*`, `--ph-warning*`, `--ph-danger*`) are defined alongside these in `apps/web/src/style.css` (single source of truth). Run frontend acceptance commands from `AGENTS.md` after token changes.
