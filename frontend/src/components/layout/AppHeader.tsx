import { useEffect, useState } from 'react';
import { Button, Select, Space, Tooltip, Typography } from 'antd';
import { MenuFoldOutlined, MenuUnfoldOutlined, MoonOutlined, SunOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useLocation, useNavigate, useParams } from 'react-router-dom';
import { kbApi } from '@/api/endpoints/kb';
import { queryKeys } from '@/utils/queryKeys';
import { useAppStore } from '@/stores/app';
import { AlertBell } from './AlertBell';
import { GlobalSearch } from './GlobalSearch';
import { UserMenu } from './UserMenu';

/** Top bar (F-APP-04..08): sidebar toggle, KB switcher, global search, alert bell, theme toggle, user menu. */
export function AppHeader() {
  const navigate = useNavigate();
  const location = useLocation();
  const params = useParams();
  const currentKbId = useAppStore((s) => s.currentKbId);
  const setCurrentKb = useAppStore((s) => s.setCurrentKb);
  const collapsed = useAppStore((s) => s.sidebarCollapsed);
  const toggleSidebar = useAppStore((s) => s.toggleSidebar);
  const theme = useAppStore((s) => s.theme);
  const toggleTheme = useAppStore((s) => s.toggleTheme);
  const [switching, setSwitching] = useState(false);

  const { data: kbPage } = useQuery({
    queryKey: queryKeys.kbs({ page: 0, size: 100 }),
    queryFn: () => kbApi.list({ page: 0, size: 100 }),
  });
  const kbs = kbPage?.items ?? [];
  const effectiveKbId = params.kbId || currentKbId;

  useEffect(() => {
    if (params.kbId && params.kbId !== currentKbId) {
      setCurrentKb(params.kbId);
    }
  }, [params.kbId, currentKbId, setCurrentKb]);

  const onSwitchKb = (kbId: string) => {
    setCurrentKb(kbId);
    setSwitching(true);
    // 当前路由在某个知识库下时，保留对应的知识库页面；不在知识库下的路由
    //（/ops、/kbs 等）和文档详情页统一跳到新知识库的文档列表。
    const section = /^\/kbs\/[^/]+\/([^/?#]+)/.exec(location.pathname)?.[1];
    const isDocumentDetail = /^\/kbs\/[^/]+\/documents\//.test(location.pathname);
    const target = section && !isDocumentDetail ? `/kbs/${kbId}/${section}` : `/kbs/${kbId}/documents`;
    navigate(target);
    setTimeout(() => setSwitching(false), 200);
  };

  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 12, width: '100%' }}>
      <Button
        type="text"
        aria-label={collapsed ? '展开侧边栏' : '收起侧边栏'}
        icon={collapsed ? <MenuUnfoldOutlined /> : <MenuFoldOutlined />}
        onClick={toggleSidebar}
      />
      <Typography.Text strong style={{ whiteSpace: 'nowrap' }}>
        知识空间
      </Typography.Text>
      <Select
        aria-label="当前知识空间"
        style={{ width: 220 }}
        placeholder="选择知识空间"
        value={effectiveKbId ?? undefined}
        loading={switching}
        onChange={onSwitchKb}
        options={kbs.map((kb) => ({ value: kb.id, label: kb.name }))}
        showSearch
        optionFilterProp="label"
        notFoundContent="暂无知识空间"
      />
      <GlobalSearch />
      <div className="app-header-spacer" />
      <AlertBell />
      <Tooltip title={theme === 'dark' ? '切换到亮色主题' : '切换到暗色主题'}>
        <Button
          type="text"
          aria-label={theme === 'dark' ? '切换到亮色主题' : '切换到暗色主题'}
          icon={theme === 'dark' ? <SunOutlined /> : <MoonOutlined />}
          onClick={toggleTheme}
        />
      </Tooltip>
      <UserMenu />
    </div>
  );
}

export function HeaderSpacer() {
  return <Space />;
}
