import { createRouter, createWebHistory } from 'vue-router';
import PlazaView from '@/views/PlazaView.vue';
import EventDetailView from '@/views/EventDetailView.vue';
import RadarsView from '@/views/RadarsView.vue';
import NotificationsView from '@/views/NotificationsView.vue';
import AdminView from '@/views/AdminView.vue';
import LoginView from '@/views/LoginView.vue';

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', name: 'plaza', component: PlazaView },
    { path: '/events/:id', name: 'event-detail', component: EventDetailView },
    { path: '/radars', name: 'radars', component: RadarsView },
    { path: '/notifications', name: 'notifications', component: NotificationsView },
    { path: '/admin', name: 'admin', component: AdminView },
    { path: '/login', name: 'login', component: LoginView },
  ],
});

export default router;
