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
package org.jwcarman.who.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.who.core.repository.CredentialIdentityRepository;
import org.jwcarman.who.emaillink.EmailCredential;
import org.jwcarman.who.emaillink.EmailCredentialRepository;
import org.jwcarman.who.emaillink.EmailCredentialService;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EmailLinkIdentityEmailsTest {

  private final EmailCredentialRepository credentials = mock(EmailCredentialRepository.class);
  private final CredentialIdentityRepository links = mock(CredentialIdentityRepository.class);
  private final EmailLinkIdentityEmails emails =
      new EmailLinkIdentityEmails(new EmailCredentialService(credentials, links), links);
  private final UUID identityId = UUID.randomUUID();
  private final EmailCredential alice = EmailCredential.create("alice@example.com");

  @Nested
  class Finding_an_identity_by_address {

    @Test
    void finds_the_one_that_holds_it_however_the_address_is_typed() {
      when(credentials.findByAddress("alice@example.com")).thenReturn(Optional.of(alice));
      when(links.findIdentityIdByCredentialId(alice.id())).thenReturn(Optional.of(identityId));

      assertThat(emails.findIdentityId(" Alice@Example.com ")).contains(identityId);
    }

    @Test
    void finds_none_for_an_address_no_one_registered() {
      assertThat(emails.findIdentityId("nobody@example.com")).isEmpty();
    }

    @Test
    void finds_none_for_an_address_whose_credential_no_identity_holds() {
      when(credentials.findByAddress("alice@example.com")).thenReturn(Optional.of(alice));
      when(links.findIdentityIdByCredentialId(alice.id())).thenReturn(Optional.empty());

      assertThat(emails.findIdentityId("alice@example.com")).isEmpty();
    }
  }

  @Nested
  class Listing_an_identitys_addresses {

    @Test
    void lists_each_of_them() {
      when(credentials.findAllByIdentityId(identityId))
          .thenReturn(List.of(alice, EmailCredential.create("alice@work.example")));

      assertThat(emails.addressesOf(identityId))
          .containsExactly("alice@example.com", "alice@work.example");
    }

    @Test
    void lists_none_for_an_identity_without_email_sign_in() {
      assertThat(emails.addressesOf(identityId)).isEmpty();
    }
  }
}
