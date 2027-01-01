/*
 * Copyright © 2026 James Carman
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jwcarman.who.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.who.core.domain.Identity;
import org.jwcarman.who.core.domain.IdentityStatus;
import org.jwcarman.who.core.domain.WhoPrincipal;
import org.jwcarman.who.core.event.SignInMethod;
import org.jwcarman.who.core.event.SignInSucceeded;
import org.jwcarman.who.core.event.WhoEvent;
import org.jwcarman.who.core.event.WhoEventPublisher;
import org.jwcarman.who.core.repository.IdentityRepository;
import org.jwcarman.who.core.service.WhoService;
import org.jwcarman.who.federated.FederatedCredential;
import org.jwcarman.who.spring.security.WhoAuthenticationToken;
import org.jwcarman.who.spring.security.WhoPaths;
import org.jwcarman.who.spring.security.WhoSession;
import org.jwcarman.who.spring.security.WhoSessionSecurityContextRepository;
import org.jwcarman.who.spring.security.web.LastSignInCookie;
import org.jwcarman.who.spring.security.web.WhoExceptionHandoff;
import org.jwcarman.who.test.InMemorySessionRecordRepository;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.FactorGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;

import com.nimbusds.jose.util.JSONObjectUtils;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PendingSignUpFilterTest {

  private final IdentityRepository identities = mock(IdentityRepository.class);
  private final OidcSignUpService signUpService = mock(OidcSignUpService.class);
  private final PendingSignUpFilter filter =
      new PendingSignUpFilter(
          WhoPaths.defaults(),
          signUpService,
          identities,
          whoSessionRepository(mock(WhoService.class), Clock.systemUTC()),
          mock(SessionAuthenticationStrategy.class),
          new PendingSignUps(),
          new WhoExceptionHandoff(WhoPaths.defaults(), null),
          WhoEventPublisher.NOOP,
          null,
          Clock.systemUTC(),
          Duration.ofMinutes(10));

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void confirming_a_link_signed_in_without_a_browser_session_is_401_and_links_nothing()
      throws Exception {
    Identity bob = Identity.create(IdentityStatus.ACTIVE);
    SecurityContextHolder.getContext()
        .setAuthentication(
            new WhoAuthenticationToken(
                new WhoPrincipal(bob, Set.of()), bob.id(), SignInMethod.API_KEY));
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/who/oidc/pending/link");
    request.setServletPath("/who/oidc/pending/link");
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, new MockFilterChain());

    assertThat(response.getStatus()).isEqualTo(401);
    verifyNoInteractions(identities, signUpService);
  }

  @Test
  void old_path_is_not_served() throws Exception {
    for (String old : new String[] {"/who/oidc/sign-up", "/who/oidc/link"}) {
      MockHttpServletRequest request = new MockHttpServletRequest("POST", old);
      request.setServletPath(old);
      MockFilterChain chain = new MockFilterChain();

      filter.doFilter(request, new MockHttpServletResponse(), chain);

      assertThat(chain.getRequest()).isSameAs(request);
    }
    verifyNoInteractions(identities, signUpService);
  }

  @Test
  void a_sign_up_signs_in_stamped_with_its_time() throws Exception {
    Instant now = Instant.parse("2026-11-16T10:00:00Z");
    SessionAuthenticationStrategy strategy = mock(SessionAuthenticationStrategy.class);
    PendingSignUps pendingSignUps = new PendingSignUps();
    PendingSignUpFilter fixed =
        new PendingSignUpFilter(
            WhoPaths.defaults(),
            signUpService,
            identities,
            whoSessionRepository(mock(WhoService.class), Clock.fixed(now, ZoneOffset.UTC)),
            strategy,
            pendingSignUps,
            new WhoExceptionHandoff(WhoPaths.defaults(), null),
            WhoEventPublisher.NOOP,
            null,
            Clock.fixed(now, ZoneOffset.UTC),
            Duration.ofMinutes(10));
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/who/oidc/pending/sign-up");
    request.setServletPath("/who/oidc/pending/sign-up");
    pendingSignUps.save(
        request,
        new PendingSignUp(
            "google",
            "https://accounts.google.com",
            "alice-sub",
            "alice@example.com",
            "alice@example.com",
            Map.of(),
            null,
            now.plusSeconds(600)));
    Identity alice = Identity.create(IdentityStatus.ACTIVE);
    when(signUpService.signUp(any()))
        .thenReturn(
            new OidcSignUpService.SignedUp(new WhoPrincipal(alice, Set.of()), UUID.randomUUID()));

    fixed.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

    ArgumentCaptor<Authentication> signedIn = ArgumentCaptor.forClass(Authentication.class);
    verify(strategy).onAuthentication(signedIn.capture(), any(), any());
    WhoAuthenticationToken who = (WhoAuthenticationToken) signedIn.getValue();
    assertThat(who.signInFactor())
        .hasValueSatisfying(
            factor -> {
              assertThat(factor.getAuthority())
                  .isEqualTo(FactorGrantedAuthority.AUTHORIZATION_CODE_AUTHORITY);
              assertThat(factor.getIssuedAt()).isEqualTo(now);
            });
  }

  private static WhoSessionSecurityContextRepository whoSessionRepository(
      WhoService whoService, Clock clock) {
    return new WhoSessionSecurityContextRepository(
        whoService,
        InMemorySessionRecordRepository.whoSessions(clock, WhoEventPublisher.NOOP),
        clock,
        WhoEventPublisher.NOOP,
        _ -> false);
  }

  /** The three endpoints over one browser session, at a fixed time. */
  @Nested
  class In_a_browser {

    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final Duration WINDOW = Duration.ofMinutes(10);
    private static final String PENDING = "/who/oidc/pending";
    private static final String SIGN_UP = "/who/oidc/pending/sign-up";
    private static final String LINK = "/who/oidc/pending/link";

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final List<WhoEvent> events = new ArrayList<>();
    private final MockHttpSession session = new MockHttpSession();
    private final SessionAuthenticationStrategy strategy =
        mock(SessionAuthenticationStrategy.class);
    private final Identity bob = Identity.create(IdentityStatus.ACTIVE);

    @BeforeEach
    void bob_exists() {
      when(identities.findById(bob.id())).thenReturn(Optional.of(bob));
    }

    private PendingSignUpFilter filter(LastSignInCookie cookie) {
      return new PendingSignUpFilter(
          WhoPaths.defaults(),
          signUpService,
          identities,
          whoSessionRepository(mock(WhoService.class), clock),
          strategy,
          new PendingSignUps(),
          new WhoExceptionHandoff(WhoPaths.defaults(), null),
          events::add,
          cookie,
          clock,
          WINDOW);
    }

    private MockHttpServletResponse send(String method, String path) throws Exception {
      return send(method, path, filter(new LastSignInCookie()));
    }

    private MockHttpServletResponse send(String method, String path, PendingSignUpFilter filter)
        throws Exception {
      MockHttpServletRequest request = new MockHttpServletRequest(method, path);
      request.setServletPath(path);
      request.setSession(session);
      MockHttpServletResponse response = new MockHttpServletResponse();
      MockFilterChain chain = new MockFilterChain();
      filter.doFilter(request, response, chain);
      assertThat(chain.getRequest()).as("the filter answers, not the application").isNull();
      return response;
    }

    private PendingSignUp pending(UUID createdFor) {
      PendingSignUp pending =
          new PendingSignUp(
              "google",
              "https://accounts.google.com",
              "alice-sub",
              "alice@example.com",
              null,
              Map.of(),
              createdFor,
              NOW.plusSeconds(1));
      session.setAttribute(PendingSignUps.ATTRIBUTE, pending);
      return pending;
    }

    private void signIn(Identity identity, Instant at) {
      UUID credentialId = UUID.randomUUID();
      session.setAttribute(
          WhoSessionSecurityContextRepository.SESSION_ATTRIBUTE,
          new WhoSession(identity.id(), credentialId, at, SignInMethod.OIDC));
      SecurityContextHolder.getContext()
          .setAuthentication(
              new WhoAuthenticationToken(
                  new WhoPrincipal(identity, Set.of()), credentialId, SignInMethod.OIDC));
    }

    private Object stillPending() {
      return session.getAttribute(PendingSignUps.ATTRIBUTE);
    }

    private static void assertRefused(MockHttpServletResponse response, int status, String code) {
      assertThat(response.getStatus()).isEqualTo(status);
      assertThat(response.getHeader(WhoExceptionHandoff.HEADER)).isEqualTo(code);
    }

    @Nested
    class Describing {

      @Test
      void signed_out_offers_a_sign_up_and_keeps_it_pending() throws Exception {
        PendingSignUp pending = pending(null);

        MockHttpServletResponse response = send("GET", PENDING);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("application/json;charset=UTF-8");
        assertThat(JSONObjectUtils.parse(response.getContentAsString()))
            .isEqualTo(
                Map.of(
                    "provider",
                    "google",
                    "displayName",
                    "alice@example.com",
                    "canSignUp",
                    true,
                    "canLink",
                    false));
        assertThat(stillPending()).isSameAs(pending);
      }

      @Test
      void signed_in_offers_a_link() throws Exception {
        signIn(bob, NOW);
        pending(bob.id());

        assertThat(JSONObjectUtils.parse(send("GET", PENDING).getContentAsString()))
            .containsEntry("canSignUp", false)
            .containsEntry("canLink", true);
      }

      @Test
      void with_nothing_pending_is_404() throws Exception {
        assertRefused(send("GET", PENDING), 404, "no-pending-sign-up");
      }

      @Test
      void another_identity_s_is_404() throws Exception {
        signIn(bob, NOW);
        pending(UUID.randomUUID());

        assertRefused(send("GET", PENDING), 404, "no-pending-sign-up");
      }
    }

    @Nested
    class Signing_up {

      private final Identity alice = Identity.create(IdentityStatus.ACTIVE);
      private final UUID credentialId = UUID.randomUUID();

      private void allowed(PendingSignUp pending) {
        when(signUpService.signUp(pending))
            .thenReturn(
                new OidcSignUpService.SignedUp(new WhoPrincipal(alice, Set.of()), credentialId));
      }

      @Test
      void signs_the_new_identity_in() throws Exception {
        allowed(pending(null));

        MockHttpServletResponse response = send("POST", SIGN_UP);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(JSONObjectUtils.parse(response.getContentAsString()))
            .isEqualTo(Map.of("identityId", alice.id().toString()));
        assertThat(session.getAttribute(WhoSessionSecurityContextRepository.SESSION_ATTRIBUTE))
            .isInstanceOfSatisfying(
                WhoSession.class,
                who -> {
                  assertThat(who.identityId()).isEqualTo(alice.id());
                  assertThat(who.credentialId()).isEqualTo(credentialId);
                });
        assertThat(events)
            .containsExactly(new SignInSucceeded(NOW, SignInMethod.OIDC, alice.id(), credentialId));
        assertThat(stillPending()).isNull();
      }

      @Test
      void protects_the_session_before_it_is_signed_in() throws Exception {
        allowed(pending(null));
        List<Object> signedInBefore = new ArrayList<>();
        doAnswer(
                _ ->
                    signedInBefore.add(
                        Optional.ofNullable(
                            session.getAttribute(
                                WhoSessionSecurityContextRepository.SESSION_ATTRIBUTE))))
            .when(strategy)
            .onAuthentication(any(), any(), any());

        send("POST", SIGN_UP);

        assertThat(signedInBefore).containsExactly(Optional.empty());
      }

      @Test
      void remembers_the_provider_in_the_last_sign_in_cookie() throws Exception {
        allowed(pending(null));

        assertThat(send("POST", SIGN_UP).getCookie(LastSignInCookie.NAME).getValue())
            .isEqualTo("google");
      }

      @Test
      void with_the_cookie_turned_off_sets_none() throws Exception {
        allowed(pending(null));

        MockHttpServletResponse response = send("POST", SIGN_UP, filter(null));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getCookies()).isEmpty();
      }

      @Test
      void refused_by_the_policy_is_403_signs_no_one_in_and_uses_the_pending_one_up()
          throws Exception {
        when(signUpService.signUp(pending(null))).thenThrow(new SignUpRefusedException());

        assertRefused(send("POST", SIGN_UP), 403, "sign-up-refused");

        assertThat(session.getAttribute(WhoSessionSecurityContextRepository.SESSION_ATTRIBUTE))
            .isNull();
        assertThat(events).isEmpty();
        verifyNoInteractions(strategy);
        assertRefused(send("POST", SIGN_UP), 404, "no-pending-sign-up");
      }

      @Test
      void while_signed_in_is_403_and_creates_nothing() throws Exception {
        signIn(bob, NOW);
        pending(null);

        assertRefused(send("POST", SIGN_UP), 403, "sign-up-refused");
        verifyNoInteractions(signUpService, strategy);
      }

      @Test
      void with_nothing_pending_is_404() throws Exception {
        assertRefused(send("POST", SIGN_UP), 404, "no-pending-sign-up");
        verifyNoInteractions(signUpService, strategy);
      }

      @Test
      void what_was_pending_for_a_link_is_404() throws Exception {
        pending(bob.id());

        assertRefused(send("POST", SIGN_UP), 404, "no-pending-sign-up");
        verifyNoInteractions(signUpService);
      }
    }

    @Nested
    class Linking {

      private final FederatedCredential credential =
          FederatedCredential.create("https://accounts.google.com", "alice-sub");

      @Test
      void adds_the_account_to_the_identity_signed_in() throws Exception {
        signIn(bob, NOW);
        PendingSignUp pending = pending(bob.id());
        when(signUpService.link(bob, pending)).thenReturn(credential);

        MockHttpServletResponse response = send("POST", LINK);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(JSONObjectUtils.parse(response.getContentAsString()))
            .isEqualTo(Map.of("credentialId", credential.id().toString()));
        assertThat(stillPending()).isNull();
        verifyNoInteractions(strategy);
      }

      @Test
      void signed_out_is_401() throws Exception {
        pending(null);

        assertRefused(send("POST", LINK), 401, "not-signed-in");
        verifyNoInteractions(signUpService);
      }

      @Test
      void by_a_session_that_no_longer_authenticates_is_401() throws Exception {
        signIn(bob, NOW);
        SecurityContextHolder.clearContext();
        pending(bob.id());

        assertRefused(send("POST", LINK), 401, "not-signed-in");
        verifyNoInteractions(signUpService);
      }

      @Test
      void once_the_sign_in_is_too_old_asks_for_a_new_one_and_keeps_it_pending() throws Exception {
        signIn(bob, NOW.minus(WINDOW));
        PendingSignUp pending = pending(bob.id());

        assertRefused(send("POST", LINK), 401, "reauthentication-required");

        verifyNoInteractions(signUpService);
        assertThat(stillPending()).isSameAs(pending);
      }

      @Test
      void with_nothing_pending_is_404() throws Exception {
        signIn(bob, NOW);

        assertRefused(send("POST", LINK), 404, "no-pending-sign-up");
        verifyNoInteractions(signUpService);
      }

      @Test
      void what_another_identity_started_is_404() throws Exception {
        signIn(bob, NOW);
        pending(UUID.randomUUID());

        assertRefused(send("POST", LINK), 404, "no-pending-sign-up");
        verifyNoInteractions(signUpService);
      }

      @Test
      void for_an_identity_since_deleted_is_404() throws Exception {
        signIn(bob, NOW);
        pending(bob.id());
        when(identities.findById(bob.id())).thenReturn(Optional.empty());

        assertRefused(send("POST", LINK), 404, "no-pending-sign-up");
        verify(signUpService, never()).link(any(), any());
      }

      @Test
      void an_account_another_identity_holds_is_409_and_uses_the_pending_one_up() throws Exception {
        signIn(bob, NOW);
        when(signUpService.link(bob, pending(bob.id()))).thenThrow(new AlreadyLinkedException());

        assertRefused(send("POST", LINK), 409, "already-linked");
        assertThat(stillPending()).isNull();
      }
    }
  }
}
