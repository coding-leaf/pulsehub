# Frontend Development Guidelines

> Executable conventions for PulseHub's Vue 3 + TypeScript + Vite + Tailwind CSS + Pinia + ECharts SPA (`apps/web`).

---

## Overview

`apps/web` serves both the clean, low-noise public intelligence workbench (`/`, `/events/:id`, `/radars`, `/notifications`, `/login`) and the observability/compliance console (`/admin`). All data flows exclusively through the Java Control Plane (`/api/v1/*`), proxied via Vite in local development.

---

## Pre-Development Checklist

- [ ] Verify `/api/v1/*` payload shapes against `contracts/openapi-skeleton.yaml` (`snake_case` `ApiResponseEnvelope<T>`).
- [ ] Keep safety/blocking counters, crawl health, and AI token cost dashboards inside `/admin` — keep public views focused on clean reading and topic tracking.
- [ ] Follow accessible semantic HTML (e.g. `<nav aria-label="Primary">` without `role="menubar"`, non-color-only active link indicators per WCAG 1.4.1).
- [ ] Run `pnpm --dir apps/web type-check` and `pnpm --dir apps/web build` before finishing.

---

## Guidelines Index

| Guide | Description | Status |
|-------|-------------|--------|
| [Design System](./design-system.md) | Quiet Editorial UI tokens, Perplexity-style layout, dual-theme & a11y rules | Active |
| [Directory Structure](./directory-structure.md) | `apps/web` layout, 6 core routes, Vite proxy, API envelope | Active |
| [Component Guidelines](./component-guidelines.md) | Reusable components, a11y navigation, ECharts lifecycle | Baseline |
| [Hook Guidelines](./hook-guidelines.md) | Vue composables and async data fetching | Baseline |
| [State Management](./state-management.md) | Pinia stores (`src/stores/`) | Baseline |
| [Quality Guidelines](./quality-guidelines.md) | Code standards, forbidden patterns | Active |
| [Type Safety](./type-safety.md) | Strict TypeScript & `vue-tsc` rules | Baseline |

---

## Quality Check

```powershell
pnpm --dir apps/web type-check
pnpm --dir apps/web build
```
