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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.who.spring.security.WhoPaths;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import example.app.AppWhoPathController;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class WhoMappingCheckTest {

  private static final String START =
      "who's endpoints must answer under who's base path (/who), where its sign-in, logout and"
          + " error handling are, but ";
  private static final String REMOVE_PREFIX =
      ". Remove the path prefix on these controllers, or set who.base-path to match the WhoPaths"
          + " bean";

  /** One of who's controllers, as far as its package tells. */
  @RestController
  static class Ping {
    @GetMapping(WhoPaths.MAPPING + "/ping")
    public String ping() {
      return "pong";
    }
  }

  /** An application's subclass of one of who's controllers: the mapping is still who's. */
  @RestController
  static class CustomPing extends Ping {}

  @RestController
  static class TwoPaths {
    @GetMapping({WhoPaths.MAPPING + "/a", WhoPaths.MAPPING + "/b"})
    public String both() {
      return "both";
    }
  }

  @RestController
  static class Third {
    @GetMapping(WhoPaths.MAPPING + "/c")
    public String third() {
      return "third";
    }
  }

  @RestController
  static class Fourth {
    @GetMapping(WhoPaths.MAPPING + "/d")
    public String fourth() {
      return "fourth";
    }
  }

  /** Under who's package, but never declared under who's base path. */
  @RestController
  static class Elsewhere {
    @GetMapping("/elsewhere")
    public String elsewhere() {
      return "elsewhere";
    }
  }

  static class Unannotated {
    public String act() {
      return "done";
    }
  }

  private final GenericWebApplicationContext context =
      new GenericWebApplicationContext(new MockServletContext());

  @AfterEach
  void close() {
    context.close();
  }

  /** Starts Spring MVC's handler mapping over the controllers, each under {@code prefix}. */
  private void start(String prefix, Class<?>... controllers) {
    context.registerBean(
        RequestMappingHandlerMapping.class,
        () -> {
          RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
          if (!prefix.isEmpty()) {
            mapping.setPathPrefixes(Map.of(prefix, type -> true));
          }
          return mapping;
        });
    for (Class<?> controller : controllers) {
      context.registerBean(controller);
    }
    context.refresh();
  }

  private WhoMappingCheck check(String root, String servletPath) {
    return new WhoMappingCheck(
        new WhoPaths(root),
        context.getBeanProvider(RequestMappingHandlerMapping.class),
        servletPath);
  }

  private static String at(Class<?> controller, String method, String path) {
    return controller.getName() + "#" + method + "[0 args] answers at " + path;
  }

  @Nested
  class Starts {

    @ParameterizedTest
    @ValueSource(strings = {"", "/"})
    void with_whos_controllers_at_its_base_path(String servletPath) {
      start("", Ping.class, TwoPaths.class);

      assertThatCode(check("/who", servletPath)::afterSingletonsInstantiated)
          .doesNotThrowAnyException();
    }

    @Test
    void with_the_base_path_property_and_the_paths_bean_agreeing_on_another_root() {
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(new MapPropertySource("test", Map.of("who.base-path", "/auth")));
      start("", Ping.class);

      assertThatCode(check("/auth", "/")::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    @Test
    void with_an_application_controller_using_whos_root_anywhere() {
      start("/api", AppWhoPathController.class);

      assertThatCode(check("/who", "/")::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    @Test
    void with_a_controller_of_whos_not_declared_under_its_base_path() {
      start("/api", Elsewhere.class);

      assertThatCode(check("/who", "/")::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    @Test
    void with_a_handler_registered_without_a_mapping_annotation() throws Exception {
      start("");
      context
          .getBean(RequestMappingHandlerMapping.class)
          .registerMapping(
              RequestMappingInfo.paths("/registered").build(),
              new Unannotated(),
              Unannotated.class.getMethod("act"));

      assertThatCode(check("/who", "/")::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    @Test
    void with_no_handler_mapping_at_all() {
      context.refresh();

      assertThatCode(check("/who", "/")::afterSingletonsInstantiated).doesNotThrowAnyException();
    }
  }

  @Nested
  class Refuses {

    @Test
    void a_path_prefix_on_whos_controllers() {
      start("/api", Ping.class);
      WhoMappingCheck check = check("/who", "/");

      assertThatThrownBy(check::afterSingletonsInstantiated)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              START + at(Ping.class, "ping", "/api/who/ping, not under /who") + REMOVE_PREFIX);
    }

    @Test
    void a_paths_bean_that_disagrees_with_the_property() {
      start("", Ping.class);
      WhoMappingCheck check = check("/auth", "");

      assertThatThrownBy(check::afterSingletonsInstantiated)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("who's base path (/auth)")
          .hasMessageContaining(at(Ping.class, "ping", "/who/ping, not under /auth"))
          .hasMessageEndingWith(REMOVE_PREFIX);
    }

    @ParameterizedTest
    @CsvSource({"/api", "/api/", "/api/*"})
    void a_servlet_path_and_names_the_property(String servletPath) {
      start("", Ping.class);
      WhoMappingCheck check = check("/who", servletPath);

      assertThatThrownBy(check::afterSingletonsInstantiated)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              START
                  + at(Ping.class, "ping", "/api/who/ping, not under /who")
                  + ". spring.mvc.servlet.path is "
                  + servletPath
                  + "; who needs it to be /");
    }

    @Test
    void a_moved_mapping_an_applications_subclass_inherits() {
      start("/api", CustomPing.class);
      WhoMappingCheck check = check("/who", "/");

      assertThatThrownBy(check::afterSingletonsInstantiated)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("answers at /api/who/ping, not under /who");
    }

    @Test
    void and_names_each_of_up_to_three_wrong_paths() {
      start("/api", TwoPaths.class, Third.class);
      WhoMappingCheck check = check("/who", "/");

      assertThatThrownBy(check::afterSingletonsInstantiated)
          .isInstanceOf(IllegalStateException.class)
          .message()
          .contains(
              at(TwoPaths.class, "both", "/api/who/a, not under /who"),
              at(TwoPaths.class, "both", "/api/who/b, not under /who"),
              at(Third.class, "third", "/api/who/c, not under /who"))
          .doesNotContain(" more");
    }

    @Test
    void and_counts_the_wrong_paths_after_the_third() {
      start("/api", Ping.class, TwoPaths.class, Third.class, Fourth.class);
      WhoMappingCheck check = check("/who", "/");

      assertThatThrownBy(check::afterSingletonsInstantiated)
          .isInstanceOf(IllegalStateException.class)
          .message()
          .contains(" and 2 more" + REMOVE_PREFIX)
          .satisfies(
              message -> assertThat(List.of(message.split(" answers at ", -1))).hasSize(3 + 1));
    }
  }
}
