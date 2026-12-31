import { useEffect, useMemo } from 'react';
import { Layout, Menu, Result, Button, Typography } from 'antd';
import type { MenuProps } from 'antd';
import {
  AppstoreOutlined,
  AuditOutlined,
  BuildOutlined,
  DashboardOutlined,
  ExperimentOutlined,
  FileSearchOutlined,
  FileTextOutlined,
  MessageOutlined,
  RocketOutlined,
  SearchOutlined,
  ShareAltOutlined,
  TableOutlined,
} from '@ant-design/icons';
import { Link, Outlet, useLocation, useMatches, useNavigate, useParams } from 'react-router-dom';
import type { Capability } from '@/api/dictionaries';
import { CAPABILITY_LABELS, capabilitiesFromBackend } from '@/api/dictionaries';
import { authApi } from '@/api/endpoints/auth';
import { useAppStore } from '@/stores/app';
import { useSessionStore } from '@/stores/session';
import { AppHeader } from './AppHeader';

const { Sider, Header, Content } = Layout;

export interface RouteHandle {
  title?: string;
  capability?: Capability;
}

function useSelectedKey(pathname: string): string {
  if (pathname === '/kbs') return '/kbs';
  if (/^\/kbs\/[^/]+\/documents/.test(pathname)) return 'kb:documents';
  if (/^\/kbs\/[^/]+\/builds/.test(pathname)) return 'kb:builds';
  if (/^\/kbs\/[^/]+\/deployments/.test(pathname)) return 'kb:deployments';
  if (/^\/kbs\/[^/]+\/search/.test(pathname)) return 'kb:search';
  if (/^\/kbs\/[^/]+\/chat/.test(pathname)) return 'kb:chat';
  if (/^\/kbs\/[^/]+\/evaluation/.test(pathname)) return 'kb:evaluation';
  if (/^\/kbs\/[^/]+\/graph/.test(pathname)) return 'kb:graph';
  if (/^\/kbs\/[^/]+\/structured/.test(pathname)) return 'kb:structured';
  if (pathname.startsWith('/ops/review')) return '/ops/review';
  if (pathname.startsWith('/ops/audit')) return '/ops/audit';
  if (pathname.startsWith('/ops')) return '/ops';
  return pathname;
}

/** 403 page (F-APP-03): shown when a direct URL targets a route the current capability set does not cover. */
export function ForbiddenPage({ capability }: { capability?: Capability }) {
  const navigate = useNavigate();
  const logout = useSessionStore((s) => s.logout);
  return (
    <Result
      status="403"
      title="403 无权访问"
      subTitle={
        capability
          ? `当前账号缺少能力点「${CAPABILITY_LABELS[capability] || capability}」（${capability}）。权限判定以后端为准，请联系管理员或切换账号。`
          : '当前账号无权访问该页面。'
      }
      extra={[
        <Button key="home" type="primary" onClick={() => navigate('/kbs')}>
          返回知识空间列表
        </Button>,
        <Button
          key="switch"
          onClick={() => {
            void authApi.logout().catch(() => undefined).finally(() => {
              logout();
              navigate('/login', { replace: true });
            });
          }}
        >
          切换账号
        </Button>,
      ]}
    />
  );
}

/** Three-pane shell: grouped sidebar navigation, top bar and the content area (F-APP-01). */
export function AppLayout() {
  const location = useLocation();
  const navigate = useNavigate();
  const params = useParams();
  const matches = useMatches();
  const currentKbId = useAppStore((s) => s.currentKbId);
  const collapsed = useAppStore((s) => s.sidebarCollapsed);
  const toggleSidebar = useAppStore((s) => s.toggleSidebar);
  const capabilities = useSessionStore((s) => s.capabilities);
  const user = useSessionStore((s) => s.user);
  const setCapabilities = useSessionStore((s) => s.setCapabilities);

  // 用当前会话 token 刷新服务端返回的能力列表（GET /api/auth/me）。
  useEffect(() => {
    if (!user) return;
    let cancelled = false;
    void authApi
      .me()
      .then((identity) => {
        if (cancelled) return;
        setCapabilities(capabilitiesFromBackend(identity.capabilities, identity.roles?.length ? identity.roles : user.roles));
      })
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
  }, [user, setCapabilities]);

  const kbId = params.kbId || currentKbId;

  // 视口较窄时收起侧边栏，避免 1200px 内容区在 1280px 下出现横向滚动。
  useEffect(() => {
    const mq = window.matchMedia('(max-width: 1360px)');
    const apply = () => {
      if (mq.matches && !useAppStore.getState().sidebarCollapsed) toggleSidebar();
    };
    apply();
    mq.addEventListener('change', apply);
    return () => mq.removeEventListener('change', apply);
  }, [toggleSidebar]);

  const has = (cap: Capability) => capabilities.includes(cap);

  const items = useMemo<MenuProps['items']>(() => {
    const kbPath = (suffix: string) => (kbId ? `/kbs/${kbId}/${suffix}` : '#');
    const groups: MenuProps['items'] = [];
    const kbChildren: NonNullable<MenuProps['items']> = [
      { key: '/kbs', icon: <AppstoreOutlined />, label: <Link to="/kbs">知识空间</Link> },
    ];
    if (has('doc:read')) {
      kbChildren.push({
        key: 'kb:documents',
        icon: <FileTextOutlined />,
        label: kbId ? <Link to={kbPath('documents')}>文档列表</Link> : <span>文档列表</span>,
        disabled: !kbId,
      });
    }
    if (has('build:read')) {
      kbChildren.push({
        key: 'kb:builds',
        icon: <BuildOutlined />,
        label: kbId ? <Link to={kbPath('builds')}>构建与快照</Link> : <span>构建与快照</span>,
        disabled: !kbId,
      });
    }
    if (has('deploy:read')) {
      kbChildren.push({
        key: 'kb:deployments',
        icon: <RocketOutlined />,
        label: kbId ? <Link to={kbPath('deployments')}>发布管理</Link> : <span>发布管理</span>,
        disabled: !kbId,
      });
    }
    groups.push({ type: 'group', key: 'g-kb', label: '知识空间', children: kbChildren });

    const searchChildren: NonNullable<MenuProps['items']> = [];
    if (has('kb:read')) {
      searchChildren.push(
        {
          key: 'kb:search',
          icon: <SearchOutlined />,
          label: kbId ? <Link to={kbPath('search')}>检索调试台</Link> : <span>检索调试台</span>,
          disabled: !kbId,
        },
        {
          key: 'kb:chat',
          icon: <MessageOutlined />,
          label: kbId ? <Link to={kbPath('chat')}>问答会话</Link> : <span>问答会话</span>,
          disabled: !kbId,
        },
        {
          key: 'kb:graph',
          icon: <ShareAltOutlined />,
          label: kbId ? <Link to={kbPath('graph')}>知识图谱</Link> : <span>知识图谱</span>,
          disabled: !kbId,
        },
        {
          key: 'kb:structured',
          icon: <TableOutlined />,
          label: kbId ? <Link to={kbPath('structured')}>结构化查询</Link> : <span>结构化查询</span>,
          disabled: !kbId,
        },
      );
      groups.push({ type: 'group', key: 'g-search', label: '检索与问答', children: searchChildren });
    }

    if (has('eval:read')) {
      groups.push({
        type: 'group',
        key: 'g-eval',
        label: '评测',
        children: [
          {
            key: 'kb:evaluation',
            icon: <ExperimentOutlined />,
            label: kbId ? <Link to={kbPath('evaluation')}>评测中心</Link> : <span>评测中心</span>,
            disabled: !kbId,
          },
        ],
      });
    }

    const opsChildren: NonNullable<MenuProps['items']> = [];
    if (has('ops:read')) {
      opsChildren.push({ key: '/ops', icon: <DashboardOutlined />, label: <Link to="/ops">运营看板</Link> });
    }
    if (has('ops:write')) {
      opsChildren.push({ key: '/ops/review', icon: <AuditOutlined />, label: <Link to="/ops/review">复核中心</Link> });
    }
    if (has('audit:read')) {
      opsChildren.push({ key: '/ops/audit', icon: <FileSearchOutlined />, label: <Link to="/ops/audit">审计日志</Link> });
    }
    if (opsChildren.length > 0) {
      groups.push({ type: 'group', key: 'g-ops', label: '运营', children: opsChildren });
    }
    return groups;
  }, [kbId, capabilities]);

  const lastMatch = matches[matches.length - 1];
  const handle = (lastMatch?.handle || {}) as RouteHandle;
  const allowed = !handle.capability || has(handle.capability);
  const selected = useSelectedKey(location.pathname);

  return (
    <Layout className="app-shell">
      <Sider className="app-sider" width={208} collapsedWidth={56} collapsed={collapsed} trigger={null} theme="light">
        <div className="app-logo">
          <span aria-hidden>📚</span>
          {!collapsed ? <span>知识库问答平台</span> : null}
        </div>
        <Menu
          mode="inline"
          selectedKeys={[selected]}
          items={items}
          style={{ borderInlineEnd: 0 }}
          onClick={({ key }) => {
            if (key.startsWith('/')) navigate(key);
          }}
        />
      </Sider>
      <Layout>
        <Header className="app-header" style={{ paddingInline: 16 }}>
          <AppHeader />
        </Header>
        <Content className="app-content">
          {allowed ? (
            <Outlet />
          ) : (
            <ForbiddenPage capability={handle.capability} />
          )}
          <Typography.Text type="secondary" style={{ display: 'block', marginTop: 24, fontSize: 12 }}>
            会话认证：Authorization: Bearer（POST /api/auth/login 签发）· 分页从 0 开始 · 统一响应 code / message / data / traceId
          </Typography.Text>
        </Content>
      </Layout>
    </Layout>
  );
}
