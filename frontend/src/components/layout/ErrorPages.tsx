import { Button, Result, Typography } from 'antd';
import { useNavigate, useRouteError } from 'react-router-dom';
import { ApiError } from '@/api/client';
import { errorMessage } from '@/api/dictionaries';
import { ErrorState } from '@/components/common/ErrorState';

export function NotFoundPage() {
  const navigate = useNavigate();
  return (
    <Result
      status="404"
      title="404 页面不存在"
      subTitle="请检查地址是否正确，或从左侧导航重新进入。"
      extra={
        <Button type="primary" onClick={() => navigate('/kbs')}>
          返回知识空间
        </Button>
      }
    />
  );
}

/** Route-level error boundary (data router errorElement) — catches render errors and loader failures. */
export function RouteErrorPage() {
  const error = useRouteError();
  const navigate = useNavigate();
  if (error instanceof ApiError) {
    return (
      <div style={{ padding: 24 }}>
        <ErrorState error={error} title={`页面加载失败（${error.code}）`} onRetry={() => navigate(0)} />
      </div>
    );
  }
  const message = error instanceof Error ? error.message : '页面渲染出现异常';
  return (
    <Result
      status="500"
      title="页面出现异常"
      subTitle={<Typography.Text>{errorMessage('UNKNOWN')}：{message}</Typography.Text>}
      extra={
        <Button type="primary" onClick={() => navigate(0)}>
          重新加载
        </Button>
      }
    />
  );
}
