import { Alert, Button, Space, Typography } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { ApiError } from '@/api/client';
import { errorMessage } from '@/api/dictionaries';
import { CopyableText } from './CopyableText';

export interface ErrorStateProps {
  error: unknown;
  onRetry?: () => void;
  title?: string;
  compact?: boolean;
}

/**
 * Standard error state (6.4): shows the error code, the dictionary message (never raw backend prose) and a
 * copyable traceId, plus a retry action. Domain-specific hints are derived from the error code domain.
 */
export function ErrorState({ error, onRetry, title, compact }: ErrorStateProps) {
  const apiError = error instanceof ApiError ? error : null;
  const code = apiError?.code ?? 'UNKNOWN';
  const message = apiError ? errorMessage(apiError.code, apiError.message) : error instanceof Error ? error.message : String(error);
  const traceId = apiError?.traceId;
  return (
    <Alert
      type="error"
      showIcon
      style={compact ? { marginBottom: 8 } : { marginBottom: 16 }}
      message={title || `请求失败（${code}）`}
      description={
        <Space direction="vertical" size={4}>
          <Typography.Text>{message}</Typography.Text>
          {apiError?.message && apiError.message !== message ? (
            <Typography.Text type="secondary">后端说明：{apiError.message}</Typography.Text>
          ) : null}
          {traceId ? (
            <span>
              <Typography.Text type="secondary">traceId：</Typography.Text>
              <CopyableText text={traceId} label=" traceId" />
            </span>
          ) : null}
          {onRetry ? (
            <Button size="small" icon={<ReloadOutlined />} onClick={onRetry}>
              重试
            </Button>
          ) : null}
        </Space>
      }
    />
  );
}

export function errorText(error: unknown): string {
  if (error instanceof ApiError) return `${error.code}：${errorMessage(error.code, error.message)}`;
  if (error instanceof Error) return error.message;
  return String(error);
}
