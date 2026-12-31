import { setupWorker } from 'msw/browser';
import { handlers } from './handlers';

/** Browser-side MSW worker: answers every /api call from the in-memory mock backend (VITE_ENABLE_MOCK=true). */
export const worker = setupWorker(...handlers);

export async function startMockWorker(): Promise<void> {
  await worker.start({
    onUnhandledRequest: 'bypass',
    quiet: true,
    serviceWorker: { url: '/mockServiceWorker.js' },
  });
}
