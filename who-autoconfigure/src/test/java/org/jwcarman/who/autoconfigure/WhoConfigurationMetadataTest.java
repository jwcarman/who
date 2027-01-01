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
package org.jwcarman.who.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.beans.PropertyDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanWrapper;
import org.springframework.beans.BeanWrapperImpl;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.convert.DurationStyle;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps {@code META-INF/spring-configuration-metadata.json}, which is written by hand, in step with
 * {@link WhoProperties}: an IDE completes and documents {@code who.*} from that file.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class WhoConfigurationMetadataTest {

  private static final String METADATA = "/META-INF/spring-configuration-metadata.json";

  private final Map<String, JsonNode> documented = documentedProperties();
  private final Map<String, Object> declared = declaredProperties();

  @Test
  void every_property_is_documented_and_every_documented_one_exists() {
    assertThat(declared).isNotEmpty();
    assertThat(documented.keySet()).containsExactlyInAnyOrderElementsOf(declared.keySet());
  }

  @Test
  void every_property_has_a_description() {
    assertThat(documented)
        .allSatisfy(
            (name, entry) -> assertThat(entry.path("description").asString("")).isNotBlank());
  }

  @Test
  void documented_defaults_are_the_real_ones() {
    assertThat(declared)
        .allSatisfy(
            (name, value) -> {
              JsonNode documentedDefault = documented.get(name).path("defaultValue");
              if (hasNoDefault(value)) {
                assertThat(documentedDefault.isMissingNode()).isTrue();
              } else if (value instanceof Duration duration) {
                assertThat(DurationStyle.detectAndParse(documentedDefault.asString()))
                    .isEqualTo(duration);
              } else if (value instanceof Collection<?> values) {
                assertThat(documentedDefault.valueStream().map(JsonNode::asString).toList())
                    .isEqualTo(values.stream().map(String::valueOf).toList());
              } else {
                assertThat(documentedDefault.asString()).isEqualTo(String.valueOf(value));
              }
            });
  }

  private static boolean hasNoDefault(Object value) {
    return value == null
        || value instanceof Collection<?> values && values.isEmpty()
        || value instanceof Map<?, ?> map && map.isEmpty();
  }

  private static Map<String, JsonNode> documentedProperties() {
    try (InputStream in = WhoProperties.class.getResourceAsStream(METADATA)) {
      Map<String, JsonNode> found = new TreeMap<>();
      JsonMapper.shared()
          .readTree(in)
          .path("properties")
          .forEach(property -> found.put(property.path("name").asString(), property));
      return found;
    } catch (IOException e) {
      throw new IllegalStateException("cannot read " + METADATA, e);
    }
  }

  private static Map<String, Object> declaredProperties() {
    Map<String, Object> found = new TreeMap<>();
    String prefix = WhoProperties.class.getAnnotation(ConfigurationProperties.class).prefix();
    collect(prefix, new WhoProperties(), found);
    return found;
  }

  /** Adds each bindable property of the bean with its default, going into who's nested groups. */
  private static void collect(String prefix, Object bean, Map<String, Object> found) {
    BeanWrapper wrapper = new BeanWrapperImpl(bean);
    for (PropertyDescriptor property : wrapper.getPropertyDescriptors()) {
      if (property.getWriteMethod() == null) {
        continue;
      }
      String name = prefix + "." + kebabCase(property.getName());
      Object value = wrapper.getPropertyValue(property.getName());
      if (isGroup(property.getPropertyType())) {
        collect(name, value, found);
      } else {
        found.put(name, value);
      }
    }
  }

  /** Whether the type is one of who's own nested groups, at any depth, rather than a value. */
  private static boolean isGroup(Class<?> type) {
    return type.getNestHost() == WhoProperties.class;
  }

  private static String kebabCase(String name) {
    return name.replaceAll("([A-Z])", "-$1").toLowerCase(Locale.ROOT);
  }
}
