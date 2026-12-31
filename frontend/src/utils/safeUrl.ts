/** URL safety helpers: only http(s) and in-app absolute paths are allowed for navigations (section 8). */

export function isSafeHref(href: string | null | undefined): boolean {
  if (!href) return false;
  const trimmed = href.trim();
  if (trimmed.startsWith('/') && !trimmed.startsWith('//')) return true;
  try {
    const url = new URL(trimmed, 'https://placeholder.invalid');
    return url.protocol === 'http:' || url.protocol === 'https:';
  } catch {
    return false;
  }
}

/** Reads the `redirect` query parameter and only keeps safe in-app paths (prevents open redirects). */
export function safeRedirect(raw: string | null | undefined, fallback = '/kbs'): string {
  if (!raw) return fallback;
  try {
    const decoded = decodeURIComponent(raw);
    if (decoded.startsWith('/') && !decoded.startsWith('//') && !decoded.startsWith('/login')) {
      return decoded;
    }
  } catch {
    return fallback;
  }
  return fallback;
}
