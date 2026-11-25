import { createApp } from 'vue';
import { createPinia } from 'pinia';
import App from '@/App.vue';
import router from '@/router';
import { useAuthStore } from '@/stores/auth';
import '@/style.css';

const app = createApp(App);
const pinia = createPinia();

app.use(pinia);
app.use(router);

const authStore = useAuthStore(pinia);
authStore.registerUnauthorizedRedirect(() => {
  const current = router.currentRoute.value;
  if (current.meta.requiresAuth) {
    void router.replace({
      path: '/login',
      query: { redirect: current.fullPath },
    });
  }
});

// Silent hydration on startup without blocking public plaza rendering.
void authStore.hydrate();

app.mount('#app');
