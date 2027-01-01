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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LastAdminGuardTest {

  /** Stops the transaction before any SQL: only the definition it was asked for matters here. */
  private static final class Asked extends RuntimeException {
    private static final long serialVersionUID = 1L;
  }

  @Nested
  class Isolation {

    @Test
    void counts_and_changes_at_read_committed_whatever_the_database_default() {
      PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
      List<TransactionDefinition> asked = new ArrayList<>();
      when(manager.getTransaction(any()))
          .thenAnswer(
              call -> {
                asked.add(call.getArgument(0));
                throw new Asked();
              });
      LastAdminGuard stopped = new LastAdminGuard(mock(JdbcClient.class), manager, true);
      UUID identityId = UUID.randomUUID();

      assertThatThrownBy(() -> stopped.deactivate(identityId, () -> true))
          .isInstanceOf(Asked.class);

      assertThat(asked)
          .singleElement()
          .extracting(TransactionDefinition::getIsolationLevel)
          .isEqualTo(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
  }

  private final InMemoryHolders holders = new InMemoryHolders();
  private final LastAdminGuard guard = holders.guard();
  private final UUID alice = UUID.randomUUID();
  private final UUID bob = UUID.randomUUID();
  private final UUID admin = UUID.randomUUID();
  private final UUID owner = UUID.randomUUID();

  private void assertRefused(ThrowingCallable change) {
    assertThatThrownBy(change)
        .isInstanceOf(LastAdminException.class)
        .hasMessage("The change would leave no one who may manage identities");
    assertThat(holders.steps()).startsWith("begin", "lock").endsWith("rollback");
    assertThat(holders.steps()).doesNotContain("change", "commit");
  }

  private void assertChangedUnderTheLock() {
    assertThat(holders.steps()).startsWith("begin", "lock", "count").endsWith("change", "commit");
  }

  @Nested
  class The_only_holder {

    @BeforeEach
    void aliceAlone() {
      holders.assign(alice, admin);
    }

    @Test
    void cannot_be_deactivated() {
      Supplier<String> deactivation = holders.change("done");

      assertRefused(() -> guard.deactivate(alice, deactivation));
    }

    @Test
    void cannot_lose_the_role_that_grants_it() {
      Supplier<String> removal = holders.change("done");

      assertRefused(() -> guard.removeRole(alice, admin, removal));
    }

    @Test
    void may_lose_one_role_while_another_grants_it() {
      holders.assign(alice, owner);

      assertThat(guard.removeRole(alice, admin, holders.change("done"))).isEqualTo("done");
      assertChangedUnderTheLock();
    }

    @Test
    void cannot_be_deactivated_however_many_roles_grant_it() {
      holders.assign(alice, owner);
      Supplier<String> deactivation = holders.change("done");

      assertRefused(() -> guard.deactivate(alice, deactivation));
    }

    @Test
    void does_not_stop_changes_to_someone_who_does_not_hold_it() {
      assertThat(guard.deactivate(bob, holders.change("done"))).isEqualTo("done");
      assertChangedUnderTheLock();
    }
  }

  @Nested
  class One_of_two_holders {

    @BeforeEach
    void aliceAndBob() {
      holders.assign(alice, admin);
      holders.assign(bob, admin);
    }

    @Test
    void may_be_deactivated() {
      assertThat(guard.deactivate(alice, holders.change("done"))).isEqualTo("done");
      assertChangedUnderTheLock();
    }

    @Test
    void may_lose_the_role_that_grants_it() {
      assertThat(guard.removeRole(alice, admin, holders.change("done"))).isEqualTo("done");
      assertChangedUnderTheLock();
    }
  }

  @Nested
  class With_no_holders {

    @Test
    void nothing_is_refused() {
      assertThat(guard.deactivate(alice, holders.change("done"))).isEqualTo("done");
      assertThat(guard.removeRole(alice, admin, holders.change("removed"))).isEqualTo("removed");
    }
  }

  @Nested
  class A_change_that_fails {

    @Test
    void is_rolled_back_and_its_failure_kept() {
      IllegalStateException failure = new IllegalStateException("listener refused");
      Supplier<String> failing =
          () -> {
            throw failure;
          };

      assertThatThrownBy(() -> guard.deactivate(alice, failing)).isSameAs(failure);
      assertThat(holders.steps()).endsWith("rollback").doesNotContain("commit");
    }
  }

  @Nested
  class Enforcing {

    @Test
    void an_enforcing_guard_says_so() {
      assertThat(guard.isEnforcing()).isTrue();
    }

    @Test
    void one_that_cannot_count_the_holders_refuses_nothing_and_asks_nothing() {
      JdbcClient jdbcClient = mock(JdbcClient.class);
      PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
      LastAdminGuard counting = new LastAdminGuard(jdbcClient, manager, false);

      assertThat(counting.isEnforcing()).isFalse();
      assertThat(counting.deactivate(alice, () -> "deactivated")).isEqualTo("deactivated");
      assertThat(counting.removeRole(alice, admin, () -> "removed")).isEqualTo("removed");
      verifyNoInteractions(jdbcClient, manager);
    }
  }
}
