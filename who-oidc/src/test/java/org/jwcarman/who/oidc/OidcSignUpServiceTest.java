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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.assertArg;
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
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.who.core.domain.Identity;
import org.jwcarman.who.core.domain.WhoPrincipal;
import org.jwcarman.who.core.event.CredentialAdded;
import org.jwcarman.who.core.event.CredentialKind;
import org.jwcarman.who.core.event.IdentityCreated;
import org.jwcarman.who.core.event.SignInFailed;
import org.jwcarman.who.core.event.SignInFailureReason;
import org.jwcarman.who.core.event.SignInMethod;
import org.jwcarman.who.core.event.WhoEvent;
import org.jwcarman.who.core.repository.CredentialIdentityRepository;
import org.jwcarman.who.core.repository.IdentityRepository;
import org.jwcarman.who.core.service.Resolution;
import org.jwcarman.who.core.service.WhoService;
import org.jwcarman.who.core.signup.SignUpDecision;
import org.jwcarman.who.core.signup.SignUpRequest;
import org.jwcarman.who.core.signup.WhoSignUpPolicy;
import org.jwcarman.who.federated.FederatedCredential;
import org.jwcarman.who.federated.FederatedCredentialRepository;
import org.jwcarman.who.federated.FederatedCredentialService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * Sign-ups and links against mocked repositories, which reach what a database hides: a collision
 * with another request for the same account, which two real requests reach only by chance, and the
 * guards that hold where an app's own repositories have no unique keys.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class OidcSignUpServiceTest {

  private static final String ISSUER = "https://idp.example.com";
  private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");

  private final WhoService whoService = mock(WhoService.class);
  private final IdentityRepository identities = mock(IdentityRepository.class);
  private final FederatedCredentialRepository credentials =
      mock(FederatedCredentialRepository.class);
  private final FederatedCredentialService credentialService =
      mock(FederatedCredentialService.class);
  private final CredentialIdentityRepository credentialIdentities =
      mock(CredentialIdentityRepository.class);
  private final Identity identity = Identity.create();
  private final PendingSignUp pending =
      new PendingSignUp(
          "idp",
          ISSUER,
          "alice",
          "alice",
          null,
          Map.of(),
          identity.id(),
          Instant.now().plus(Duration.ofMinutes(10)));

  private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
  private final List<WhoEvent> events = new ArrayList<>();
  private final OidcSignUpService service = service(_ -> SignUpDecision.allow());

  private OidcSignUpService service(WhoSignUpPolicy policy) {
    when(transactions.getTransaction(any())).thenAnswer(_ -> new SimpleTransactionStatus());
    return new OidcSignUpService(
        policy,
        whoService,
        identities,
        credentials,
        credentialService,
        credentialIdentities,
        events::add,
        Clock.fixed(NOW, ZoneOffset.UTC),
        transactions);
  }

  /** The account is new when the link looks, and another link saves it first. */
  private FederatedCredential lostTheRace(UUID winner) {
    FederatedCredential saved = FederatedCredential.create(ISSUER, "alice");
    when(credentials.findByIssuerAndSubject(ISSUER, "alice"))
        .thenReturn(Optional.empty())
        .thenReturn(Optional.of(saved));
    when(credentialService.link(identity, ISSUER, "alice"))
        .thenThrow(new DuplicateKeyException("who_federated_credential_issuer_subject"));
    when(credentialIdentities.findIdentityIdByCredentialId(saved.id()))
        .thenReturn(Optional.of(winner));
    return saved;
  }

  @Test
  void a_link_that_loses_to_another_identity_is_already_linked() {
    lostTheRace(UUID.randomUUID());

    assertThatThrownBy(() -> service.link(identity, pending))
        .isInstanceOf(AlreadyLinkedException.class);
  }

  @Test
  void a_link_that_loses_to_the_same_identity_is_that_link() {
    FederatedCredential saved = lostTheRace(identity.id());

    assertThat(service.link(identity, pending)).isEqualTo(saved);
  }

  @Test
  void a_sign_up_of_an_account_an_inactive_identity_holds_is_refused() {
    UUID inactive = UUID.randomUUID();
    FederatedCredential held = FederatedCredential.create(ISSUER, "alice");
    when(credentials.findByIssuerAndSubject(ISSUER, "alice")).thenReturn(Optional.of(held));
    when(whoService.resolveDetailed(held)).thenReturn(new Resolution.Inactive(inactive));

    assertThatThrownBy(() -> service.signUp(pending)).isInstanceOf(SignUpRefusedException.class);
    verify(identities, never()).save(any());
    verify(credentialIdentities, never()).link(any(), any());
  }

  @Nested
  class Signing_up {

    private final WhoPrincipal principal = new WhoPrincipal(identity, Set.of("read"));

    @BeforeEach
    void repositories_save_what_they_are_given() {
      when(identities.save(any())).thenAnswer(call -> call.getArgument(0));
      when(credentials.save(any())).thenAnswer(call -> call.getArgument(0));
      when(credentials.findByIssuerAndSubject(ISSUER, "alice")).thenReturn(Optional.empty());
      when(whoService.resolve(any())).thenReturn(Optional.of(principal));
    }

    private FederatedCredential stored(Resolution resolution) {
      FederatedCredential stored = FederatedCredential.create(ISSUER, "alice");
      when(credentials.findByIssuerAndSubject(ISSUER, "alice")).thenReturn(Optional.of(stored));
      when(whoService.resolveDetailed(stored)).thenReturn(resolution);
      return stored;
    }

    @Test
    void a_new_account_gets_an_identity_set_up_by_the_policy_and_is_announced() {
      AtomicReference<Identity> setUp = new AtomicReference<>();
      OidcSignUpService open = service(_ -> SignUpDecision.allow(setUp::set));

      OidcSignUpService.SignedUp signedUp = open.signUp(pending);

      UUID created = setUp.get().id();
      assertThat(signedUp.principal()).isEqualTo(principal);
      verify(credentials)
          .save(
              assertArg(
                  saved -> {
                    assertThat(saved.id()).isEqualTo(signedUp.credentialId());
                    assertThat(saved.issuer()).isEqualTo(ISSUER);
                    assertThat(saved.subject()).isEqualTo("alice");
                  }));
      verify(identities).save(setUp.get());
      verify(credentialIdentities).link(signedUp.credentialId(), created);
      assertThat(events)
          .containsExactly(
              new IdentityCreated(NOW, created),
              new CredentialAdded(
                  NOW, created, signedUp.credentialId(), CredentialKind.FEDERATED, ISSUER));
    }

    @Test
    void happens_in_a_transaction_of_its_own() {
      service.signUp(pending);

      verify(transactions)
          .getTransaction(
              assertArg(
                  definition ->
                      assertThat(definition.getPropagationBehavior())
                          .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW)));
      verify(transactions).commit(any());
    }

    @Test
    void the_policy_decides_on_what_the_provider_said() {
      AtomicReference<SignUpRequest> asked = new AtomicReference<>();
      OidcSignUpService asking =
          service(
              request -> {
                asked.set(request);
                return SignUpDecision.allow();
              });
      PendingSignUp vouchedFor =
          new PendingSignUp(
              "idp",
              ISSUER,
              "alice",
              "Alice",
              "alice@example.com",
              Map.of("hd", "example.com"),
              null,
              NOW.plusSeconds(60));

      asking.signUp(vouchedFor);

      assertThat(asked.get())
          .isEqualTo(
              new SignUpRequest(
                  SignInMethod.OIDC,
                  "idp",
                  ISSUER,
                  "alice",
                  Optional.of("alice@example.com"),
                  Map.of("hd", "example.com")));
    }

    @Test
    void a_refusal_creates_nothing_and_is_a_failed_sign_in() {
      OidcSignUpService closed = service(_ -> SignUpDecision.refuse());

      assertThatThrownBy(() -> closed.signUp(pending)).isInstanceOf(SignUpRefusedException.class);

      assertThat(events)
          .containsExactly(
              new SignInFailed(
                  NOW, SignInMethod.OIDC, SignInFailureReason.SIGN_UP_REFUSED, null, null, null));
      verifyNoInteractions(identities, credentials, credentialIdentities, transactions);
    }

    @Test
    void a_stored_account_no_identity_holds_is_reused() {
      FederatedCredential orphan = stored(new Resolution.NotLinked());

      OidcSignUpService.SignedUp signedUp = service.signUp(pending);

      assertThat(signedUp).isEqualTo(new OidcSignUpService.SignedUp(principal, orphan.id()));
      verify(credentials, never()).save(any());
      verify(identities)
          .save(assertArg(created -> verify(credentialIdentities).link(orphan.id(), created.id())));
    }

    @Test
    void an_account_already_signed_up_signs_in_to_its_identity_and_creates_nothing() {
      FederatedCredential held = stored(new Resolution.Resolved(principal));

      OidcSignUpService.SignedUp signedUp = service.signUp(pending);

      assertThat(signedUp).isEqualTo(new OidcSignUpService.SignedUp(principal, held.id()));
      verify(credentials, never()).save(any());
      verify(identities, never()).save(any());
      assertThat(events).isEmpty();
    }

    @Test
    void a_setup_that_fails_rolls_the_sign_up_back_and_announces_nothing() {
      IllegalStateException failure = new IllegalStateException("setup failed");
      OidcSignUpService failing =
          service(
              _ ->
                  SignUpDecision.allow(
                      _ -> {
                        throw failure;
                      }));

      assertThat(catchThrowable(() -> failing.signUp(pending))).isSameAs(failure);

      verify(transactions).rollback(any());
      verify(transactions, never()).commit(any());
      assertThat(events).isEmpty();
    }

    @Test
    void an_identity_that_cannot_sign_in_once_created_is_refused_and_rolled_back() {
      when(whoService.resolve(any())).thenReturn(Optional.empty());

      assertThatThrownBy(() -> service.signUp(pending)).isInstanceOf(SignUpRefusedException.class);

      verify(transactions).rollback(any());
      verify(transactions, never()).commit(any());
    }
  }

  @Nested
  class Losing_a_sign_up_race {

    private final FederatedCredential winner = FederatedCredential.create(ISSUER, "alice");

    /** The account is new when the sign-up looks, and another sign-up saves it first. */
    @BeforeEach
    void another_sign_up_commits_first() {
      when(credentials.findByIssuerAndSubject(ISSUER, "alice"))
          .thenReturn(Optional.empty())
          .thenReturn(Optional.of(winner));
      when(credentials.save(any()))
          .thenThrow(new DuplicateKeyException("who_federated_credential_issuer_subject"));
    }

    @Test
    void signs_in_to_the_winner_s_identity_and_creates_none() {
      WhoPrincipal principal = new WhoPrincipal(identity, Set.of());
      when(whoService.resolve(winner)).thenReturn(Optional.of(principal));

      assertThat(service.signUp(pending))
          .isEqualTo(new OidcSignUpService.SignedUp(principal, winner.id()));

      verify(identities, never()).save(any());
      assertThat(events).isEmpty();
    }

    @Test
    void to_an_identity_that_cannot_sign_in_is_refused() {
      when(whoService.resolve(winner)).thenReturn(Optional.empty());

      assertThatThrownBy(() -> service.signUp(pending)).isInstanceOf(SignUpRefusedException.class);
      verify(identities, never()).save(any());
    }
  }

  @Nested
  class Linking {

    private final FederatedCredential account = FederatedCredential.create(ISSUER, "alice");

    @Test
    void a_new_account_is_saved_for_the_identity() {
      when(credentials.findByIssuerAndSubject(ISSUER, "alice")).thenReturn(Optional.empty());
      when(credentialService.link(identity, ISSUER, "alice")).thenReturn(account);

      assertThat(service.link(identity, pending)).isSameAs(account);
      verify(transactions).commit(any());
    }

    @Test
    void a_stored_account_no_identity_holds_is_reused() {
      when(credentials.findByIssuerAndSubject(ISSUER, "alice")).thenReturn(Optional.of(account));
      when(credentialIdentities.findIdentityIdByCredentialId(account.id()))
          .thenReturn(Optional.empty());
      when(credentialService.linkExisting(identity, account)).thenReturn(account);

      assertThat(service.link(identity, pending)).isSameAs(account);

      verify(credentialService).linkExisting(identity, account);
      verify(credentialService, never()).link(any(), any(), any());
    }

    @Test
    void an_account_the_identity_already_has_is_that_account() {
      when(credentials.findByIssuerAndSubject(ISSUER, "alice")).thenReturn(Optional.of(account));
      when(credentialIdentities.findIdentityIdByCredentialId(account.id()))
          .thenReturn(Optional.of(identity.id()));

      assertThat(service.link(identity, pending)).isSameAs(account);
      verifyNoInteractions(credentialService);
    }
  }
}
