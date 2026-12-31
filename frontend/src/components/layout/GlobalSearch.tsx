import { useEffect, useMemo, useState } from 'react';
import { AutoComplete, Input, Typography } from 'antd';
import { FileTextOutlined, SearchOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import { globalApi } from '@/api/endpoints/global';
import { useAppStore } from '@/stores/app';
import { queryKeys } from '@/utils/queryKeys';

const ERROR_CODE_RE = /^[A-Z][A-Z0-9]*[_-][A-Z0-9_]+$/;

function useDebounced(value: string, delay = 300): string {
  const [debounced, setDebounced] = useState(value);
  useEffect(() => {
    const timer = setTimeout(() => setDebounced(value), delay);
    return () => clearTimeout(timer);
  }, [value, delay]);
  return debounced;
}

interface SearchOption {
  value: string;
  label: React.ReactNode;
}

/**
 * Global search (F-APP-05): cross-KB backend search (GET /api/search/global) over document titles and active
 * chunk contents, plus an error-code shortcut into the retrieval debugger. Results are filtered by the caller's
 * ACL on the backend.
 */
export function GlobalSearch() {
  const navigate = useNavigate();
  const params = useParams();
  const currentKbId = useAppStore((s) => s.currentKbId);
  const setCurrentKb = useAppStore((s) => s.setCurrentKb);
  const kbId = params.kbId || currentKbId;
  const [keyword, setKeyword] = useState('');
  const debounced = useDebounced(keyword.trim(), 300);

  const { data, isFetching } = useQuery({
    queryKey: queryKeys.globalSearch(debounced),
    queryFn: () => globalApi.search(debounced, 8),
    enabled: debounced.length > 0,
    staleTime: 15_000,
  });

  const options = useMemo<SearchOption[]>(() => {
    if (!debounced) return [];
    const result: SearchOption[] = [];
    if (ERROR_CODE_RE.test(debounced.toUpperCase())) {
      result.push({
        value: `__search__:${debounced}`,
        label: (
          <span>
            <SearchOutlined /> 在检索调试台检索错误码 <Typography.Text code>{debounced}</Typography.Text>
          </span>
        ),
      });
    }
    for (const doc of data?.documents ?? []) {
      result.push({
        value: `__doc__:${doc.kbId}:${doc.docId}`,
        label: (
          <span>
            <FileTextOutlined /> {doc.title}
            <Typography.Text type="secondary" style={{ marginLeft: 6, fontSize: 12 }}>
              {doc.kbName} · {doc.fileType || '文档'}
            </Typography.Text>
          </span>
        ),
      });
    }
    for (const chunk of data?.chunks ?? []) {
      result.push({
        value: `__chunk__:${chunk.kbId}:${chunk.docId}:${chunk.chunkId}`,
        label: (
          <span>
            <SearchOutlined /> {chunk.docTitle}
            <Typography.Text type="secondary" style={{ marginLeft: 6, fontSize: 12 }}>
              {chunk.kbName} · #{chunk.ordinal} · {chunk.snippet.slice(0, 40)}
            </Typography.Text>
          </span>
        ),
      });
    }
    if (result.length === 0) {
      result.push({
        value: `__search__:${debounced}`,
        label: <span>{isFetching ? '搜索中…' : '未找到匹配文档/正文，在检索调试台语义检索「' + debounced + '」'}</span>,
      });
    }
    return result;
  }, [debounced, data, isFetching]);

  const goSearch = (q: string) => {
    if (!kbId) {
      navigate(`/kbs?keyword=${encodeURIComponent(q)}`);
      return;
    }
    navigate(`/kbs/${kbId}/search?q=${encodeURIComponent(q)}`);
  };

  const onSelect = (value: string) => {
    if (value.startsWith('__doc__:')) {
      const [, hitKbId, docId] = value.split(':');
      setCurrentKb(hitKbId);
      navigate(`/kbs/${hitKbId}/documents/${docId}`);
    } else if (value.startsWith('__chunk__:')) {
      const [, hitKbId, docId, chunkId] = value.split(':');
      setCurrentKb(hitKbId);
      navigate(`/kbs/${hitKbId}/documents/${docId}/chunks?chunk=${chunkId}`);
    } else if (value.startsWith('__search__:')) {
      goSearch(value.slice('__search__:'.length));
    }
    setKeyword('');
  };

  const onEnter = () => {
    const q = keyword.trim();
    if (!q) return;
    if (ERROR_CODE_RE.test(q.toUpperCase())) {
      goSearch(q);
      return;
    }
    const firstHit = options.find((o) => o.value.startsWith('__doc__:') || o.value.startsWith('__chunk__:'));
    if (firstHit) onSelect(firstHit.value);
    else goSearch(q);
    setKeyword('');
  };

  return (
    <AutoComplete
      style={{ width: 320 }}
      options={options}
      value={keyword}
      onChange={setKeyword}
      onSelect={onSelect}
      popupMatchSelectWidth={420}
      notFoundContent={null}
    >
      <Input
        allowClear
        aria-label="全局搜索"
        placeholder="全局搜索文档标题、正文与错误码"
        prefix={<SearchOutlined />}
        onPressEnter={onEnter}
      />
    </AutoComplete>
  );
}
