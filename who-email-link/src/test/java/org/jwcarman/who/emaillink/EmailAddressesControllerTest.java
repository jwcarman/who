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
package org.jwcarman.who.emaillink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.who.core.domain.Identity;
import org.jwcarman.who.core.domain.WhoPrincipal;
import org.jwcarman.who.core.email.WhoEmail;
import org.jwcarman.who.core.event.SignInMethod;
import org.jwcarman.who.core.event.WhoEventPublisher;
import org.jwcarman.who.core.repository.CredentialIdentityRepository;
import org.jwcarman.who.core.repository.IdentityRepository;
import org.jwcarman.who.core.service.LastCredentialGuard;
import org.jwcarman.who.core.service.WhoService;
import org.jwcarman.who.spring.security.WhoAuthenticationToken;
import org.jwcarman.who.spring.security.WhoPaths;
import org.jwcarman.who.spring.security.WhoSessionSecurityContextRepository;
import org.jwcarman.who.spring.security.web.WhoErrorResolver;
import org.jwcarman.who.spring.security.web.WhoExceptionHandoff;
import org.jwcarman.who.test.InMemorySessionRecordRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EmailAddressesControllerTest extends AbstractEmailLinkTest {

  // the same for an id that does not exist and one that is not the caller's
  private static final String NOT_FOUND =
      "{\"type\":\"urn:who:error:email-address-not-found\",\"title\":\"Not Found\",\"status\":404,\"detail\":\"No such email address\",\"code\":\"email-address-not-found\"}";

  private static final Instant NOW = Instant.parse("2026-11-17T10:00:00Z");
  private static final String ADDRESSES = "/who/me/email-addresses";
  private static final Duration RECENT = Duration.ofMinutes(10);

  private static final EmailLinkSettings SETTINGS =
      new EmailLinkSettings(
          "https://app.test/signin",
          Duration.ofMinutes(5),
          Duration.ofSeconds(60),
          6,
          3,
          "an-address-filter-test-secret-of-32+-chars");

  /** A clock a test can move. */
  private static final class MutableClock extends Clock {

    private Instant now = NOW;

    void set(Instant instant) {
      now = instant;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @Autowired private EmailCredentialService credentials;
  @Autowired private EmailAddressRequestRepository requests;
  @Autowired private IdentityRepository identityRepository;
  @Autowired private CredentialIdentityRepository credentialIdentityRepository;
  @Autowired private JdbcClient jdbcClient;
  @Autowired private PlatformTransactionManager transactionManager;

  private final MutableClock clock = new MutableClock();
  private final JsonMapper json = JsonMapper.builder().build();
  private final List<WhoEmail> sent = new ArrayList<>();
  private final List<Locale> sentIn = new ArrayList<>();
  private Executor executor = Runnable::run;
  private WhoSessionSecurityContextRepository sessionRepository;
  private MockMvc mvc;
  private Identity alice;
  private Identity bob;

  @BeforeEach
  void setUp() {
    sessionRepository =
        new WhoSessionSecurityContextRepository(
            new WhoService(identityRepository, credentialIdentityRepository, i -> Set.of()),
            InMemorySessionRecordRepository.whoSessions(clock, WhoEventPublisher.NOOP),
            clock,
            WhoEventPublisher.NOOP,
            _ -> false);
    EmailAddressesController controller =
        new EmailAddressesController(
            new EmailAddressChanges(
                credentials,
                requests,
                TestEmails.delivering(this::deliver),
                SETTINGS,
                "https://app.test/profile",
                clock,
                WhoEventPublisher.NOOP),
            credentials,
            new LastCredentialGuard(
                identityRepository,
                List.of(new EmailSignInCredentialCounter(jdbcClient)),
                transactionManager),
            sessionRepository,
            task -> executor.execute(task),
            json,
            clock,
            RECENT);
    mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setHandlerExceptionResolvers(new WhoErrorResolver(WhoPaths.defaults()))
            .build();
    alice = identityRepository.save(Identity.create());
    bob = identityRepository.save(Identity.create());
  }

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  private void deliver(WhoEmail email) {
    sent.add(email);
    sentIn.add(LocaleContextHolder.getLocale());
  }

  private EmailAddressConfirmationMessage confirmation() {
    assertThat(sent).hasSize(1);
    return (EmailAddressConfirmationMessage) sent.getFirst();
  }

  private List<String> addressesOf(Identity identity) {
    return credentials.findAllFor(identity.id()).stream().map(EmailCredential::address).toList();
  }

  /** Removes what a test outside a transaction committed. */
  private void truncate() {
    jdbcClient
        .sql(
            "TRUNCATE who_email_address_request, who_email_link_token, who_email_credential,"
                + " who_credential_identity, who_identity CASCADE")
        .update();
  }

  private EmailCredential address(Identity identity, String address) {
    return credentials.register(identity, address);
  }

  /** A browser of {@code identity} that signed in at {@code at}, with the address as its factor. */
  private HttpSession browser(Identity identity, UUID credentialId, Instant at) {
    clock.set(at);
    MockHttpServletRequest request = new MockHttpServletRequest();
    SecurityContext context = new SecurityContextImpl();
    context.setAuthentication(
        new WhoAuthenticationToken(
            new WhoPrincipal(identity, Set.of()), credentialId, SignInMethod.EMAIL_LINK));
    sessionRepository.saveContext(context, request, new MockHttpServletResponse());
    clock.set(NOW);
    return request.getSession(false);
  }

  /** Sends a request from {@code session}, authenticated as the session loads. */
  private MockHttpServletResponse send(String method, String uri, HttpSession session)
      throws Exception {
    return send(method, uri, null, session);
  }

  private MockHttpServletResponse send(String method, String uri, String body, HttpSession session)
      throws Exception {
    MockHttpServletRequestBuilder request = request(HttpMethod.valueOf(method), uri);
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    return perform(session == null ? request : as(session, request));
  }

  private MockHttpServletRequestBuilder as(
      HttpSession session, MockHttpServletRequestBuilder request) {
    // loaded on the request itself, as the chain's SecurityContextHolderFilter does
    return request
        .session((MockHttpSession) session)
        .with(
            loading -> {
              SecurityContextHolder.setContext(
                  sessionRepository.loadDeferredContext(loading).get());
              return loading;
            });
  }

  private MockHttpServletResponse perform(MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(request).andReturn().getResponse();
  }

  private void authenticateWithApiKey(Identity identity) {
    SecurityContext apiKey = new SecurityContextImpl();
    apiKey.setAuthentication(
        new WhoAuthenticationToken(
            new WhoPrincipal(identity, Set.of()), UUID.randomUUID(), SignInMethod.API_KEY));
    SecurityContextHolder.setContext(apiKey);
  }

  private List<Map<String, Object>> parse(MockHttpServletResponse response) throws Exception {
    return json.readValue(
        response.getContentAsString(),
        json.getTypeFactory().constructCollectionType(List.class, Map.class));
  }

  @Nested
  class Listing {

    @Test
    void lists_the_callers_addresses_oldest_first() throws Exception {
      EmailCredential first = address(alice, "first@example.com");
      EmailCredential second = address(alice, "second@example.com");
      address(bob, "bob@example.com");
      HttpSession session = browser(alice, first.id(), NOW);

      MockHttpServletResponse response = send("GET", "/who/me/email-addresses", session);

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getContentType()).startsWith("application/json");
      List<Map<String, Object>> body = parse(response);
      assertThat(body)
          .extracting(m -> m.get("id"))
          .containsExactly(first.id().toString(), second.id().toString());
      assertThat(body.getFirst())
          .containsOnlyKeys("id", "address", "createdAt")
          .containsEntry("address", "first@example.com");
      assertThat(Instant.parse((String) body.getFirst().get("createdAt")))
          .isCloseTo(Instant.now(), within(Duration.ofMinutes(1)));
    }

    @Test
    void an_api_key_alone_may_list() throws Exception {
      address(alice, "first@example.com");
      address(bob, "bob@example.com");
      authenticateWithApiKey(alice);

      MockHttpServletResponse response = perform(get("/who/me/email-addresses"));

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(parse(response))
          .extracting(m -> m.get("address"))
          .containsExactly("first@example.com");
    }

    @Test
    void signed_out_is_unauthorized() throws Exception {
      assertThat(send("GET", "/who/me/email-addresses", null).getStatus()).isEqualTo(401);
    }
  }

  @Nested
  class Removing {

    private static final String PATH = "/who/me/email-addresses/";

    @Test
    void removes_an_address() throws Exception {
      EmailCredential laptop = address(alice, "laptop@example.com");
      EmailCredential phone = address(alice, "phone@example.com");
      HttpSession session = browser(alice, laptop.id(), NOW);

      MockHttpServletResponse response = send("DELETE", PATH + phone.id(), session);

      assertThat(response.getStatus()).isEqualTo(204);
      assertThat(credentials.findById(phone.id())).isEmpty();
      assertThat(credentials.findById(laptop.id())).isPresent();
    }

    @Test
    void removing_the_address_the_session_signed_in_with_is_allowed() throws Exception {
      EmailCredential signedInWith = address(alice, "laptop@example.com");
      address(alice, "phone@example.com");
      HttpSession session = browser(alice, signedInWith.id(), NOW);

      MockHttpServletResponse response = send("DELETE", PATH + signedInWith.id(), session);

      assertThat(response.getStatus()).isEqualTo(204);
      assertThat(credentials.findById(signedInWith.id())).isEmpty();
      // who re-resolves the session's credential on every request, so a revoked credential
      // ends the session: the person signs in again with the address that is left
      assertThat(send("GET", "/who/me/email-addresses", session).getStatus()).isEqualTo(401);
    }

    @Test
    void removing_another_address_leaves_the_session_working() throws Exception {
      EmailCredential signedInWith = address(alice, "laptop@example.com");
      EmailCredential other = address(alice, "phone@example.com");
      HttpSession session = browser(alice, signedInWith.id(), NOW);

      assertThat(send("DELETE", PATH + other.id(), session).getStatus()).isEqualTo(204);

      assertThat(send("GET", "/who/me/email-addresses", session).getStatus()).isEqualTo(200);
    }

    @Test
    void another_identitys_id_is_not_found() throws Exception {
      EmailCredential mine = address(alice, "mine@example.com");
      address(alice, "mine-too@example.com");
      EmailCredential theirs = address(bob, "bob@example.com");
      address(bob, "bob-too@example.com");
      HttpSession session = browser(alice, mine.id(), NOW);

      MockHttpServletResponse response = send("DELETE", PATH + theirs.id(), session);

      assertThat(response.getStatus()).isEqualTo(404);
      assertThat(response.getContentAsString()).isEqualTo(NOT_FOUND);
      assertThat(credentials.findById(theirs.id())).isPresent();
    }

    @Test
    void an_unknown_id_is_not_found_just_the_same() throws Exception {
      EmailCredential mine = address(alice, "mine@example.com");
      address(alice, "mine-too@example.com");
      HttpSession session = browser(alice, mine.id(), NOW);

      assertThat(send("DELETE", PATH + UUID.randomUUID(), session).getStatus()).isEqualTo(404);
      MockHttpServletResponse notAnId = send("DELETE", PATH + "nope", session);
      assertThat(notAnId.getStatus()).isEqualTo(404);
      assertThat(notAnId.getContentAsString()).isEqualTo(NOT_FOUND);
    }

    @Test
    void stale_sign_in_must_reauthenticate() throws Exception {
      EmailCredential laptop = address(alice, "laptop@example.com");
      EmailCredential phone = address(alice, "phone@example.com");
      HttpSession session = browser(alice, laptop.id(), NOW.minus(RECENT).minusSeconds(1));

      MockHttpServletResponse response = send("DELETE", PATH + phone.id(), session);

      assertThat(response.getStatus()).isEqualTo(401);
      assertThat(response.getHeader(WhoExceptionHandoff.HEADER))
          .isEqualTo("reauthentication-required");
      assertThat(credentials.findById(phone.id())).isPresent();
    }

    @Test
    void last_credential_is_conflict() throws Exception {
      EmailCredential only = address(alice, "only@example.com");
      HttpSession session = browser(alice, only.id(), NOW);

      MockHttpServletResponse response = send("DELETE", PATH + only.id(), session);

      assertThat(response.getStatus()).isEqualTo(409);
      assertThat(credentials.findById(only.id())).isPresent();
    }

    @Test
    void api_key_beside_cookie_is_forbidden() throws Exception {
      EmailCredential laptop = address(alice, "laptop@example.com");
      EmailCredential phone = address(alice, "phone@example.com");
      MockHttpSession session = (MockHttpSession) browser(alice, laptop.id(), NOW);
      authenticateWithApiKey(alice);

      MockHttpServletResponse response = perform(delete(PATH + phone.id()).session(session));

      assertThat(response.getStatus()).isEqualTo(403);
      assertThat(response.getHeader("Who-Error")).isEqualTo("browser-session-required");
      assertThat(credentials.findById(phone.id())).isPresent();
    }

    @Test
    void signed_out_is_unauthorized() throws Exception {
      assertThat(send("DELETE", PATH + UUID.randomUUID(), null).getStatus()).isEqualTo(401);
    }
  }

  @Nested
  class Answers {

    @Test
    void the_answers_are_the_records_themselves() throws NoSuchMethodException {
      // Spring registers a handler's return type for native images; a void handler hides it
      assertThat(
              EmailAddressesController.class
                  .getMethod("confirm", HttpServletRequest.class)
                  .getReturnType())
          .isEqualTo(AddedEmailAddress.class);
      assertThat(
              EmailAddressesController.class.getMethod("list").getGenericReturnType().getTypeName())
          .isEqualTo("java.util.List<" + EmailAddressView.class.getName() + ">");
    }
  }

  /** Asking for an address; outside a transaction, as who sends no email while one is open. */
  @Nested
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  class Requesting {

    private EmailCredential mine;
    private HttpSession session;

    @BeforeEach
    void signIn() {
      mine = address(alice, "alice@example.com");
      session = browser(alice, mine.id(), NOW);
    }

    @AfterEach
    void clearTables() {
      truncate();
    }

    @Test
    void sends_a_confirmation_to_the_new_address_and_adds_nothing_yet() throws Exception {
      MockHttpServletResponse response =
          send("POST", ADDRESSES, "{\"address\":\"new@example.com\"}", session);

      assertThat(response.getStatus()).isEqualTo(202);
      assertThat(response.getContentAsString()).isEmpty();
      assertThat(confirmation().address()).isEqualTo("new@example.com");
      assertThat(confirmation().change()).isFalse();
      assertThat(addressesOf(alice)).containsExactly("alice@example.com");
    }

    @Test
    void a_taken_address_is_answered_alike_and_sent_nothing() throws Exception {
      address(bob, "bob@example.com");

      MockHttpServletResponse response =
          send("POST", ADDRESSES, "{\"address\":\"bob@example.com\"}", session);

      assertThat(response.getStatus()).isEqualTo(202);
      assertThat(response.getContentAsString()).isEmpty();
      assertThat(sent).isEmpty();
    }

    @Test
    void a_body_without_an_address_is_answered_alike_and_sent_nothing() throws Exception {
      assertThat(send("POST", ADDRESSES, "{}", session).getStatus()).isEqualTo(202);
      assertThat(sent).isEmpty();
    }

    @Test
    void naming_one_of_the_callers_addresses_asks_to_change_it() throws Exception {
      MockHttpServletResponse response =
          send("POST", ADDRESSES, replacing(mine.id().toString()), session);

      assertThat(response.getStatus()).isEqualTo(202);
      assertThat(confirmation().address()).isEqualTo("new@example.com");
      assertThat(confirmation().change()).isTrue();
    }

    @Test
    void replacing_an_address_that_is_not_the_callers_is_not_found() throws Exception {
      EmailCredential theirs = address(bob, "bob@example.com");

      for (String id : List.of(theirs.id().toString(), UUID.randomUUID().toString(), "not-an-id")) {
        MockHttpServletResponse response = send("POST", ADDRESSES, replacing(id), session);

        assertThat(response.getStatus()).as(id).isEqualTo(404);
        assertThat(response.getContentAsString()).as(id).isEqualTo(NOT_FOUND);
      }
      assertThat(sent).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"42", "true", "{}", "[]", "[\"id\"]", "\"\""})
    void replacing_something_that_is_not_an_id_is_not_found(String replaces) throws Exception {
      MockHttpServletResponse response = send("POST", ADDRESSES, replacingJson(replaces), session);

      assertThat(response.getStatus()).isEqualTo(404);
      assertThat(response.getContentAsString()).isEqualTo(NOT_FOUND);
      assertThat(sent).isEmpty();
    }

    @Test
    void replacing_null_asks_to_add_the_address() throws Exception {
      MockHttpServletResponse response = send("POST", ADDRESSES, replacingJson("null"), session);

      assertThat(response.getStatus()).isEqualTo(202);
      assertThat(confirmation().address()).isEqualTo("new@example.com");
      assertThat(confirmation().change()).isFalse();
    }

    @Test
    void answers_before_the_address_is_looked_up_and_keeps_the_requests_language()
        throws Exception {
      List<Runnable> held = new ArrayList<>();
      executor = held::add;
      MockHttpServletRequestBuilder asking =
          as(session, post(ADDRESSES))
              .locale(Locale.GERMAN)
              .contentType(MediaType.APPLICATION_JSON)
              .content("{\"address\":\"new@example.com\"}");

      assertThat(perform(asking).getStatus()).isEqualTo(202);
      assertThat(sent).isEmpty();
      assertThat(held).hasSize(1);

      held.getFirst().run();

      assertThat(confirmation().address()).isEqualTo("new@example.com");
      assertThat(sentIn).containsExactly(Locale.GERMAN);
    }

    @Test
    void stale_sign_in_must_reauthenticate_before_the_body_is_looked_at() throws Exception {
      HttpSession stale = browser(alice, mine.id(), NOW.minus(RECENT).minusSeconds(1));

      for (String body : List.of("{\"address\":\"new@example.com\"}", replacing("not-an-id"))) {
        MockHttpServletResponse response = send("POST", ADDRESSES, body, stale);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader(WhoExceptionHandoff.HEADER))
            .isEqualTo("reauthentication-required");
      }
      assertThat(sent).isEmpty();
    }

    @Test
    void an_api_key_is_forbidden() throws Exception {
      authenticateWithApiKey(alice);

      MockHttpServletResponse response =
          send("POST", ADDRESSES, "{\"address\":\"new@example.com\"}", null);

      assertThat(response.getStatus()).isEqualTo(403);
      assertThat(response.getHeader(WhoExceptionHandoff.HEADER))
          .isEqualTo("browser-session-required");
      assertThat(sent).isEmpty();
    }

    @Test
    void signed_out_is_unauthorized() throws Exception {
      assertThat(send("POST", ADDRESSES, "{\"address\":\"new@example.com\"}", null).getStatus())
          .isEqualTo(401);
      assertThat(sent).isEmpty();
    }

    private String replacing(String id) {
      return replacingJson("\"" + id + "\"");
    }

    private String replacingJson(String replaces) {
      return "{\"address\":\"new@example.com\",\"replaces\":" + replaces + "}";
    }
  }

  /** Confirming an address; outside a transaction, as the requests it confirms are. */
  @Nested
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  class Confirming {

    private static final String PATH = ADDRESSES + "/confirmations";

    private EmailCredential mine;
    private HttpSession session;

    @BeforeEach
    void ask() throws Exception {
      mine = address(alice, "alice@example.com");
      session = browser(alice, mine.id(), NOW);
      send("POST", ADDRESSES, "{\"address\":\"new@example.com\"}", session);
    }

    @AfterEach
    void clearTables() {
      truncate();
    }

    @Test
    void the_links_token_adds_the_address_and_answers_its_id() throws Exception {
      assertConfirmed(send("POST", PATH, tokenBody(), session));
    }

    @Test
    void the_code_adds_the_address_and_answers_its_id() throws Exception {
      assertConfirmed(send("POST", PATH, "{\"code\":\"" + confirmation().code() + "\"}", session));
    }

    private void assertConfirmed(MockHttpServletResponse response) throws Exception {
      assertThat(response.getStatus()).isEqualTo(200);
      EmailCredential added = credentials.findByAddress("new@example.com").orElseThrow();
      assertThat(credentials.isOwnedBy(added.id(), alice.id())).isTrue();
      assertThat(response.getContentAsString())
          .isEqualTo("{\"credentialId\":\"" + added.id() + "\"}");
      assertThat(addressesOf(alice)).containsExactly("alice@example.com", "new@example.com");
    }

    @Test
    void neither_or_both_proofs_confirm_nothing() throws Exception {
      String both = "{\"token\":\"" + token() + "\",\"code\":\"" + confirmation().code() + "\"}";

      assertRefused(send("POST", PATH, "{}", session));
      assertRefused(send("POST", PATH, both, session));

      // refused before either was looked at, so the link still works
      assertThat(send("POST", PATH, tokenBody(), session).getStatus()).isEqualTo(200);
    }

    @Test
    void a_wrong_token_confirms_nothing() throws Exception {
      assertRefused(send("POST", PATH, "{\"token\":\"nope\"}", session));
    }

    @Test
    void another_identitys_token_confirms_nothing() throws Exception {
      EmailCredential theirs = address(bob, "bob@example.com");

      assertRefused(send("POST", PATH, tokenBody(), browser(bob, theirs.id(), NOW)));
    }

    private void assertRefused(MockHttpServletResponse response) {
      assertThat(response.getStatus()).isEqualTo(400);
      assertThat(response.getHeader(WhoExceptionHandoff.HEADER)).isEqualTo("invalid-confirmation");
      assertThat(credentials.findByAddress("new@example.com")).isEmpty();
    }

    @Test
    void an_address_taken_since_is_conflict() throws Exception {
      address(bob, "new@example.com");

      MockHttpServletResponse response = send("POST", PATH, tokenBody(), session);

      assertThat(response.getStatus()).isEqualTo(409);
      assertThat(response.getHeader(WhoExceptionHandoff.HEADER)).isEqualTo("email-address-taken");
      assertThat(addressesOf(alice)).containsExactly("alice@example.com");
    }

    @Test
    void stale_sign_in_must_reauthenticate_and_leaves_the_link_working() throws Exception {
      HttpSession stale = browser(alice, mine.id(), NOW.minus(RECENT).minusSeconds(1));

      MockHttpServletResponse response = send("POST", PATH, tokenBody(), stale);

      assertThat(response.getStatus()).isEqualTo(401);
      assertThat(response.getHeader(WhoExceptionHandoff.HEADER))
          .isEqualTo("reauthentication-required");
      assertThat(send("POST", PATH, tokenBody(), session).getStatus()).isEqualTo(200);
    }

    @Test
    void an_api_key_is_forbidden() throws Exception {
      authenticateWithApiKey(alice);

      MockHttpServletResponse response = send("POST", PATH, tokenBody(), null);

      assertThat(response.getStatus()).isEqualTo(403);
      assertThat(response.getHeader(WhoExceptionHandoff.HEADER))
          .isEqualTo("browser-session-required");
      assertThat(credentials.findByAddress("new@example.com")).isEmpty();
    }

    @Test
    void signed_out_is_unauthorized() throws Exception {
      // the session the request in ask() loaded is still in the context
      SecurityContextHolder.clearContext();

      assertThat(send("POST", PATH, tokenBody(), null).getStatus()).isEqualTo(401);
      assertThat(credentials.findByAddress("new@example.com")).isEmpty();
    }

    private String token() {
      String link = confirmation().link();
      return link.substring(
          link.indexOf(EmailAddressChanges.TOKEN_FRAGMENT)
              + EmailAddressChanges.TOKEN_FRAGMENT.length());
    }

    private String tokenBody() {
      return "{\"token\":\"" + token() + "\"}";
    }
  }
}
