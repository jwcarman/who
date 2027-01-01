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
package org.jwcarman.who.apikey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ApiKeyBodiesTest {

  @Test
  void a_body_that_cannot_be_read_is_a_bad_request() {
    // a client that goes away mid-body: nothing to answer, and nothing for the server's error log
    MockHttpServletRequest aborted =
        new MockHttpServletRequest("POST", "/who/x") {
          @Override
          public ServletInputStream getInputStream() {
            return new ServletInputStream() {
              @Override
              public int read() throws IOException {
                throw new IOException("Connection reset by peer");
              }

              @Override
              public boolean isFinished() {
                return false;
              }

              @Override
              public boolean isReady() {
                return true;
              }

              @Override
              public void setReadListener(ReadListener listener) {
                // blocking reads only
              }
            };
          }
        };

    JsonMapper jsonMapper = new JsonMapper();

    assertThatThrownBy(() -> ApiKeyBodies.read(jsonMapper, aborted))
        .isInstanceOf(InvalidApiKeyRequestException.class)
        .hasMessage("The body could not be read");
  }

  @Nested
  class Reading {

    private final JsonMapper jsonMapper = new JsonMapper();

    /** A request that does not say how long its body is, as a chunked one. */
    private MockHttpServletRequest chunked(String body) {
      MockHttpServletRequest request =
          new MockHttpServletRequest("POST", "/who/x") {
            @Override
            public long getContentLengthLong() {
              return -1;
            }
          };
      request.setContent(body.getBytes(StandardCharsets.UTF_8));
      return request;
    }

    private String bodyOf(int bytes) {
      return "{\"a\":\"" + "x".repeat(bytes - 8) + "\"}";
    }

    @Test
    void a_body_of_unstated_length_is_read_up_to_the_limit() {
      JsonNode body = ApiKeyBodies.read(jsonMapper, chunked(bodyOf(ApiKeyBodies.MAX_BODY_BYTES)));

      assertThat(body.get("a").asString()).hasSize(ApiKeyBodies.MAX_BODY_BYTES - 8);
    }

    @Test
    void a_body_of_unstated_length_over_the_limit_is_too_large() {
      MockHttpServletRequest request = chunked(bodyOf(ApiKeyBodies.MAX_BODY_BYTES + 1));

      assertThatThrownBy(() -> ApiKeyBodies.read(jsonMapper, request))
          .isInstanceOf(InvalidApiKeyRequestException.class)
          .hasMessage("The body is too large");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "[]", "\"name\"", "null"})
    void json_that_is_not_an_object_is_refused(String body) {
      MockHttpServletRequest request = chunked(body);

      assertThatThrownBy(() -> ApiKeyBodies.read(jsonMapper, request))
          .isInstanceOf(InvalidApiKeyRequestException.class)
          .hasMessage("The body must be a JSON object");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"name\":7}", "{\"name\":null}"})
    void a_required_string_that_is_missing_or_not_a_string_is_refused(String json) {
      JsonNode body = jsonMapper.readTree(json);

      assertThatThrownBy(() -> ApiKeyBodies.requiredString(body, "name"))
          .isInstanceOf(InvalidApiKeyRequestException.class)
          .hasMessage("The body needs name as a string");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"scopes\":\"task.read\"}", "{\"scopes\":[\"task.read\",7]}"})
    void scopes_that_are_not_an_array_of_strings_are_refused(String json) {
      JsonNode body = jsonMapper.readTree(json);

      assertThatThrownBy(() -> ApiKeyBodies.scopes(body))
          .isInstanceOf(InvalidApiKeyRequestException.class)
          .hasMessage("The body needs scopes as an array of strings");
    }
  }
}
