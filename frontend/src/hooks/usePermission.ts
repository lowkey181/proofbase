import type { Capability } from '@/api/dictionaries';
import { useSessionStore } from '@/stores/session';

/** Capability check for UI visibility only; the backend remains the final authority (6.5). */
export function usePermission(capability?: Capability): boolean {
  const capabilities = useSessionStore((s) => s.capabilities);
  if (!capability) return true;
  return capabilities.includes(capability);
}

export function useCapabilities(): Capability[] {
  return useSessionStore((s) => s.capabilities);
}

/** Polling interval helper (6.7): 2s while the task is active, false once terminal or hidden. */
export function pollInterval(active: boolean, ms = 2000): number | false {
  return active ? ms : false;
}

export function isTerminalStatus(status: string | undefined | null): boolean {
  return status === 'SUCCEEDED' || status === 'FAILED' || status === 'CANCELLED' || status === 'SUCCEEDED' || status === 'COMPLETED';
}
