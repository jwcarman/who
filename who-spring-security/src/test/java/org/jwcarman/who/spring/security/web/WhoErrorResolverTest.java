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
package org.jwcarman.who.spring.security.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.who.spring.security.WhoPaths;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.ModelAndView;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class WhoErrorResolverTest {

  private final WhoErrorResolver resolver = new WhoErrorResolver(new WhoPaths("/auth"));
  private final MockHttpServletResponse response = new MockHttpServletResponse();

  @Nested
  class Under_whos_base_path {

    private final MockHttpServletRequest request =
        new MockHttpServletRequest("GET", "/auth/me/sessions");

    @Test
    void answers_a_who_exception_with_its_problem_and_leaves_nothing_to_render() throws Exception {
      ModelAndView answer =
          resolver.resolveException(request, response, null, new SessionNotFoundException());

      assertThat(answer).isNotNull();
      assertThat(answer.isEmpty()).isTrue();
      assertThat(response.getStatus()).isEqualTo(404);
      assertThat(response.getHeader("Who-Error")).isEqualTo("session-not-found");
      assertThat(response.getContentType()).isEqualTo("application/problem+json");
      JsonNode body = JsonMapper.builder().build().readTree(response.getContentAsString());
      assertThat(body.get("code").asString()).isEqualTo("session-not-found");
      assertThat(body.get("detail").asString()).isEqualTo("No such session");
    }

    @Test
    void answers_any_other_exception_as_a_server_error() {
      resolver.resolveException(request, response, null, new IllegalStateException("secret"));

      assertThat(response.getStatus()).isEqualTo(500);
      assertThat(response.getHeader("Who-Error")).isEqualTo("server-error");
    }

    @Test
    void leaves_a_committed_response_alone() {
      response.setStatus(200);
      response.setCommitted(true);

      assertThat(resolver.resolveException(request, response, null, new SessionNotFoundException()))
          .isNull();
      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getHeader("Who-Error")).isNull();
    }

    @Test
    void reports_a_client_that_went_away_as_an_unchecked_io_exception() {
      IOException gone = new IOException("Broken pipe");
      HttpServletResponse broken =
          new HttpServletResponseWrapper(response) {
            @Override
            public ServletOutputStream getOutputStream() throws IOException {
              throw gone;
            }
          };
      SessionNotFoundException exception = new SessionNotFoundException();

      assertThatThrownBy(() -> resolver.resolveException(request, broken, null, exception))
          .isInstanceOf(UncheckedIOException.class)
          .hasCause(gone);
    }
  }

  @Nested
  class Elsewhere {

    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");

    @Test
    void names_a_who_exception_and_leaves_the_answer_to_the_application() throws Exception {
      assertThat(resolver.resolveException(request, response, null, new NotSignedInException()))
          .isNull();

      assertThat(response.getHeader("Who-Error")).isEqualTo("not-signed-in");
      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getContentAsString()).isEmpty();
    }

    @Test
    void says_nothing_of_an_exception_that_is_not_whos() {
      assertThat(
              resolver.resolveException(request, response, null, new IllegalStateException("app")))
          .isNull();

      assertThat(response.getHeaderNames()).isEmpty();
    }

    @Test
    void names_nothing_on_a_committed_response() {
      response.setCommitted(true);

      assertThat(resolver.resolveException(request, response, null, new NotSignedInException()))
          .isNull();
      assertThat(response.getHeader("Who-Error")).isNull();
    }
  }
}
