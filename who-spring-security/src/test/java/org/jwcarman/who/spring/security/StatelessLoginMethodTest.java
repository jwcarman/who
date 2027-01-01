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
package org.jwcarman.who.spring.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.who.core.domain.Identity;
import org.jwcarman.who.core.domain.WhoPrincipal;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StatelessLoginMethodTest {

  /** A method that says only what it must. */
  private static final class Plain implements StatelessLoginMethod {
    @Override
    public void configure(HttpSecurity http) {
      // never mounted: only the defaults are under test
    }

    @Override
    public RequestMatcher carriesCredential() {
      return request -> request.getHeader("X-Token") != null;
    }
  }

  @Nested
  class By_default {

    private final StatelessLoginMethod method = new Plain();

    @Test
    void a_request_that_carries_the_credential_presents_it() {
      MockHttpServletRequest request = new MockHttpServletRequest();
      request.addHeader("X-Token", "t");

      assertThat(method.presentsCredential().matches(request)).isTrue();
    }

    @Test
    void a_request_without_the_credential_does_not_present_it() {
      assertThat(method.presentsCredential().matches(new MockHttpServletRequest())).isFalse();
    }

    @Test
    void there_is_no_challenge() {
      assertThat(method.challenge()).isEmpty();
    }
  }

  @Nested
  class Already_signed_in {

    @AfterEach
    void clear() {
      SecurityContextHolder.clearContext();
    }

    private void authentication(Authentication authentication) {
      SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @Test
    void is_false_with_no_authentication() {
      SecurityContextHolder.clearContext();

      assertThat(StatelessLoginMethod.alreadySignedIn()).isFalse();
    }

    @Test
    void is_false_for_an_anonymous_request() {
      authentication(
          new AnonymousAuthenticationToken(
              "key", "anonymous", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));

      assertThat(StatelessLoginMethod.alreadySignedIn()).isFalse();
    }

    @Test
    void is_true_for_a_signed_in_request() {
      authentication(new WhoAuthenticationToken(new WhoPrincipal(Identity.create(), Set.of())));

      assertThat(StatelessLoginMethod.alreadySignedIn()).isTrue();
    }
  }
}
