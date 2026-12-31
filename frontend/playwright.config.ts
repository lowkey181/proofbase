import os from 'node:os';
import path from 'node:path';
import { defineConfig, devices } from '@playwright/test';

/**
 * Playwright configuration. The three critical paths run against the Vite dev server with the MSW mock layer
 * (VITE_ENABLE_MOCK=true) so they are reproducible without a backend; set VITE_ENABLE_MOCK=false and
 * KB_BACKEND_URL to point the same specs at a real Spring Boot instance.
 */
export default defineConfig({
  testDir: './tests/e2e',
  outputDir: path.join(os.tmpdir(), 'kb-frontend-e2e-results'),
  preserveOutput: 'always',
  timeout: 90_000,
  expect: { timeout: 15_000 },
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: [['list']],
  use: {
    baseURL: 'http://localhost:4173',
    viewport: { width: 1440, height: 900 },
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    acceptDownloads: true,
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    command: 'npm run dev -- --host 127.0.0.1 --port 4173 --strictPort',
    url: 'http://127.0.0.1:4173',
    reuseExistingServer: true,
    timeout: 120_000,
    env: {
      VITE_ENABLE_MOCK: process.env.VITE_ENABLE_MOCK ?? 'true',
      VITE_DEV_PORT: '4173',
    },
  },
});
