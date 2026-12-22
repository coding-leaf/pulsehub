---
covers:
  - apps/web/**
watch:
  - apps/web/vite.config.ts
  - apps/web/src/router/index.ts
  - apps/web/src/services/api.ts
---

# Frontend Directory Structure & Core Conventions

> Layout, routing, API boundary, and accessibility contracts for `apps/web/`.

---

## 1. Scope / Trigger

Applies whenever adding views, components, Pinia stores, API clients, or Vite/pnpm configuration under `apps/web/`.

---

## 2. Directory Layout

```text
apps/web/
├── package.json                # Vue 3, TS, Vite, Tailwind CSS, Pinia, Vue Router, ECharts
├── pnpm-workspace.yaml         # allowBuilds for esbuild / vue-demi
├── vite.config.ts              # Dev server (:5173) + `/api` proxy -> http://127.0.0.1:8080
├── tsconfig.json
└── src/
    ├── main.ts                 # App bootstrap (Pinia + Router)
    ├── App.vue                 # Top-level semantic <header>/<nav> shell + API health indicator
    ├── style.css               # Tailwind entrypoint
    ├── router/index.ts         # 6 core routes
    ├── services/api.ts         # Typed ApiResponseEnvelope<T> fetcher
    ├── stores/                 # Pinia stores (e.g. health.ts)
    ├── components/             # Shared UI components (e.g. ViewPlaceholder.vue)
    └── views/                  # Route-level pages:
        ├── PlazaView.vue           # `/` — Public multi-channel event plaza
        ├── EventDetailView.vue     # `/events/:id` — Cards, facets, timeline, ECharts trend
        ├── RadarsView.vue          # `/radars` — Personal topic radars & push channels
        ├── NotificationsView.vue   # `/notifications` — In-app alert center
        ├── AdminView.vue           # `/admin` — Safety gateway stats, crawl & token observability
        └── LoginView.vue           # `/login` — Account login / onboarding entry
```

---

## 3. API & Accessibility Contracts

- **API Envelope**: Every request under `src/services/` decodes `ApiResponseEnvelope<T>` (`{ code, message, data, trace_id }`) matching `contracts/openapi-skeleton.yaml` and Java `ApiResponse<T>`. Never bypass `/api/v1/*` to call Python Worker or databases directly.
- **Navigation Accessibility**:
  - Use a single semantic `<nav aria-label="Primary">` inside `<header>`.
  - Do NOT add `role="menubar"` or `role="menu"` to site navigation links (keeps standard `Tab` keyboard order).
  - Active routes must use a visible non-color cue alongside color (e.g. bottom border via `exact-active-class`, WCAG 1.4.1).

---

## 4. Validation Commands

```powershell
pnpm --dir apps/web type-check
pnpm --dir apps/web build
```

---

## 5. Wrong vs Correct

- **Wrong**: Indicating the active navigation link with text color only, or reading raw untyped `res.json()` inside individual views.
- **Correct**: Combining color + structural indicator (`border-b-2`) on active `<RouterLink>` and routing API calls through typed helpers in `src/services/api.ts`.
