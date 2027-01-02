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
package org.jwcarman.who.emaillink;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Reads string fields from a JSON request body without ever throwing. A body larger than {@value
 * #MAX_BODY_BYTES} bytes is treated as no body at all.
 */
final class JsonBodies {

  /** The largest body read, in bytes. */
  static final int MAX_BODY_BYTES = 8192;

  private JsonBodies() {
    // utility class
  }

  /**
   * Reads a string field from the request's JSON object body.
   *
   * @param jsonMapper the JSON mapper
   * @param request the request; its body is read once
   * @param field the field name
   * @return the field's value, or {@code null} if the body is not a JSON object with that field as
   *     a string
   */
  static String readString(JsonMapper jsonMapper, HttpServletRequest request, String field) {
    return readStrings(jsonMapper, request, field).get(field);
  }

  /**
   * Reads several string fields from the request's JSON object body in one pass.
   *
   * @param jsonMapper the JSON mapper
   * @param request the request; its body is read once
   * @param fields the field names
   * @return the requested fields whose values are JSON strings; empty if the body is not a JSON
   *     object or is larger than {@value #MAX_BODY_BYTES} bytes
   */
  static Map<String, String> readStrings(
      JsonMapper jsonMapper, HttpServletRequest request, String... fields) {
    JsonNode body = readObject(jsonMapper, request);
    Map<String, String> values = new HashMap<>();
    for (String field : fields) {
      JsonNode value = body.get(field);
      if (value != null && value.isString()) {
        values.put(field, value.asString());
      }
    }
    return Map.copyOf(values);
  }

  /**
   * Reads the request's JSON object body, for a caller that must tell a field of the wrong type
   * from a missing one.
   *
   * @param jsonMapper the JSON mapper
   * @param request the request; its body is read once
   * @return the body; an empty object if it is not a JSON object or is larger than {@value
   *     #MAX_BODY_BYTES} bytes
   */
  static JsonNode readObject(JsonMapper jsonMapper, HttpServletRequest request) {
    // The servlet container owns the request stream and closes it; who must not.
    try {
      if (request.getContentLengthLong() > MAX_BODY_BYTES) {
        return noFields();
      }
      InputStream body = request.getInputStream();
      if (body == null) {
        return noFields();
      }
      byte[] bytes = body.readNBytes(MAX_BODY_BYTES + 1);
      if (bytes.length > MAX_BODY_BYTES) {
        return noFields();
      }
      JsonNode node = jsonMapper.readTree(bytes);
      return node == null || !node.isObject() ? noFields() : node;
    } catch (IOException | RuntimeException _) {
      return noFields();
    }
  }

  private static JsonNode noFields() {
    return JsonNodeFactory.instance.objectNode();
  }
}
