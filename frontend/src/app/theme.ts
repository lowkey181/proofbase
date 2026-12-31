import { theme as antdTheme, type ThemeConfig } from 'antd';
import type { ThemeMode } from '@/stores/app';

/** Ant Design token customisation (F-APP-08): the same tokens drive both light and dark schemes. */
export function buildTheme(mode: ThemeMode): ThemeConfig {
  return {
    algorithm: mode === 'dark' ? antdTheme.darkAlgorithm : antdTheme.defaultAlgorithm,
    token: {
      colorPrimary: '#2563eb',
      colorInfo: '#2563eb',
      borderRadius: 6,
      fontSize: 13,
      colorBgLayout: mode === 'dark' ? '#0d1117' : '#f3f5f8',
    },
    components: {
      Layout: {
        headerHeight: 52,
        headerPadding: '0 16px',
        siderBg: mode === 'dark' ? '#111827' : '#ffffff',
        headerBg: mode === 'dark' ? '#111827' : '#ffffff',
      },
      Table: {
        cellPaddingBlockSM: 6,
        cellPaddingInlineSM: 8,
      },
      Card: {
        paddingLG: 16,
      },
    },
  };
}
