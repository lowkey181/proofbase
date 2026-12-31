package com.example.kb.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AuthzTest {

    @Test
    void leastPrivilegeCapabilitiesByRole() {
        Actor viewer = new Actor("carol", Set.of("viewer"));
        assertThat(Authz.has(viewer, "kb:read")).isTrue();
        assertThat(Authz.has(viewer, "ops:read")).isFalse();
        assertThat(Authz.has(viewer, "ops:write")).isFalse();
        assertThat(Authz.has(viewer, "audit:read")).isFalse();

        Actor defaultUser = new Actor("dave", Set.of());
        assertThat(Authz.has(defaultUser, "kb:read")).isTrue();
        assertThat(Authz.has(defaultUser, "ops:read")).isFalse();
        assertThat(Authz.has(defaultUser, "audit:read")).isFalse();

        Actor editor = new Actor("bob", Set.of("editor"));
        assertThat(Authz.has(editor, "ops:read")).isFalse();
        assertThat(Authz.has(editor, "ops:write")).isFalse();
        assertThat(Authz.has(editor, "audit:read")).isFalse();
        assertThat(Authz.has(editor, "kb:write")).isTrue();
        assertThatThrownBy(() -> Authz.require(editor, "ops:write"))
                .isInstanceOf(KbException.class)
                .satisfies(e -> assertThat(((KbException) e).code()).isEqualTo(ErrorCode.AUTH_FORBIDDEN));

        Actor ops = new Actor("olivia", Set.of("ops"));
        assertThat(Authz.has(ops, "ops:read")).isTrue();
        assertThat(Authz.has(ops, "ops:write")).isTrue();
        assertThat(Authz.has(ops, "audit:read")).isTrue();

        Actor admin = new Actor("alice", Set.of("admin"));
        assertThat(Authz.isAdmin(admin)).isTrue();
        assertThat(Authz.has(admin, "ops:write")).isTrue();
        assertThatThrownBy(() -> Authz.requireAdmin(editor)).isInstanceOf(KbException.class);
    }
}
