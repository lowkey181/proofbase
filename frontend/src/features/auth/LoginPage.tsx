import { useEffect, useState } from 'react';
import { Alert, Button, Card, Form, Input, Space, Tag, Typography, App } from 'antd';
import { LockOutlined, UserOutlined } from '@ant-design/icons';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { ApiError } from '@/api/client';
import { DEMO_USERS, capabilitiesFromBackend, errorMessage } from '@/api/dictionaries';
import { authApi } from '@/api/endpoints/auth';
import { useSessionStore } from '@/stores/session';
import { safeRedirect } from '@/utils/safeUrl';

interface LoginFormValues {
  username: string;
  password: string;
}

/**
 * Login page (F-AUTH-01 / F-AUTH-02): username + password are verified by POST /api/auth/login, which returns an
 * opaque session token and the server capability list. The token is kept in memory + sessionStorage and sent as
 * Authorization: Bearer by the API/SSE layers.
 */
export default function LoginPage() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const { message } = App.useApp();
  const login = useSessionStore((s) => s.login);
  const user = useSessionStore((s) => s.user);
  const [form] = Form.useForm<LoginFormValues>();
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<ApiError | null>(null);
  const redirect = safeRedirect(searchParams.get('redirect'));

  useEffect(() => {
    if (user && !submitting) {
      navigate(redirect, { replace: true });
    }
  }, [user, submitting, redirect, navigate]);

  const onFinish = async (values: LoginFormValues) => {
    setSubmitting(true);
    setError(null);
    const username = values.username.trim();
    try {
      const identity = await authApi.login(username, values.password);
      if (!identity || typeof identity.userId !== 'string' || !identity.token) {
        throw new ApiError('UNKNOWN', '登录响应缺少会话令牌', 200, '');
      }
      const roles = Array.isArray(identity.roles) ? identity.roles : [];
      const demo = DEMO_USERS.find((u) => u.userId === identity.userId);
      login(
        { userId: identity.userId, roles, displayName: demo?.displayName },
        { token: identity.token, capabilities: capabilitiesFromBackend(identity.capabilities, roles) },
      );
      void message.success('登录成功');
      navigate(redirect, { replace: true });
    } catch (err) {
      if (err instanceof ApiError) {
        setError(err);
        if (err.code === 'AUTH_UNAUTHENTICATED') {
          void message.error('用户名或密码错误');
        } else {
          void message.error(errorMessage(err.code, err.message));
        }
      } else {
        void message.error('登录失败，请稍后重试');
      }
    } finally {
      setSubmitting(false);
    }
  };

  const fillDemo = (index: number) => {
    const demo = DEMO_USERS[index];
    form.setFieldsValue({ username: demo.userId });
  };

  return (
    <div className="login-page">
      <Card className="login-card" title="企业知识库问答系统">
        <Typography.Paragraph type="secondary">
          请使用账号密码登录。登录成功后服务端签发不透明会话令牌，浏览器仅以{' '}
          <Typography.Text code>Authorization: Bearer</Typography.Text> 访问接口，会话保存在当前标签页。
        </Typography.Paragraph>
        <Space wrap style={{ marginBottom: 12 }}>
          {DEMO_USERS.map((demo, index) => (
            <Tag key={demo.userId} style={{ cursor: 'pointer' }} onClick={() => fillDemo(index)}>
              演示账号：{demo.userId}
            </Tag>
          ))}
        </Space>
        {error ? (
          <Alert
            type="error"
            showIcon
            style={{ marginBottom: 12 }}
            message={error.code === 'AUTH_UNAUTHENTICATED' ? '用户名或密码错误' : `登录失败（${error.code}）`}
            description={error.traceId ? `traceId：${error.traceId}` : undefined}
          />
        ) : null}
        <Form<LoginFormValues>
          form={form}
          layout="vertical"
          initialValues={{ username: '', password: '' }}
          onFinish={onFinish}
          requiredMark={false}
        >
          <Form.Item
            label="用户名"
            name="username"
            rules={[
              { required: true, message: '请输入用户名' },
              { max: 128, message: '用户名不超过 128 个字符' },
              { pattern: /^\S+$/, message: '用户名不能包含空白字符' },
            ]}
          >
            <Input prefix={<UserOutlined />} placeholder="例如 alice" autoComplete="username" data-testid="login-user-id" />
          </Form.Item>
          <Form.Item label="密码" name="password" rules={[{ required: true, message: '请输入密码' }]}>
            <Input.Password prefix={<LockOutlined />} placeholder="请输入密码" autoComplete="current-password" data-testid="login-password" />
          </Form.Item>
          <Button type="primary" htmlType="submit" block loading={submitting} icon={<LockOutlined />} data-testid="login-submit">
            登录
          </Button>
        </Form>
      </Card>
    </div>
  );
}
