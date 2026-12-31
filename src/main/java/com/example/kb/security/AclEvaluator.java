package com.example.kb.security;

import com.example.kb.common.Actor;
import com.example.kb.common.KbException;
import com.example.kb.common.ErrorCode;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.Permission;
import com.example.kb.domain.PrincipalType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 纯 ACL 判定规则（S-01、S-07）：
 *  - 默认拒绝；
 *  - owner 始终拥有 ADMIN；
 *  - 有效权限取知识库级和文档级条目的并集（最高权限）；
 *  - 没有任何显式条目的资源只对其 owner（和被授予 ADMIN 的人）可见。
 */
public final class AclEvaluator {

    private AclEvaluator() {
    }

    /** 按 (principalType, principalId) 合并条目，保留最高权限。 */
    public static List<AclEntry> merge(List<AclEntry>... lists) {
        Map<String, AclEntry> map = new LinkedHashMap<>();
        if (lists != null) {
            for (List<AclEntry> list : lists) {
                if (list == null) {
                    continue;
                }
                for (AclEntry e : list) {
                    if (e == null || e.principalId() == null || e.permission() == null || e.principalType() == null) {
                        continue;
                    }
                    String key = e.principalKey();
                    AclEntry existing = map.get(key);
                    if (existing == null || e.permission().rank() > existing.permission().rank()) {
                        map.put(key, e);
                    }
                }
            }
        }
        return new ArrayList<>(map.values());
    }

    /** 知识库物化 ACL：显式条目加上 owner 的 ADMIN（owner 始终可管理）。 */
    public static List<AclEntry> materializeKb(String ownerId, List<AclEntry> kbEntries) {
        List<AclEntry> merged = merge(kbEntries, List.of(new AclEntry(PrincipalType.USER, ownerId, Permission.ADMIN)));
        return merged;
    }

    /** 文档的有效 ACL：物化的知识库 ACL 与 DOCUMENT 级条目合并。 */
    public static List<AclEntry> effectiveDocumentAcl(String ownerId, List<AclEntry> kbEntries, List<AclEntry> docEntries) {
        return merge(materializeKb(ownerId, kbEntries), docEntries);
    }

    public static Permission permissionOf(Actor actor, String ownerId, List<AclEntry> effectiveAcl) {
        if (actor == null || !actor.authenticated()) {
            return null;
        }
        Permission best = null;
        if (actor.userId().equals(ownerId)) {
            best = Permission.ADMIN;
        }
        if (effectiveAcl != null) {
            for (AclEntry e : effectiveAcl) {
                boolean match = (e.principalType() == PrincipalType.USER && e.principalId().equals(actor.userId()))
                        || (e.principalType() == PrincipalType.ROLE && actor.roles().contains(e.principalId()));
                if (match && (best == null || e.permission().rank() > best.rank())) {
                    best = e.permission();
                }
            }
        }
        return best;
    }

    public static boolean hasPermission(Actor actor, String ownerId, List<AclEntry> effectiveAcl, Permission required) {
        Permission p = permissionOf(actor, ownerId, effectiveAcl);
        return p != null && p.atLeast(required);
    }

    public static List<String> principalKeys(Actor actor) {
        List<String> keys = new ArrayList<>();
        if (actor == null) {
            return keys;
        }
        if (actor.userId() != null) {
            keys.add("USER:" + actor.userId());
        }
        for (String role : actor.roles()) {
            keys.add("ROLE:" + role);
        }
        return keys;
    }

    public static void require(boolean condition) {
        if (!condition) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN);
        }
    }
}
