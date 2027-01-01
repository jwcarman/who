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
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
import org.jwcarman.who.core.domain.WhoPrincipal;
import org.jwcarman.who.core.event.SignInFailed;
import org.jwcarman.who.core.event.SignInFailureReason;
import org.jwcarman.who.core.event.SignInMethod;
import org.jwcarman.who.core.event.SignInSucceeded;
import org.jwcarman.who.core.event.WhoEvent;
import org.jwcarman.who.core.service.Resolution;
import org.jwcarman.who.core.service.WhoService;
import org.jwcarman.who.federated.FederatedCredential;
import org.jwcarman.who.federated.FederatedCredentialRepository;
import org.jwcarman.who.spring.security.WhoAuthenticationToken;
import org.jwcarman.who.spring.security.WhoSession;
import org.jwcarman.who.spring.security.WhoSessionSecurityContextRepository;
import org.jwcarman.who.spring.security.web.LastSignInCookie;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.authority.FactorGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;

/**
 * What each provider answer does: signs in, starts a pending sign-up or link, or fails, including
 * the failures a running app reaches only through a misconfiguration or a repository other than
 * who's.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class OidcSignInHandlerTest {

  private static final String ISSUER = "https://idp.example.com";
  private static final Instant NOW = Instant.parse("2026-11-15T12:00:00Z");
  private static final Duration WINDOW = Duration.ofMinutes(10);

  private final WhoService whoService = mock(WhoService.class);
  private final FederatedCredentialRepository credentials =
      mock(FederatedCredentialRepository.class);
  private final WhoSessionSecurityContextRepository sessions =
      mock(WhoSessionSecurityContextRepository.class);
  private final SessionAuthenticationStrategy strategy = mock(SessionAuthenticationStrategy.class);
  private final List<WhoEvent> events = new ArrayList<>();
  private final MockHttpServletRequest request = new MockHttpServletRequest();
  private final MockHttpServletResponse response = new MockHttpServletResponse();

  private OidcSignInHandler handler;

  private static ClientRegistration oidc() {
    return ClientRegistration.withRegistrationId("idp")
        .clientId("client")
        .clientSecret("secret")
        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
        .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
        .scope("openid")
        .authorizationUri(ISSUER + "/authorize")
        .tokenUri(ISSUER + "/token")
        .jwkSetUri(ISSUER + "/jwks")
        .issuerUri(ISSUER)
        .userNameAttributeName("sub")
        .build();
  }

  /** A plain OAuth 2 provider whose who setting names an attribute Spring does not require. */
  private static ClientRegistration plain() {
    return ClientRegistration.withRegistrationId("plain")
        .clientId("client")
        .clientSecret("secret")
        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
        .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
        .scope("read:user")
        .authorizationUri("https://plain.example.com/authorize")
        .tokenUri("https://plain.example.com/token")
        .userInfoUri("https://plain.example.com/user")
        .userNameAttributeName("id")
        .build();
  }

  @BeforeEach
  void setUp() {
    handler = handler(null);
  }

  private OidcSignInHandler handler(LastSignInCookie cookie) {
    SignInRegistrations registrations =
        SignInRegistrations.of(
            List.of(oidc(), plain()),
            Map.of("plain", new ProviderSettings(true, "https://plain.example.com", "uid", null)));
    return new OidcSignInHandler(
        registrations,
        whoService,
        credentials,
        sessions,
        strategy,
        new PendingSignUps(),
        new OidcRedirects("/home", "/signin", "/settings"),
        events::add,
        cookie,
        Clock.fixed(NOW, ZoneOffset.UTC),
        WINDOW,
        WINDOW);
  }

  private static OAuth2User oidcUser(String subject) {
    OidcIdToken idToken =
        OidcIdToken.withTokenValue("token")
            .issuer(ISSUER)
            .subject(subject)
            .issuedAt(NOW)
            .expiresAt(NOW.plusSeconds(60))
            .build();
    return new DefaultOidcUser(AuthorityUtils.NO_AUTHORITIES, idToken);
  }

  private SignInFailed onlyFailure() {
    assertThat(events).singleElement().isInstanceOf(SignInFailed.class);
    return (SignInFailed) events.getFirst();
  }

  /** A credential for {@code subject} whose link names an identity that no longer exists. */
  private UUID danglingCredential(String subject, UUID identityId) {
    FederatedCredential credential = FederatedCredential.create(ISSUER, subject);
    when(credentials.findByIssuerAndSubject(ISSUER, subject)).thenReturn(Optional.of(credential));
    when(whoService.resolveDetailed(any())).thenReturn(new Resolution.NoIdentity(identityId));
    return credential.id();
  }

  @Test
  void a_registration_who_does_not_sign_in_with_fails_as_a_provider_error() throws Exception {
    OAuth2AuthenticationToken token =
        new OAuth2AuthenticationToken(oidcUser("alice"), AuthorityUtils.NO_AUTHORITIES, "unknown");

    handler.onAuthenticationSuccess(request, response, token);

    assertThat(response.getRedirectedUrl()).isEqualTo("/signin?error=signin-failed");
    assertThat(onlyFailure().reason()).isEqualTo(SignInFailureReason.PROVIDER_ERROR);
  }

  @Test
  void an_account_without_the_subject_attribute_fails_as_missing_claims() throws Exception {
    OAuth2User user =
        new DefaultOAuth2User(AuthorityUtils.NO_AUTHORITIES, Map.of("id", 7, "login", "al"), "id");
    OAuth2AuthenticationToken token =
        new OAuth2AuthenticationToken(user, AuthorityUtils.NO_AUTHORITIES, "plain");

    handler.onAuthenticationSuccess(request, response, token);

    assertThat(response.getRedirectedUrl()).isEqualTo("/signin?error=signin-failed");
    SignInFailed failed = onlyFailure();
    assertThat(failed.reason()).isEqualTo(SignInFailureReason.MISSING_CLAIMS);
    assertThat(failed.identityId()).isNull();
    assertThat(failed.credentialId()).isNull();
  }

  @Test
  void a_sign_in_whose_identity_is_gone_fails_as_an_unknown_credential() throws Exception {
    UUID gone = UUID.randomUUID();
    UUID credentialId = danglingCredential("alice", gone);
    OAuth2AuthenticationToken token =
        new OAuth2AuthenticationToken(oidcUser("alice"), AuthorityUtils.NO_AUTHORITIES, "idp");

    handler.onAuthenticationSuccess(request, response, token);

    assertThat(response.getRedirectedUrl()).isEqualTo("/signin?error=signin-failed");
    SignInFailed failed = onlyFailure();
    assertThat(failed.reason()).isEqualTo(SignInFailureReason.UNKNOWN_CREDENTIAL);
    assertThat(failed.identityId()).isEqualTo(gone);
    assertThat(failed.credentialId()).isEqualTo(credentialId);
  }

  @Test
  void a_link_to_an_account_whose_identity_is_gone_is_already_linked() throws Exception {
    UUID me = UUID.randomUUID();
    danglingCredential("alice", UUID.randomUUID());
    when(sessions.currentSession(request))
        .thenReturn(Optional.of(new WhoSession(me, UUID.randomUUID(), NOW)));
    OAuth2AuthenticationToken token =
        new LinkingAuthenticationToken(
            oidcUser("alice"), AuthorityUtils.NO_AUTHORITIES, "idp", new LinkIntent(me, NOW));

    handler.onAuthenticationSuccess(request, response, token);

    assertThat(response.getRedirectedUrl()).isEqualTo("/settings?error=already-linked");
    assertThat(events).isEmpty();
  }

  @Test
  void a_provider_sign_in_is_stamped_with_its_time() throws Exception {
    FederatedCredential credential = FederatedCredential.create(ISSUER, "alice");
    when(credentials.findByIssuerAndSubject(ISSUER, "alice")).thenReturn(Optional.of(credential));
    when(whoService.resolveDetailed(any()))
        .thenReturn(new Resolution.Resolved(new WhoPrincipal(Identity.create(), Set.of())));
    OAuth2AuthenticationToken token =
        new OAuth2AuthenticationToken(oidcUser("alice"), AuthorityUtils.NO_AUTHORITIES, "idp");

    handler.onAuthenticationSuccess(request, response, token);

    ArgumentCaptor<SecurityContext> saved = ArgumentCaptor.forClass(SecurityContext.class);
    verify(sessions).saveContext(saved.capture(), any(), any());
    WhoAuthenticationToken who = (WhoAuthenticationToken) saved.getValue().getAuthentication();
    assertThat(who.signInFactor())
        .hasValueSatisfying(
            factor -> {
              assertThat(factor.getAuthority())
                  .isEqualTo(FactorGrantedAuthority.AUTHORIZATION_CODE_AUTHORITY);
              assertThat(factor.getIssuedAt()).isEqualTo(NOW);
            });
  }

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  private final Identity alice = Identity.create();
  private final Identity bob = Identity.create();

  private static OAuth2AuthenticationToken signIn() {
    return new OAuth2AuthenticationToken(oidcUser("alice"), AuthorityUtils.NO_AUTHORITIES, "idp");
  }

  private static OAuth2AuthenticationToken link(Identity identity, Instant startedAt) {
    return new LinkingAuthenticationToken(
        oidcUser("alice"),
        AuthorityUtils.NO_AUTHORITIES,
        "idp",
        new LinkIntent(identity.id(), startedAt));
  }

  private UUID storedAccount(Resolution resolution) {
    FederatedCredential credential = FederatedCredential.create(ISSUER, "alice");
    when(credentials.findByIssuerAndSubject(ISSUER, "alice")).thenReturn(Optional.of(credential));
    when(whoService.resolveDetailed(credential)).thenReturn(resolution);
    return credential.id();
  }

  private static Resolution heldBy(Identity identity) {
    return new Resolution.Resolved(new WhoPrincipal(identity, Set.of()));
  }

  private void signedInAs(Identity identity) {
    when(sessions.currentSession(request))
        .thenReturn(Optional.of(new WhoSession(identity.id(), UUID.randomUUID(), NOW)));
  }

  /** Something left pending by an earlier answer. */
  private void earlierPending() {
    request
        .getSession(true)
        .setAttribute(
            PendingSignUps.ATTRIBUTE,
            new PendingSignUp(
                "idp", ISSUER, "earlier", "earlier", null, Map.of(), null, NOW.plusSeconds(60)));
  }

  private Object pending() {
    return request.getSession(true).getAttribute(PendingSignUps.ATTRIBUTE);
  }

  private void assertSignsNoOneIn() {
    verify(sessions, never()).saveContext(any(), any(), any());
    verify(strategy, never()).onAuthentication(any(), any(), any());
  }

  @Nested
  class Signing_in {

    @Test
    void goes_to_the_success_url_and_publishes_it() throws Exception {
      UUID credentialId = storedAccount(heldBy(alice));
      earlierPending();

      handler.onAuthenticationSuccess(request, response, signIn());

      assertThat(response.getRedirectedUrl()).isEqualTo("/home");
      assertThat(events)
          .containsExactly(new SignInSucceeded(NOW, SignInMethod.OIDC, alice.id(), credentialId));
      assertThat(pending()).isNull();
    }

    @Test
    void protects_the_session_before_signing_it_in() throws Exception {
      storedAccount(heldBy(alice));

      handler.onAuthenticationSuccess(request, response, signIn());

      InOrder order = inOrder(strategy, sessions);
      order.verify(strategy).onAuthentication(any(), same(request), same(response));
      order.verify(sessions).saveContext(any(), same(request), same(response));
    }

    @Test
    void again_as_the_identity_already_signed_in_is_a_new_sign_in() throws Exception {
      storedAccount(heldBy(alice));
      signedInAs(alice);

      handler.onAuthenticationSuccess(request, response, signIn());

      assertThat(response.getRedirectedUrl()).isEqualTo("/home");
      verify(sessions).saveContext(any(), any(), any());
      assertThat(events).singleElement().isInstanceOf(SignInSucceeded.class);
    }

    @Test
    void remembers_the_provider_in_the_last_sign_in_cookie() throws Exception {
      storedAccount(heldBy(alice));

      handler(new LastSignInCookie()).onAuthenticationSuccess(request, response, signIn());

      assertThat(response.getCookie(LastSignInCookie.NAME).getValue()).isEqualTo("idp");
    }

    @Test
    void with_the_cookie_turned_off_sets_none() throws Exception {
      storedAccount(heldBy(alice));

      handler.onAuthenticationSuccess(request, response, signIn());

      assertThat(response.getCookies()).isEmpty();
    }

    @Test
    void leaves_spring_s_token_out_of_the_security_context() throws Exception {
      storedAccount(heldBy(alice));
      SecurityContextHolder.getContext().setAuthentication(signIn());

      handler.onAuthenticationSuccess(request, response, signIn());

      assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void with_an_account_another_identity_holds_keeps_who_is_signed_in() throws Exception {
      storedAccount(heldBy(alice));
      signedInAs(bob);
      earlierPending();

      handler.onAuthenticationSuccess(request, response, signIn());

      assertThat(response.getRedirectedUrl()).isEqualTo("/signin?error=already-linked");
      assertThat(pending()).isNull();
      assertThat(events).isEmpty();
      assertSignsNoOneIn();
    }

    @Test
    void with_an_inactive_identity_s_account_fails_naming_it() throws Exception {
      UUID credentialId = storedAccount(new Resolution.Inactive(alice.id()));

      handler.onAuthenticationSuccess(request, response, signIn());

      assertThat(response.getRedirectedUrl()).isEqualTo("/signin?error=signin-failed");
      assertThat(events)
          .containsExactly(
              new SignInFailed(
                  NOW,
                  SignInMethod.OIDC,
                  SignInFailureReason.INACTIVE_IDENTITY,
                  null,
                  alice.id(),
                  credentialId));
      assertSignsNoOneIn();
    }
  }

  @Nested
  class An_unknown_account {

    private PendingSignUp expected(UUID createdFor) {
      return new PendingSignUp(
          "idp",
          ISSUER,
          "alice",
          "alice",
          null,
          Map.of("sub", "alice", "iss", ISSUER),
          createdFor,
          NOW.plus(WINDOW));
    }

    @Test
    void signed_out_is_a_pending_sign_up() throws Exception {
      when(credentials.findByIssuerAndSubject(ISSUER, "alice")).thenReturn(Optional.empty());

      handler.onAuthenticationSuccess(request, response, signIn());

      assertThat(response.getRedirectedUrl()).isEqualTo("/signin?pending=sign-up");
      assertThat(pending()).isEqualTo(expected(null));
      assertThat(events).isEmpty();
      assertSignsNoOneIn();
    }

    @Test
    void stored_but_held_by_no_identity_is_a_pending_sign_up_too() throws Exception {
      storedAccount(new Resolution.NotLinked());

      handler.onAuthenticationSuccess(request, response, signIn());

      assertThat(response.getRedirectedUrl()).isEqualTo("/signin?pending=sign-up");
      assertThat(pending()).isEqualTo(expected(null));
      assertSignsNoOneIn();
    }

    @Test
    void in_a_plain_sign_in_by_someone_signed_in_leaves_nothing_pending() throws Exception {
      signedInAs(bob);
      earlierPending();

      handler.onAuthenticationSuccess(request, response, signIn());

      assertThat(response.getRedirectedUrl()).isEqualTo("/signin?error=signed-in");
      assertThat(pending()).isNull();
      assertSignsNoOneIn();
    }

    @Test
    void in_a_link_is_pending_for_the_identity_that_asked() throws Exception {
      signedInAs(bob);

      handler.onAuthenticationSuccess(request, response, link(bob, NOW));

      assertThat(response.getRedirectedUrl()).isEqualTo("/settings?pending=link");
      assertThat(pending()).isEqualTo(expected(bob.id()));
      assertSignsNoOneIn();
    }
  }

  @Nested
  class Linking {

    @Test
    void an_account_already_yours_changes_nothing() throws Exception {
      storedAccount(heldBy(bob));
      signedInAs(bob);
      earlierPending();

      handler.onAuthenticationSuccess(request, response, link(bob, NOW));

      assertThat(response.getRedirectedUrl()).isEqualTo("/settings");
      assertThat(pending()).isNull();
      assertThat(events).isEmpty();
      assertSignsNoOneIn();
    }

    @Test
    void an_account_another_identity_holds_is_already_linked() throws Exception {
      storedAccount(heldBy(alice));
      signedInAs(bob);

      handler.onAuthenticationSuccess(request, response, link(bob, NOW));

      assertThat(response.getRedirectedUrl()).isEqualTo("/settings?error=already-linked");
      assertSignsNoOneIn();
    }

    @Test
    void an_account_an_inactive_identity_holds_is_already_linked() throws Exception {
      storedAccount(new Resolution.Inactive(alice.id()));
      signedInAs(bob);

      handler.onAuthenticationSuccess(request, response, link(bob, NOW));

      assertThat(response.getRedirectedUrl()).isEqualTo("/settings?error=already-linked");
      assertThat(events).isEmpty();
      assertSignsNoOneIn();
    }

    @Test
    void finishes_up_to_the_end_of_its_window() throws Exception {
      signedInAs(bob);

      handler.onAuthenticationSuccess(request, response, link(bob, NOW.minus(WINDOW)));

      assertThat(response.getRedirectedUrl()).isEqualTo("/settings?pending=link");
    }

    @Test
    void after_its_window_is_refused() throws Exception {
      signedInAs(bob);

      handler.onAuthenticationSuccess(
          request, response, link(bob, NOW.minus(WINDOW).minusSeconds(1)));

      assertRefusedFor(bob);
    }

    @Test
    void once_signed_out_is_refused() throws Exception {
      handler.onAuthenticationSuccess(request, response, link(bob, NOW));

      assertRefusedFor(bob);
    }

    @Test
    void once_someone_else_signed_in_is_refused() throws Exception {
      signedInAs(alice);

      handler.onAuthenticationSuccess(request, response, link(bob, NOW));

      assertRefusedFor(bob);
    }

    private void assertRefusedFor(Identity identity) {
      assertThat(response.getRedirectedUrl()).isEqualTo("/signin?error=signin-failed");
      assertThat(events)
          .containsExactly(
              new SignInFailed(
                  NOW,
                  SignInMethod.OIDC,
                  SignInFailureReason.LINK_REFUSED,
                  null,
                  identity.id(),
                  null));
      assertThat(pending()).isNull();
      assertSignsNoOneIn();
    }
  }

  @Nested
  class A_failure_at_the_provider {

    @Test
    void is_a_failed_sign_in_that_leaves_no_one_in_the_security_context() throws Exception {
      SecurityContextHolder.getContext()
          .setAuthentication(new TestingAuthenticationToken("someone", "password"));

      handler.onAuthenticationFailure(
          request, response, new OAuth2AuthenticationException("access_denied"));

      assertThat(response.getRedirectedUrl()).isEqualTo("/signin?error=signin-failed");
      assertThat(events)
          .containsExactly(
              new SignInFailed(
                  NOW, SignInMethod.OIDC, SignInFailureReason.PROVIDER_ERROR, null, null, null));
      assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
      assertSignsNoOneIn();
    }
  }
}
