import '@ant-design/v5-patch-for-react-19';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import 'antd/dist/reset.css';
import '@/styles/global.css';
import { AppProviders } from '@/app/providers';
import { AppRouter } from '@/app/router';

async function bootstrap() {
  // VITE_ENABLE_MOCK=true 时，在首个请求前启动浏览器内的 MSW worker（无后端也能开发和跑 e2e）。
  if (import.meta.env.VITE_ENABLE_MOCK === 'true') {
    const { startMockWorker } = await import('@/mocks/browser');
    await startMockWorker();
  }
  const container = document.getElementById('root');
  if (!container) throw new Error('#root element is missing');
  createRoot(container).render(
    <StrictMode>
      <AppProviders>
        <AppRouter />
      </AppProviders>
    </StrictMode>,
  );
}

void bootstrap();
