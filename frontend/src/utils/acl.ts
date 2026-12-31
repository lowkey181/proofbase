import type { AclEntry, Permission, SessionUser } from '@/api/types';

const RANK: Record<Permission, number> = { READ: 1, WRITE: 2, ADMIN: 3 };

/** Display-only projection of the ACL returned by the backend (the backend still enforces access). */
export function myPermission(acl: AclEntry[] | null | undefined, ownerId: string | null | undefined, user: SessionUser | null): Permission | null {
  if (!user) return null;
  if (ownerId && ownerId === user.userId) return 'ADMIN';
  let best: Permission | null = null;
  for (const entry of acl || []) {
    const match =
      (entry.principalType === 'USER' && entry.principalId === user.userId) ||
      (entry.principalType === 'ROLE' && user.roles.includes(entry.principalId));
    if (match && (!best || RANK[entry.permission] > RANK[best])) {
      best = entry.permission;
    }
  }
  return best;
}

export function permissionLabel(permission: Permission | null): string {
  switch (permission) {
    case 'ADMIN':
      return 'ADMIN（管理）';
    case 'WRITE':
      return 'WRITE（读写）';
    case 'READ':
      return 'READ（只读）';
    default:
      return '无权限';
  }
}
