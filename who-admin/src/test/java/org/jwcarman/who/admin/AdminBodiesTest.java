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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AdminBodiesTest {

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

    assertThatThrownBy(() -> AdminBodies.readObject(jsonMapper, aborted))
        .isInstanceOf(InvalidAdminRequestException.class)
        .hasMessage("The body could not be read");
  }

  /** A chunked body: it says nothing of its length. */
  private static MockHttpServletRequest chunked(String body) {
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

  private static String bodyOf(int bytes) {
    String empty = "{\"pad\":\"\"}";
    return "{\"pad\":\"" + "x".repeat(bytes - empty.length()) + "\"}";
  }

  @Test
  void a_body_that_hides_its_length_is_still_refused_when_too_large() {
    MockHttpServletRequest request = chunked(bodyOf(AdminBodies.MAX_BODY_BYTES + 1));
    JsonMapper jsonMapper = new JsonMapper();

    assertThatThrownBy(() -> AdminBodies.readObject(jsonMapper, request))
        .isInstanceOf(InvalidAdminRequestException.class)
        .hasMessage("The body is too large");
  }

  @Test
  void a_body_of_the_largest_size_is_read() {
    String body = bodyOf(AdminBodies.MAX_BODY_BYTES);
    MockHttpServletRequest sized = new MockHttpServletRequest("POST", "/who/x");
    sized.setContent(body.getBytes(StandardCharsets.UTF_8));
    JsonMapper jsonMapper = new JsonMapper();

    assertThat(AdminBodies.readObject(jsonMapper, chunked(body)).has("pad")).isTrue();
    assertThat(AdminBodies.readObject(jsonMapper, sized).has("pad")).isTrue();
  }
}
