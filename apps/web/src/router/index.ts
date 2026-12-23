import { createRouter, createWebHistory } from 'vue-router';
import PlazaView from '@/views/PlazaView.vue';
import EventDetailView from '@/views/EventDetailView.vue';
import RadarsView from '@/views/RadarsView.vue';
import RadarWorkspaceView from '@/views/RadarWorkspaceView.vue';
import LibraryView from '@/views/LibraryView.vue';
import ReportsView from '@/views/ReportsView.vue';
import PublicShareView from '@/views/PublicShareView.vue';
import SourcesDirectoryView from '@/views/SourcesDirectoryView.vue';
import TopicHubView from '@/views/TopicHubView.vue';
import NotificationsView from '@/views/NotificationsView.vue';
import AdminView from '@/views/AdminView.vue';
import AccountView from '@/views/AccountView.vue';
import LoginView from '@/views/LoginView.vue';
import { useAuthStore } from '@/stores/auth';

declare module 'vue-router' {
  interface RouteMeta {
    requiresAuth?: boolean;
    requiresAdmin?: boolean;
    standalone?: boolean;
  }
}

export function resolveSafeRedirect(raw: unknown): string {
  if (typeof raw !== 'string') return '/';
  const trimmed = raw.trim();
  if (!trimmed.startsWith('/') || trimmed.startsWith('//')) return '/';
  return trimmed;
}

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', name: 'plaza', component: PlazaView },
    { path: '/events/:id', name: 'event-detail', component: EventDetailView },
    {
      path: '/radars',
      name: 'radars',
      component: RadarsView,
      meta: { requiresAuth: true },
    },
    {
      path: '/radars/:id',
      name: 'radar-workspace',
      component: RadarWorkspaceView,
      meta: { requiresAuth: true },
    },
    {
      path: '/library',
      name: 'library',
      component: LibraryView,
      meta: { requiresAuth: true },
    },
    {
      path: '/reports',
      name: 'reports',
      component: ReportsView,
      meta: { requiresAuth: true },
    },
    {
      path: '/share/:token',
      name: 'public-share',
      component: PublicShareView,
      meta: { standalone: true },
    },
    {
      path: '/notifications',
      name: 'notifications',
      component: NotificationsView,
      meta: { requiresAuth: true },
    },
    {
      path: '/account',
      name: 'account',
      component: AccountView,
      meta: { requiresAuth: true },
    },
    {
      path: '/admin',
      name: 'admin',
      component: AdminView,
      meta: { requiresAuth: true, requiresAdmin: true },
    },
    {
      path: '/sources',
      name: 'sources-directory',
      component: SourcesDirectoryView,
    },
    {
      path: '/topics/:topic',
      name: 'topic-hub',
      component: TopicHubView,
    },
    {
      path: '/login',
      name: 'login',
      component: LoginView,
    },
  ],
});

router.beforeEach(async (to) => {
  const authStore = useAuthStore();

  if (authStore.token && !authStore.hydrated) {
    await authStore.hydrate();
  }

  if (to.path === '/login' && authStore.isAuthenticated) {
    return resolveSafeRedirect(to.query.redirect);
  }

  if (to.meta.requiresAuth && !authStore.isAuthenticated) {
    if (authStore.hasTransientHydrateError) {
      return to.meta.requiresAdmin ? { path: '/' } : true;
    }
    return {
      path: '/login',
      query: { redirect: to.fullPath },
    };
  }

  if (to.meta.requiresAdmin && !authStore.isAdmin) {
    return { path: '/' };
  }

  return true;
});

export default router;
