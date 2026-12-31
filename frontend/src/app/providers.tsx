import { useEffect, useState, type ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App as AntdApp, ConfigProvider } from 'antd';
import zhCN from 'antd/locale/zh_CN';
import dayjs from 'dayjs';
import 'dayjs/locale/zh-cn';
import { useAppStore } from '@/stores/app';
import { useSessionStore } from '@/stores/session';
import { setUnauthorizedHandler } from '@/api/client';
import { buildTheme } from './theme';

dayjs.locale('zh-cn');

export function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 5_000,
        retry: 1,
        refetchOnWindowFocus: false,
      },
      mutations: {
        retry: 0,
      },
    },
  });
}

/**
 * Global providers: TanStack Query, Ant Design theme + locale, Ant Design App context (message/modal) and the
 * 401 handler that clears the session and bounces to /login with the redirect preserved.
 */
export function AppProviders({ children, client }: { children: ReactNode; client?: QueryClient }) {
  const [queryClient] = useState(() => client ?? createQueryClient());
  const themeMode = useAppStore((s) => s.theme);
  const hydrateTheme = useAppStore((s) => s.hydrateTheme);
  const hydrateSession = useSessionStore((s) => s.hydrate);

  useEffect(() => {
    hydrateTheme();
    hydrateSession();
  }, [hydrateTheme, hydrateSession]);

  useEffect(() => {
    setUnauthorizedHandler(() => {
      useSessionStore.getState().logout();
      if (typeof window !== 'undefined' && !window.location.pathname.startsWith('/login')) {
        const redirect = encodeURIComponent(window.location.pathname + window.location.search);
        window.location.assign(`/login?redirect=${redirect}`);
      }
    });
    return () => setUnauthorizedHandler(null);
  }, []);

  useEffect(() => {
    document.documentElement.style.colorScheme = themeMode;
  }, [themeMode]);

  return (
    <QueryClientProvider client={queryClient}>
      <ConfigProvider locale={zhCN} theme={buildTheme(themeMode)}>
        <AntdApp>{children}</AntdApp>
      </ConfigProvider>
    </QueryClientProvider>
  );
}
