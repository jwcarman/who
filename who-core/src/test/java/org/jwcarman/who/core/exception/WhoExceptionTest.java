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
package org.jwcarman.who.core.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WhoExceptionTest {

  @Test
  void messageIsFormattedFromPatternAndArgs() {
    WhoException ex = new WhoException("Hello, %s! You are number %d.", "world", 1);
    assertThat(ex.getMessage()).isEqualTo("Hello, world! You are number 1.");
  }

  @Test
  void lastCredentialIsNamedToTheWebLayerByItsPublicCode() {
    LastCredentialException ex = new LastCredentialException();

    assertThat(ex.errorCode()).isEqualTo("last-credential");
    assertThat(ex).hasMessage("the identity's last sign-in credential cannot be removed");
  }
}
