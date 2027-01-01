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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class OidcSignInCredentialCounterTest {

  @Nested
  class Without_registrations {

    @Test
    void counts_no_account_and_asks_the_database_nothing() {
      JdbcClient jdbcClient = mock(JdbcClient.class);
      OidcSignInCredentialCounter counter =
          new OidcSignInCredentialCounter(jdbcClient, SignInRegistrations.of(List.of(), Map.of()));

      assertThat(counter.kind()).isEqualTo("account");
      assertThat(counter.count(UUID.randomUUID())).isZero();
      verifyNoInteractions(jdbcClient);
    }
  }

  @Nested
  class With_registrations {

    private static ClientRegistration registration(String id) {
      return ClientRegistration.withRegistrationId(id)
          .clientId("client")
          .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
          .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
          .scope("openid")
          .issuerUri("https://" + id + ".example.com")
          .authorizationUri("https://" + id + ".example.com/authorize")
          .tokenUri("https://" + id + ".example.com/token")
          .jwkSetUri("https://" + id + ".example.com/jwks")
          .userNameAttributeName("sub")
          .build();
    }

    @Test
    void counts_the_identity_s_accounts_at_the_issuers_who_signs_in_with() throws SQLException {
      DataSource dataSource = mock(DataSource.class);
      Connection connection = mock(Connection.class);
      PreparedStatement statement = mock(PreparedStatement.class);
      ResultSet row = mock(ResultSet.class);
      ResultSetMetaData columns = mock(ResultSetMetaData.class);
      when(dataSource.getConnection()).thenReturn(connection);
      when(connection.prepareStatement(anyString())).thenReturn(statement);
      when(statement.executeQuery()).thenReturn(row);
      when(row.getMetaData()).thenReturn(columns);
      when(columns.getColumnCount()).thenReturn(1);
      when(row.next()).thenReturn(true, false);
      when(row.getLong(1)).thenReturn(3L);
      UUID identityId = UUID.randomUUID();
      OidcSignInCredentialCounter counter =
          new OidcSignInCredentialCounter(
              JdbcClient.create(dataSource),
              SignInRegistrations.of(
                  List.of(registration("okta"), registration("keycloak")), Map.of()));

      assertThat(counter.count(identityId)).isEqualTo(3);

      ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
      verify(connection).prepareStatement(sql.capture());
      assertThat(sql.getValue()).contains("ci.identity_id = ? AND c.issuer IN (?, ?)");
      verify(statement).setObject(1, identityId);
      verify(statement).setString(2, "https://okta.example.com");
      verify(statement).setString(3, "https://keycloak.example.com");
    }
  }
}
