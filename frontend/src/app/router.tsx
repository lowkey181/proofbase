import type { ComponentType, ReactNode } from 'react';
import { Navigate, RouterProvider, createBrowserRouter, useLocation } from 'react-router-dom';
import { AppLayout, type RouteHandle } from '@/components/layout/AppLayout';
import { NotFoundPage, RouteErrorPage } from '@/components/layout/ErrorPages';
import { useSessionStore } from '@/stores/session';

type PageModule = { default: ComponentType };

/** Route-level code splitting (F-APP-02): every page is its own chunk loaded on demand. */
function lazyPage(loader: () => Promise<PageModule>) {
  return async () => {
    const mod = await loader();
    return { Component: mod.default };
  };
}

/** F-AUTH-03 / F-APP-03: unauthenticated access to a protected route redirects to /login with the target kept. */
export function RequireAuth({ children }: { children: ReactNode }) {
  const user = useSessionStore((s) => s.user);
  const location = useLocation();
  if (!user) {
    const redirect = encodeURIComponent(location.pathname + location.search);
    return <Navigate to={`/login?redirect=${redirect}`} replace />;
  }
  return <>{children}</>;
}

const withHandle = (capability: RouteHandle['capability'], title: string) => ({ capability, title });

export const routes = [
  {
    path: '/login',
    lazy: lazyPage(() => import('@/features/auth/LoginPage')),
    errorElement: <RouteErrorPage />,
  },
  {
    path: '/',
    element: (
      <RequireAuth>
        <AppLayout />
      </RequireAuth>
    ),
    errorElement: <RouteErrorPage />,
    children: [
      { index: true, element: <Navigate to="/kbs" replace /> },
      {
        path: 'kbs',
        lazy: lazyPage(() => import('@/features/knowledge-bases/KbsPage')),
        handle: withHandle('kb:read', '知识空间'),
      },
      {
        path: 'kbs/:kbId',
        element: <Navigate to="documents" replace />,
      },
      {
        path: 'kbs/:kbId/documents',
        lazy: lazyPage(() => import('@/features/documents/DocumentsPage')),
        handle: withHandle('doc:read', '文档列表'),
      },
      {
        path: 'kbs/:kbId/documents/:docId',
        lazy: lazyPage(() => import('@/features/documents/DocumentDetailPage')),
        handle: withHandle('doc:read', '文档详情'),
      },
      {
        path: 'kbs/:kbId/documents/:docId/chunks',
        lazy: lazyPage(() => import('@/features/chunks/ChunksPage')),
        handle: withHandle('doc:read', '切片查看器'),
      },
      {
        path: 'kbs/:kbId/builds',
        lazy: lazyPage(() => import('@/features/builds/BuildsPage')),
        handle: withHandle('build:read', '构建与快照'),
      },
      {
        path: 'kbs/:kbId/deployments',
        lazy: lazyPage(() => import('@/features/deployments/DeploymentsPage')),
        handle: withHandle('deploy:read', '发布管理'),
      },
      {
        path: 'kbs/:kbId/search',
        lazy: lazyPage(() => import('@/features/search-debugger/SearchDebuggerPage')),
        handle: withHandle('kb:read', '检索调试台'),
      },
      {
        path: 'kbs/:kbId/chat',
        lazy: lazyPage(() => import('@/features/chat/ChatPage')),
        handle: withHandle('kb:read', '问答会话'),
      },
      {
        path: 'kbs/:kbId/evaluation',
        lazy: lazyPage(() => import('@/features/evaluation/EvaluationPage')),
        handle: withHandle('eval:read', '评测中心'),
      },
      {
        path: 'kbs/:kbId/structured',
        lazy: lazyPage(() => import('@/features/structured-query/StructuredQueryPage')),
        handle: withHandle('kb:read', '结构化查询'),
      },
      {
        path: 'kbs/:kbId/graph',
        lazy: lazyPage(() => import('@/features/graph-viewer/GraphPage')),
        handle: withHandle('kb:read', '知识图谱'),
      },
      {
        path: 'ops',
        lazy: lazyPage(() => import('@/features/ops-dashboard/OpsDashboardPage')),
        handle: withHandle('ops:read', '运营看板'),
      },
      {
        path: 'ops/review',
        lazy: lazyPage(() => import('@/features/review-center/ReviewCenterPage')),
        handle: withHandle('ops:write', '复核中心'),
      },
      {
        path: 'ops/audit',
        lazy: lazyPage(() => import('@/features/audit-log/AuditLogPage')),
        handle: withHandle('audit:read', '审计日志'),
      },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
  { path: '*', element: <NotFoundPage /> },
];

export const router = createBrowserRouter(routes);

export function AppRouter() {
  return <RouterProvider router={router} />;
}
