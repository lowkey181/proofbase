import { afterEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { AppProviders } from '@/app/providers';
import { useSessionStore } from '@/stores/session';
import LoginPage from './LoginPage';

function KbProbe() {
  const location = useLocation();
  return <div data-testid="kb-route">知识空间页 {location.search}</div>;
}

function renderLogin(initialEntry = '/login') {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <AppProviders>
        <Routes>
          <Route path="/login" element={<LoginPage />} />
          <Route path="/kbs" element={<KbProbe />} />
        </Routes>
      </AppProviders>
    </MemoryRouter>,
  );
}

describe('LoginPage', () => {
  afterEach(() => {
    useSessionStore.getState().logout();
    vi.restoreAllMocks();
  });

  it('validates the form before submitting', async () => {
    renderLogin();
    fireEvent.click(screen.getByTestId('login-submit'));
    expect(await screen.findByText('请输入用户名', {}, { timeout: 3000 })).toBeInTheDocument();
    expect(await screen.findByText('请输入密码')).toBeInTheDocument();
    expect(useSessionStore.getState().user).toBeNull();
  });

  it('logs in with username/password, stores the opaque token and redirects to the redirect target', async () => {
    const fetchMock = vi.fn(async (_url: string, init?: RequestInit) => {
      const headers = init?.headers as Record<string, string>;
      expect(headers['X-User-Id']).toBeUndefined();
      expect(headers['X-Roles']).toBeUndefined();
      expect(headers['Authorization']).toBeUndefined();
      const body = JSON.parse(String(init?.body ?? '{}')) as { username?: string; password?: string };
      expect(body).toMatchObject({ username: 'alice', password: 'demo-password' });
      return new Response(
        JSON.stringify({
          code: 'OK',
          message: 'success',
          data: {
            userId: 'alice',
            roles: ['admin', 'editor'],
            capabilities: ['kb:read', 'kb:write', 'kb:admin', 'document:write', 'build:write', 'deploy:write', 'eval:read', 'eval:write', 'graph:read', 'graph:write', 'ops:read', 'ops:write', 'audit:read'],
            token: 'opaque-token-1',
            expiresAt: new Date(Date.now() + 3600_000).toISOString(),
          },
          traceId: 't',
        }),
        { status: 200 },
      );
    });
    vi.stubGlobal('fetch', fetchMock);
    renderLogin('/login?redirect=%2Fkbs%3Ftab%3Dmine');
    fireEvent.change(screen.getByTestId('login-user-id'), { target: { value: 'alice' } });
    fireEvent.change(screen.getByTestId('login-password'), { target: { value: 'demo-password' } });
    fireEvent.click(screen.getByTestId('login-submit'));
    await waitFor(() => expect(screen.getByTestId('kb-route')).toBeInTheDocument());
    expect(screen.getByTestId('kb-route')).toHaveTextContent('知识空间页 ?tab=mine');
    expect(useSessionStore.getState().user?.userId).toBe('alice');
    expect(useSessionStore.getState().token).toBe('opaque-token-1');
    expect(useSessionStore.getState().capabilities).toContain('ops:write');
    expect(sessionStorage.getItem('kb.session')).toContain('alice');
    expect(sessionStorage.getItem('kb.session')).toContain('opaque-token-1');
  });

  it('shows a generic message for invalid credentials without leaking account existence', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => new Response(JSON.stringify({ code: 'AUTH_UNAUTHENTICATED', message: '用户名或密码错误', data: null, traceId: 't' }), { status: 401 })),
    );
    renderLogin();
    fireEvent.change(screen.getByTestId('login-user-id'), { target: { value: 'ghost' } });
    fireEvent.change(screen.getByTestId('login-password'), { target: { value: 'wrong-password' } });
    fireEvent.click(screen.getByTestId('login-submit'));
    expect(await screen.findByText(/用户名或密码错误/)).toBeInTheDocument();
    expect(useSessionStore.getState().user).toBeNull();
    expect(useSessionStore.getState().token).toBeNull();
  });

  it('ignores unsafe external redirect targets', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(
          JSON.stringify({
            code: 'OK',
            message: 'success',
            data: { userId: 'alice', roles: ['admin', 'editor'], capabilities: ['kb:read', 'ops:write'], token: 'tok' },
            traceId: 't',
          }),
          { status: 200 },
        ),
      ),
    );
    renderLogin('/login?redirect=https%3A%2F%2Fevil.example.com');
    fireEvent.change(screen.getByTestId('login-user-id'), { target: { value: 'alice' } });
    fireEvent.change(screen.getByTestId('login-password'), { target: { value: 'demo-password' } });
    fireEvent.click(screen.getByTestId('login-submit'));
    await waitFor(() => expect(screen.getByTestId('kb-route')).toBeInTheDocument());
    expect(screen.getByTestId('kb-route')).toHaveTextContent('知识空间页');
  });
});
