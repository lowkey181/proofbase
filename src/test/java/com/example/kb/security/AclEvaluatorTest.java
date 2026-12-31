package com.example.kb.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.kb.common.Actor;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.Permission;
import com.example.kb.domain.PrincipalType;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** S-07：默认拒绝；owner / 成员 / 角色 / 无权限规则；知识库与文档 ACL 合并。 */
class AclEvaluatorTest {

    private static final String OWNER = "alice";

    @Test
    void ownerAlwaysHasAdminEvenWithoutEntries() {
        Actor owner = new Actor(OWNER, Set.of());
        assertThat(AclEvaluator.permissionOf(owner, OWNER, List.of())).isEqualTo(Permission.ADMIN);
        assertThat(AclEvaluator.hasPermission(owner, OWNER, List.of(), Permission.ADMIN)).isTrue();
    }

    @Test
    void userEntryGrantsReadAndRoleEntryGrantsWrite() {
        List<AclEntry> acl = List.of(
                new AclEntry(PrincipalType.USER, "bob", Permission.READ),
                new AclEntry(PrincipalType.ROLE, "editors", Permission.WRITE));
        Actor bob = new Actor("bob", Set.of("staff"));
        Actor carol = new Actor("carol", Set.of("editors"));
        assertThat(AclEvaluator.permissionOf(bob, OWNER, acl)).isEqualTo(Permission.READ);
        assertThat(AclEvaluator.hasPermission(bob, OWNER, acl, Permission.WRITE)).isFalse();
        assertThat(AclEvaluator.permissionOf(carol, OWNER, acl)).isEqualTo(Permission.WRITE);
        assertThat(AclEvaluator.hasPermission(carol, OWNER, acl, Permission.WRITE)).isTrue();
    }

    @Test
    void unauthorizedUserIsDeniedByDefault() {
        Actor mallory = new Actor("mallory", Set.of("staff"));
        List<AclEntry> acl = List.of(new AclEntry(PrincipalType.USER, "bob", Permission.ADMIN));
        assertThat(AclEvaluator.permissionOf(mallory, OWNER, acl)).isNull();
        assertThat(AclEvaluator.hasPermission(mallory, OWNER, acl, Permission.READ)).isFalse();
        assertThat(AclEvaluator.permissionOf(new Actor(null, Set.of()), OWNER, acl)).isNull();
    }

    @Test
    void mergeTakesHighestPermissionPerPrincipal() {
        List<AclEntry> merged = AclEvaluator.merge(
                List.of(new AclEntry(PrincipalType.USER, "bob", Permission.READ)),
                List.of(new AclEntry(PrincipalType.USER, "bob", Permission.ADMIN),
                        new AclEntry(PrincipalType.USER, "dave", Permission.READ)));
        assertThat(merged).containsExactlyInAnyOrder(
                new AclEntry(PrincipalType.USER, "bob", Permission.ADMIN),
                new AclEntry(PrincipalType.USER, "dave", Permission.READ));
    }

    @Test
    void effectiveDocumentAclCombinesKbAndDocumentEntries() {
        List<AclEntry> kbEntries = List.of(new AclEntry(PrincipalType.ROLE, "staff", Permission.READ));
        List<AclEntry> docEntries = List.of(new AclEntry(PrincipalType.USER, "bob", Permission.WRITE));
        List<AclEntry> effective = AclEvaluator.effectiveDocumentAcl(OWNER, kbEntries, docEntries);
        Actor bob = new Actor("bob", Set.of("staff"));
        Actor erin = new Actor("erin", Set.of("staff"));
        assertThat(AclEvaluator.permissionOf(bob, OWNER, effective)).isEqualTo(Permission.WRITE);
        assertThat(AclEvaluator.permissionOf(erin, OWNER, effective)).isEqualTo(Permission.READ);
        assertThat(effective).contains(new AclEntry(PrincipalType.USER, OWNER, Permission.ADMIN));
    }

    @Test
    void principalKeysCoverUserAndRoles() {
        Actor actor = new Actor("bob", Set.of("staff", "editors"));
        assertThat(AclEvaluator.principalKeys(actor)).containsExactlyInAnyOrder("USER:bob", "ROLE:staff", "ROLE:editors");
    }
}
