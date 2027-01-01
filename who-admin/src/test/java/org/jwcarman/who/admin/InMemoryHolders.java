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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

/**
 * The active holders of {@link WhoAdminPermissions#IDENTITIES_MANAGE}, in memory, answering the
 * three queries {@link LastAdminGuard} asks. It does not run their SQL, nor make one transaction
 * wait for another: who-autoconfigure's {@code LastAdminGuardIT} does both on PostgreSQL. It
 * records what the guard did, in order, so a test can tell that the lock came before the count and
 * both before the change, in one transaction.
 */
final class InMemoryHolders {

  /** Each active identity's roles that carry the permission. */
  private final Map<UUID, Set<UUID>> roles = new LinkedHashMap<>();

  private final List<String> steps = new ArrayList<>();

  void assign(UUID identityId, UUID roleId) {
    roles.computeIfAbsent(identityId, id -> new HashSet<>()).add(roleId);
  }

  /** What happened, in order. */
  List<String> steps() {
    return steps;
  }

  /** A change that records that it ran and returns {@code result}. */
  <T> Supplier<T> change(T result) {
    return () -> {
      steps.add("change");
      return result;
    };
  }

  /** An enforcing guard over these holders. */
  LastAdminGuard guard() {
    return new LastAdminGuard(jdbcClient(), transactionManager(), true);
  }

  private PlatformTransactionManager transactionManager() {
    return new AbstractPlatformTransactionManager() {
      private static final long serialVersionUID = 1L;

      @Override
      protected Object doGetTransaction() {
        return new Object();
      }

      @Override
      protected void doBegin(Object transaction, TransactionDefinition definition) {
        steps.add("begin");
      }

      @Override
      protected void doCommit(DefaultTransactionStatus status) {
        steps.add("commit");
      }

      @Override
      protected void doRollback(DefaultTransactionStatus status) {
        steps.add("rollback");
      }
    };
  }

  private JdbcClient jdbcClient() {
    JdbcClient client = mock(JdbcClient.class);
    when(client.sql(anyString())).thenAnswer(call -> statement(call.getArgument(0)));
    return client;
  }

  private JdbcClient.StatementSpec statement(String sql) {
    Map<String, Object> params = new HashMap<>();
    JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class);
    when(statement.param(anyString(), any()))
        .thenAnswer(
            call -> {
              params.put(call.getArgument(0), call.getArgument(1));
              return statement;
            });
    when(statement.param(anyString(), any(), anyInt()))
        .thenAnswer(
            call -> {
              params.put(call.getArgument(0), call.getArgument(1));
              return statement;
            });
    when(statement.query(UUID.class)).thenAnswer(call -> locking(sql, params));
    when(statement.query(Long.class)).thenAnswer(call -> counting(sql, params));
    return statement;
  }

  private JdbcClient.MappedQuerySpec<UUID> locking(String sql, Map<String, Object> params) {
    assertThat(sql).contains("who_role", "FOR UPDATE");
    JdbcClient.MappedQuerySpec<UUID> query = mock();
    when(query.list())
        .thenAnswer(
            call -> {
              requireManage(params);
              steps.add("lock");
              return roles.values().stream().flatMap(Set::stream).distinct().sorted().toList();
            });
    return query;
  }

  private JdbcClient.MappedQuerySpec<Long> counting(String sql, Map<String, Object> params) {
    JdbcClient.MappedQuerySpec<Long> query = mock();
    when(query.single())
        .thenAnswer(
            call -> {
              requireManage(params);
              steps.add("count");
              UUID identityId = (UUID) Objects.requireNonNull(params.get("identityId"));
              if (sql.contains("ir.identity_id <> :identityId")) {
                return roles.entrySet().stream()
                    .filter(e -> !e.getKey().equals(identityId) && !e.getValue().isEmpty())
                    .count();
              }
              assertThat(params).containsKey("exceptRole");
              Object exceptRole = params.get("exceptRole");
              return roles.getOrDefault(identityId, Set.of()).stream()
                  .filter(role -> !role.equals(exceptRole))
                  .count();
            });
    return query;
  }

  private static void requireManage(Map<String, Object> params) {
    assertThat(params).containsEntry("permission", WhoAdminPermissions.IDENTITIES_MANAGE);
  }
}
