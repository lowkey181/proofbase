import { useState } from 'react';
import { Avatar, Button, Descriptions, Dropdown, Space, Tag, Typography } from 'antd';
import { LogoutOutlined, UserOutlined } from '@ant-design/icons';
import { useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { CAPABILITY_LABELS, DEMO_USERS } from '@/api/dictionaries';
import { authApi } from '@/api/endpoints/auth';
import { useSessionStore } from '@/stores/session';

/** User menu (F-APP-07): current user, role/capability summary and logout. */
export function UserMenu() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const user = useSessionStore((s) => s.user);
  const capabilities = useSessionStore((s) => s.capabilities);
  const logout = useSessionStore((s) => s.logout);
  const [loggingOut, setLoggingOut] = useState(false);
  if (!user) return null;
  const demo = DEMO_USERS.find((u) => u.userId === user.userId);
  const displayName = user.displayName || demo?.displayName || user.userId;

  const onLogout = async () => {
    setLoggingOut(true);
    try {
      await authApi.logout();
    } catch {
      // 即使服务端 token 已过期或不可达，也清掉本地会话
    } finally {
      logout();
      queryClient.clear();
      setLoggingOut(false);
      navigate('/login', { replace: true });
    }
  };

  const content = (
    <div style={{ width: 340, padding: 4 }}>
      <Descriptions column={1} size="small" colon={false}>
        <Descriptions.Item label="用户">{displayName}（{user.userId}）</Descriptions.Item>
        <Descriptions.Item label="角色">
          <Space size={4} wrap>
            {user.roles.length > 0 ? user.roles.map((r) => <Tag key={r}>{r}</Tag>) : <Typography.Text type="secondary">无</Typography.Text>}
          </Space>
        </Descriptions.Item>
        <Descriptions.Item label="能力点">
          <Space size={4} wrap>
            {capabilities.map((c) => (
              <Tag key={c} color="blue">
                {CAPABILITY_LABELS[c] || c}
              </Tag>
            ))}
          </Space>
        </Descriptions.Item>
      </Descriptions>
      <Button block danger icon={<LogoutOutlined />} loading={loggingOut} onClick={() => void onLogout()} style={{ marginTop: 8 }}>
        退出登录
      </Button>
    </div>
  );

  return (
    <Dropdown popupRender={() => content} trigger={['click']} placement="bottomRight">
      <Button type="text" aria-label="用户菜单" style={{ paddingInline: 6 }}>
        <Space size={6}>
          <Avatar size={24} icon={<UserOutlined />} />
          <span>{displayName}</span>
        </Space>
      </Button>
    </Dropdown>
  );
}
