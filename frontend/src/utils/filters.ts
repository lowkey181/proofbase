/** Filter serialisation and scalar-only sanitisation (client mirror of backend FilterValueCoercer, I-05). */

export type FilterValue = string | number | boolean;
export type Filters = Record<string, FilterValue>;

/** Rejects nested structures (objects / arrays) and returns a plain scalar map. */
export function sanitizeFilters(raw: Record<string, unknown> | undefined | null): Filters {
  const out: Filters = {};
  if (!raw) return out;
  for (const [key, value] of Object.entries(raw)) {
    if (value === undefined || value === null) continue;
    if (typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean') {
      out[key] = value;
    } else {
      throw new Error(`过滤值只接受 String / Number / Boolean：${key}`);
    }
  }
  return out;
}

/** Deterministic, key-sorted serialisation used inside TanStack Query keys. */
export function serializeFilters(filters?: Record<string, unknown> | null): string {
  if (!filters) return '';
  const keys = Object.keys(filters)
    .filter((k) => filters[k] !== undefined && filters[k] !== null)
    .sort();
  if (keys.length === 0) return '';
  return keys.map((k) => `${encodeURIComponent(k)}=${encodeURIComponent(String(filters[k]))}`).join('&');
}

/** Converts a filters map to a stable plain object for query keys. */
export function filtersKey(filters?: Record<string, unknown> | null): Record<string, FilterValue> | null {
  if (!filters) return null;
  const entries = Object.entries(filters)
    .filter(([, v]) => v !== undefined && v !== null && v !== '')
    .sort(([a], [b]) => a.localeCompare(b));
  if (entries.length === 0) return null;
  return Object.fromEntries(entries) as Record<string, FilterValue>;
}

/** Appends a filters object as query parameters. */
export function appendFilterParams(params: URLSearchParams, filters?: Record<string, unknown> | null): void {
  if (!filters) return;
  for (const [key, value] of Object.entries(filters)) {
    if (value === undefined || value === null || value === '') continue;
    params.append(key, String(value));
  }
}
