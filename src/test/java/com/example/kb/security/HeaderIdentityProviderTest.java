package com.example.kb.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.kb.common.Actor;
import com.example.kb.config.KbProperties;
import com.example.kb.repository.CatalogRepository;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class HeaderIdentityProviderTest {

    private static HeaderIdentityProvider provider(KbProperties props, AuthService auth, CatalogRepository catalog) {
        return new HeaderIdentityProvider(props, auth, catalog);
    }

    @Test
    void clientSuppliedIdentityHeadersAreIgnoredWithoutGatewaySecret() {
        HeaderIdentityProvider provider = provider(new KbProperties(), mock(AuthService.class), mock(CatalogRepository.class));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-User-Id", "alice");
        request.addHeader("X-Roles", "admin,editor");
        Actor actor = provider.resolve(request);
        assertFalse(actor.authenticated());
    }

    @Test
    void sessionTokenResolvesThroughAuthService() {
        AuthService auth = mock(AuthService.class);
        when(auth.resolveToken("tok-1")).thenReturn(new Actor("alice", Set.of("admin")));
        HeaderIdentityProvider provider = provider(new KbProperties(), auth, mock(CatalogRepository.class));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer tok-1");
        Actor actor = provider.resolve(request);
        assertTrue(actor.authenticated());
        assertEquals("alice", actor.userId());
        assertTrue(actor.roles().contains("admin"));
    }

    @Test
    void gatewaySecretRejectsRequestsWithoutMatchingHeaderWhenConfigured() {
        KbProperties props = new KbProperties();
        props.getSecurity().setGatewaySecret("s3cret");
        AuthService auth = mock(AuthService.class);
        CatalogRepository catalog = mock(CatalogRepository.class);
        when(catalog.rolesOf("alice")).thenReturn(List.of("editor"));
        HeaderIdentityProvider provider = provider(props, auth, catalog);

        MockHttpServletRequest missing = new MockHttpServletRequest();
        missing.addHeader("X-User-Id", "alice");
        assertFalse(provider.resolve(missing).authenticated());

        MockHttpServletRequest wrong = new MockHttpServletRequest();
        wrong.addHeader("X-User-Id", "alice");
        wrong.addHeader("X-Gateway-Secret", "nope");
        assertFalse(provider.resolve(wrong).authenticated());

        MockHttpServletRequest ok = new MockHttpServletRequest();
        ok.addHeader("X-User-Id", "alice");
        ok.addHeader("X-Gateway-Secret", "s3cret");
        Actor actor = provider.resolve(ok);
        assertTrue(actor.authenticated());
        assertEquals("alice", actor.userId());
        assertEquals(Set.of("editor"), actor.roles());
    }

    @Test
    void gatewayModePrefersDatabaseRolesAndOnlyFallsBackToHeaderRolesWhenUnknown() {
        KbProperties props = new KbProperties();
        props.getSecurity().setGatewaySecret("s3cret");
        AuthService auth = mock(AuthService.class);
        CatalogRepository catalog = mock(CatalogRepository.class);
        when(catalog.rolesOf("alice")).thenReturn(List.of("viewer"));
        when(catalog.rolesOf("ghost")).thenReturn(List.of());
        HeaderIdentityProvider provider = provider(props, auth, catalog);

        MockHttpServletRequest stored = new MockHttpServletRequest();
        stored.addHeader("X-User-Id", "alice");
        stored.addHeader("X-Roles", "admin");
        stored.addHeader("X-Gateway-Secret", "s3cret");
        assertEquals(Set.of("viewer"), provider.resolve(stored).roles());

        MockHttpServletRequest unknown = new MockHttpServletRequest();
        unknown.addHeader("X-User-Id", "ghost");
        unknown.addHeader("X-Roles", "editor");
        unknown.addHeader("X-Gateway-Secret", "s3cret");
        assertEquals(Set.of("editor"), provider.resolve(unknown).roles());
    }
}
