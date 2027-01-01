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
import static org.mockito.ArgumentMatchers.assertArg;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.who.core.domain.Identity;
import org.jwcarman.who.core.event.SignInFailed;
import org.jwcarman.who.core.event.SignInFailureReason;
import org.jwcarman.who.core.event.SignInSucceeded;
import org.jwcarman.who.core.event.WhoEvent;
import org.jwcarman.who.core.event.WhoEventPublisher;
import org.jwcarman.who.core.repository.CredentialIdentityRepository;
import org.jwcarman.who.core.repository.IdentityRepository;
import org.jwcarman.who.core.service.WhoService;
import org.jwcarman.who.core.service.WhoSessions;
import org.jwcarman.who.federated.FederatedCredential;
import org.jwcarman.who.federated.FederatedCredentialRepository;
import org.jwcarman.who.spring.security.WhoPaths;
import org.jwcarman.who.spring.security.WhoSession;
import org.jwcarman.who.spring.security.WhoSessionSecurityContextRepository;
import org.jwcarman.who.spring.security.web.LastSignInCookie;
import org.jwcarman.who.test.InMemorySessionRecordRepository;
import org.jwcarman.who.test.StubOidcProvider;
import org.jwcarman.who.test.WhoMockMvcBrowser;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.GenericWebApplicationContext;

/**
 * The chain {@link OidcLoginMethod} configures, from the browser to a provider and back: what only
 * the whole round trip shows.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class OidcSignInFlowTest {

  @Configuration
  @EnableWebSecurity
  static class Chain {
    @Bean
    SecurityFilterChain chain(
        HttpSecurity http, OidcLoginMethod method, WhoSessionSecurityContextRepository sessions) {
      method.configure(http);
      http.securityContext(c -> c.securityContextRepository(sessions))
          .authorizeHttpRequests(
              a ->
                  a.requestMatchers(method.publicPaths().toArray(String[]::new))
                      .permitAll()
                      .anyRequest()
                      .authenticated());
      return http.build();
    }
  }

  private final StubOidcProvider provider = StubOidcProvider.start();
  private final HttpClient http =
      HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
  private final GenericWebApplicationContext context = new GenericWebApplicationContext();
  private final FederatedCredentialRepository credentials =
      mock(FederatedCredentialRepository.class);
  private final CredentialIdentityRepository links = mock(CredentialIdentityRepository.class);
  private final IdentityRepository identities = mock(IdentityRepository.class);
  private final OidcSignUpService signUpService = mock(OidcSignUpService.class);
  private final List<WhoEvent> events = new ArrayList<>();
  private final Identity alice = Identity.create();
  private FederatedCredential account;
  private WhoMockMvcBrowser browser;

  @BeforeEach
  void startApplication() {
    account = FederatedCredential.create(provider.issuer(), "alice");
    when(credentials.findByIssuerAndSubject(provider.issuer(), "alice"))
        .thenReturn(Optional.of(account));
    when(links.findIdentityIdByCredentialId(account.id())).thenReturn(Optional.of(alice.id()));
    when(identities.findById(alice.id())).thenReturn(Optional.of(alice));
    Clock clock = Clock.systemUTC();
    WhoService whoService = new WhoService(identities, links, _ -> Set.of());
    WhoSessions whoSessions =
        InMemorySessionRecordRepository.whoSessions(clock, WhoEventPublisher.NOOP);
    WhoSessionSecurityContextRepository sessions =
        new WhoSessionSecurityContextRepository(
            whoService, whoSessions, clock, WhoEventPublisher.NOOP, _ -> false);
    ClientRegistration registration = registration(provider.issuer());
    context.setServletContext(new MockServletContext());
    context.registerBean(WhoSessions.class, () -> whoSessions);
    context.registerBean(WhoSessionSecurityContextRepository.class, () -> sessions);
    context.registerBean(WhoEventPublisher.class, () -> events::add);
    context.registerBean(LastSignInCookie.class, LastSignInCookie::new);
    context.registerBean(
        ClientRegistrationRepository.class,
        () -> new InMemoryClientRegistrationRepository(registration));
    context.registerBean(
        OidcLoginMethod.class,
        () ->
            new OidcLoginMethod(
                WhoPaths.defaults(),
                SignInRegistrations.of(List.of(registration), Map.of()),
                whoService,
                credentials,
                sessions,
                signUpService,
                identities,
                new OidcRedirects("/home", "/signin", "/settings"),
                clock,
                Duration.ofMinutes(10),
                Duration.ofMinutes(10)));
    new AnnotatedBeanDefinitionReader(context).register(Chain.class);
    context.refresh();
    browser =
        new WhoMockMvcBrowser(
            MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build());
  }

  @AfterEach
  void stop() {
    context.close();
    http.close();
    provider.close();
  }

  private static ClientRegistration registration(String issuer) {
    return ClientRegistration.withRegistrationId("acme")
        .clientId("client")
        .clientSecret("secret")
        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
        .redirectUri(CallbackRegistrations.SPRING_DEFAULT)
        .scope("openid")
        .issuerUri(issuer)
        .authorizationUri(issuer + "/authorize")
        .tokenUri(issuer + "/token")
        .jwkSetUri(issuer + "/jwks")
        .userNameAttributeName("sub")
        .build();
  }

  private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
    return browser.performWithoutCsrf(request).andReturn().getResponse();
  }

  /** Goes to the provider as {@code subject} and comes back to the callback it redirects to. */
  private MockHttpServletResponse throughTheProvider(
      MockHttpServletRequestBuilder start, String subject) throws Exception {
    provider.nextUser(subject, Map.of());
    URI authorize = URI.create(send(start).getRedirectedUrl());
    assertThat(authorize.toString()).startsWith(provider.issuer() + "/authorize");
    HttpResponse<Void> answer =
        http.send(
            HttpRequest.newBuilder(authorize).build(), HttpResponse.BodyHandlers.discarding());
    String callback = answer.headers().firstValue("Location").orElseThrow();
    assertThat(callback).startsWith("http://localhost/who/oidc/callback/acme?");
    return send(get(URI.create(callback)));
  }

  private MockHttpServletResponse signIn(String subject) throws Exception {
    return throughTheProvider(get("/who/oidc/authorize/acme"), subject);
  }

  private MockHttpServletResponse link(String subject) throws Exception {
    return throughTheProvider(post("/who/me/accounts/acme").with(csrf()), subject);
  }

  private Object whoSession() {
    return browser.session().getAttribute(WhoSessionSecurityContextRepository.SESSION_ATTRIBUTE);
  }

  @Nested
  class Signing_in {

    @Test
    void signs_the_account_s_identity_in() throws Exception {
      MockHttpServletResponse response = signIn("alice");

      assertThat(response.getRedirectedUrl()).isEqualTo("/home");
      assertThat(response.getCookie(LastSignInCookie.NAME).getValue()).isEqualTo("acme");
      assertThat(whoSession())
          .isInstanceOfSatisfying(
              WhoSession.class,
              who -> {
                assertThat(who.identityId()).isEqualTo(alice.id());
                assertThat(who.credentialId()).isEqualTo(account.id());
              });
      assertThat(events)
          .singleElement()
          .isInstanceOfSatisfying(
              SignInSucceeded.class, e -> assertThat(e.identityId()).isEqualTo(alice.id()));
    }

    @Test
    void changes_the_session_id() throws Exception {
      provider.nextUser("alice", Map.of());
      String before = browser.session().getId();

      signIn("alice");

      assertThat(browser.session().getId()).isNotEqualTo(before);
    }

    @Test
    void keeps_none_of_spring_s_sign_in_in_the_session() throws Exception {
      signIn("alice");

      for (String name : Collections.list(browser.session().getAttributeNames())) {
        assertThat(browser.session().getAttribute(name))
            .as(name)
            .isNotInstanceOfAny(
                OAuth2AuthenticationToken.class, OAuth2User.class, OAuth2AuthorizedClient.class);
      }
      assertThat(browser.session().getAttribute("SPRING_SECURITY_CONTEXT")).isNull();
    }

    @Test
    void with_an_id_token_from_another_issuer_fails() throws Exception {
      provider.nextIssuerClaim("https://accounts.google.com");

      MockHttpServletResponse response = signIn("alice");

      assertThat(response.getRedirectedUrl()).isEqualTo("/signin?error=signin-failed");
      assertThat(whoSession()).isNull();
      assertThat(events)
          .singleElement()
          .isInstanceOfSatisfying(
              SignInFailed.class,
              e -> assertThat(e.reason()).isEqualTo(SignInFailureReason.PROVIDER_ERROR));
    }
  }

  @Nested
  class Confirming {

    @Test
    void an_unknown_account_waits_to_be_confirmed_as_a_sign_up() throws Exception {
      assertThat(signIn("carol").getRedirectedUrl()).isEqualTo("/signin?pending=sign-up");

      MockHttpServletResponse pending = send(get("/who/oidc/pending"));

      assertThat(pending.getStatus()).isEqualTo(200);
      assertThat(pending.getContentAsString())
          .contains("\"provider\":\"acme\"", "\"displayName\":\"carol\"", "\"canSignUp\":true");
    }

    @Test
    void a_link_stays_signed_in_and_waits_to_be_confirmed_as_a_link() throws Exception {
      browser.signedInAs(alice.id(), account.id());
      FederatedCredential carol = FederatedCredential.create(provider.issuer(), "carol");
      when(signUpService.link(any(), any())).thenReturn(carol);

      assertThat(link("carol").getRedirectedUrl()).isEqualTo("/settings?pending=link");
      MockHttpServletResponse confirmed = send(post("/who/oidc/pending/link").with(csrf()));

      assertThat(confirmed.getStatus()).isEqualTo(200);
      assertThat(confirmed.getContentAsString()).contains(carol.id().toString());
      verify(signUpService)
          .link(
              eq(alice),
              assertArg(
                  pending -> {
                    assertThat(pending.subject()).isEqualTo("carol");
                    assertThat(pending.createdFor()).isEqualTo(alice.id());
                  }));
    }
  }
}
