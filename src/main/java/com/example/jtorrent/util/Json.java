package com.example.jtorrent.util;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The one JSON reader and writer of the application (RFC 8259, no dependencies).
 *
 * <p>
 * {@link #parse} returns {@code Map<String,Object>} (insertion ordered), {@code List<Object>}, {@code String},
 * {@code Long} for integers, {@code Double} for numbers with a fraction or exponent, {@code Boolean} and {@code null}.
 * Malformed input throws {@link JsonException} whose message gives the line, column and the path of the key or index
 * being read; nothing is guessed or defaulted. {@link #write} and {@link #writePretty} produce JSON from maps, lists,
 * arrays, numbers, booleans and text (anything else is written as its {@code toString()}).
 */
public final class Json {

  private static final int MAX_DEPTH = 256;

  private Json() {
  }

  /**
   * Parse a JSON document.
   *
   * @param text the document
   * @return the parsed value
   * @throws JsonException if the text is not valid JSON
   */
  public static Object parse(String text) {
    return new Parser(text).document();
  }

  /**
   * Write a value as compact JSON.
   *
   * @param value map, list, array, number, boolean, text or null
   * @return JSON text
   * @throws JsonException if a number is NaN or infinite
   */
  public static String write(Object value) {
    StringBuilder out = new StringBuilder();
    write(value, out, null, 0);
    return out.toString();
  }

  /**
   * Write a value as JSON indented by two spaces.
   *
   * @param value map, list, array, number, boolean, text or null
   * @return JSON text
   * @throws JsonException if a number is NaN or infinite
   */
  public static String writePretty(Object value) {
    StringBuilder out = new StringBuilder();
    write(value, out, "  ", 0);
    return out.toString();
  }

  // ---------------------------------------------------------------- writing

  private static void write(Object value, StringBuilder out, String indent, int level) {
    if (value == null) {
      out.append("null");
    } else if (value instanceof Boolean) {
      out.append(value);
    } else if (value instanceof Double || value instanceof Float) {
      double d = ((Number) value).doubleValue();
      if (Double.isNaN(d) || Double.isInfinite(d)) {
        throw new JsonException("Cannot write NaN or Infinity as JSON");
      }
      out.append(value);
    } else if (value instanceof Number) {
      out.append(value);
    } else if (value instanceof Map<?, ?> map) {
      writeObject(map, out, indent, level);
    } else if (value instanceof java.util.Collection<?> items) {
      writeArray(new ArrayList<>(items), out, indent, level);
    } else if (value.getClass().isArray()) {
      int length = Array.getLength(value);
      List<Object> list = new ArrayList<>(length);
      for (int i = 0; i < length; i++) {
        list.add(Array.get(value, i));
      }
      writeArray(list, out, indent, level);
    } else {
      writeString(value.toString(), out);
    }
  }

  private static void writeObject(Map<?, ?> map, StringBuilder out, String indent, int level) {
    if (map.isEmpty()) {
      out.append("{}");
      return;
    }
    out.append('{');
    boolean first = true;
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      if (!first) {
        out.append(',');
      }
      first = false;
      newline(out, indent, level + 1);
      writeString(String.valueOf(entry.getKey()), out);
      out.append(indent == null ? ":" : ": ");
      write(entry.getValue(), out, indent, level + 1);
    }
    newline(out, indent, level);
    out.append('}');
  }

  private static void writeArray(List<?> items, StringBuilder out, String indent, int level) {
    if (items.isEmpty()) {
      out.append("[]");
      return;
    }
    out.append('[');
    boolean first = true;
    for (Object item : items) {
      if (!first) {
        out.append(',');
      }
      first = false;
      newline(out, indent, level + 1);
      write(item, out, indent, level + 1);
    }
    newline(out, indent, level);
    out.append(']');
  }

  private static void newline(StringBuilder out, String indent, int level) {
    if (indent != null) {
      out.append('\n');
      for (int i = 0; i < level; i++) {
        out.append(indent);
      }
    }
  }

  private static void writeString(String text, StringBuilder out) {
    out.append('"');
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        case '\b' -> out.append("\\b");
        case '\f' -> out.append("\\f");
        default -> {
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }

  // ---------------------------------------------------------------- parsing

  private static final class Parser {
    private final String text;
    private int pos;

    Parser(String text) {
      this.text = text == null ? "" : text;
    }

    Object document() {
      skipWhitespace();
      Object value = value("$", 0);
      skipWhitespace();
      if (pos < text.length()) {
        throw error(pos, "$", "unexpected " + describe(text.charAt(pos)) + " after the end of the document");
      }
      return value;
    }

    private JsonException error(int at, String path, String problem) {
      int line = 1;
      int column = 1;
      for (int i = 0; i < at && i < text.length(); i++) {
        if (text.charAt(i) == '\n') {
          line++;
          column = 1;
        } else {
          column++;
        }
      }
      if (at > text.length()) {
        column += at - text.length();
      }
      return new JsonException("Invalid JSON at line " + line + ", column " + column + " (at " + path + "): " + problem);
    }

    private String describe(char c) {
      return "'" + c + "'";
    }

    private String foundAt(int at) {
      return at >= text.length() ? "end of input" : describe(text.charAt(at));
    }

    private void skipWhitespace() {
      while (pos < text.length()) {
        char c = text.charAt(pos);
        if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
          pos++;
        } else {
          break;
        }
      }
    }

    private Object value(String path, int depth) {
      if (pos >= text.length()) {
        throw error(pos, path, "expected a value but found end of input");
      }
      char c = text.charAt(pos);
      switch (c) {
        case '{':
          return object(path, depth);
        case '[':
          return array(path, depth);
        case '"':
          return string(path);
        case 't':
          return literal("true", Boolean.TRUE, path);
        case 'f':
          return literal("false", Boolean.FALSE, path);
        case 'n':
          return literal("null", null, path);
        default:
          if (c == '-' || (c >= '0' && c <= '9')) {
            return number(path);
          }
          throw error(pos, path, "expected a value but found " + describe(c));
      }
    }

    private Object literal(String word, Object result, String path) {
      if (text.startsWith(word, pos)) {
        pos += word.length();
        return result;
      }
      throw error(pos, path, "expected a value but found " + describe(text.charAt(pos)));
    }

    private Map<String, Object> object(String path, int depth) {
      if (depth >= MAX_DEPTH) {
        throw error(pos, path, "nesting is deeper than " + MAX_DEPTH);
      }
      pos++; // {
      Map<String, Object> map = new LinkedHashMap<>();
      skipWhitespace();
      if (pos < text.length() && text.charAt(pos) == '}') {
        pos++;
        return map;
      }
      while (true) {
        skipWhitespace();
        if (pos >= text.length() || text.charAt(pos) != '"') {
          throw error(pos, path, "expected a key but found " + foundAt(pos));
        }
        int keyStart = pos;
        String key = string(path);
        String keyPath = path + "." + key;
        if (map.containsKey(key)) {
          throw error(keyStart, keyPath, "duplicate key \"" + key + "\"");
        }
        skipWhitespace();
        if (pos >= text.length() || text.charAt(pos) != ':') {
          throw error(pos, keyPath, "expected ':' but found " + foundAt(pos));
        }
        pos++;
        skipWhitespace();
        map.put(key, value(keyPath, depth + 1));
        skipWhitespace();
        if (pos < text.length() && text.charAt(pos) == ',') {
          pos++;
        } else if (pos < text.length() && text.charAt(pos) == '}') {
          pos++;
          return map;
        } else {
          throw error(pos, path, "expected ',' or '}' but found " + foundAt(pos));
        }
      }
    }

    private List<Object> array(String path, int depth) {
      if (depth >= MAX_DEPTH) {
        throw error(pos, path, "nesting is deeper than " + MAX_DEPTH);
      }
      pos++; // [
      List<Object> list = new ArrayList<>();
      skipWhitespace();
      if (pos < text.length() && text.charAt(pos) == ']') {
        pos++;
        return list;
      }
      while (true) {
        skipWhitespace();
        list.add(value(path + "[" + list.size() + "]", depth + 1));
        skipWhitespace();
        if (pos < text.length() && text.charAt(pos) == ',') {
          pos++;
        } else if (pos < text.length() && text.charAt(pos) == ']') {
          pos++;
          return list;
        } else {
          throw error(pos, path, "expected ',' or ']' but found " + foundAt(pos));
        }
      }
    }

    private String string(String path) {
      pos++; // opening quote
      StringBuilder sb = new StringBuilder();
      while (true) {
        if (pos >= text.length()) {
          throw error(pos, path, "unterminated string");
        }
        char c = text.charAt(pos);
        if (c == '"') {
          pos++;
          return sb.toString();
        }
        if (c < 0x20) {
          throw error(pos, path, "unescaped control character in string");
        }
        if (c != '\\') {
          sb.append(c);
          pos++;
          continue;
        }
        int escapeStart = pos;
        pos++;
        if (pos >= text.length()) {
          throw error(pos, path, "unterminated string");
        }
        char e = text.charAt(pos++);
        switch (e) {
          case '"' -> sb.append('"');
          case '\\' -> sb.append('\\');
          case '/' -> sb.append('/');
          case 'b' -> sb.append('\b');
          case 'f' -> sb.append('\f');
          case 'n' -> sb.append('\n');
          case 'r' -> sb.append('\r');
          case 't' -> sb.append('\t');
          case 'u' -> {
            int code = 0;
            for (int i = 0; i < 4; i++) {
              int digit = pos < text.length() ? Character.digit(text.charAt(pos), 16) : -1;
              if (digit < 0) {
                throw error(pos, path, "invalid unicode escape");
              }
              code = code * 16 + digit;
              pos++;
            }
            sb.append((char) code);
          }
          default -> throw error(escapeStart, path, "invalid escape '\\" + e + "'");
        }
      }
    }

    private Object number(String path) {
      int start = pos;
      if (text.charAt(pos) == '-') {
        pos++;
        if (pos >= text.length() || !isDigit(text.charAt(pos))) {
          throw error(pos, path, "expected a digit but found " + foundAt(pos));
        }
      }
      if (text.charAt(pos) == '0' && pos + 1 < text.length() && isDigit(text.charAt(pos + 1))) {
        throw error(start, path, "numbers must not have leading zeros");
      }
      while (pos < text.length() && isDigit(text.charAt(pos))) {
        pos++;
      }
      boolean integer = true;
      if (pos < text.length() && text.charAt(pos) == '.') {
        integer = false;
        pos++;
        if (pos >= text.length() || !isDigit(text.charAt(pos))) {
          throw error(pos, path, "expected a digit after the decimal point");
        }
        while (pos < text.length() && isDigit(text.charAt(pos))) {
          pos++;
        }
      }
      if (pos < text.length() && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E')) {
        integer = false;
        pos++;
        if (pos < text.length() && (text.charAt(pos) == '+' || text.charAt(pos) == '-')) {
          pos++;
        }
        if (pos >= text.length() || !isDigit(text.charAt(pos))) {
          throw error(pos, path, "expected a digit in the exponent");
        }
        while (pos < text.length() && isDigit(text.charAt(pos))) {
          pos++;
        }
      }
      String number = text.substring(start, pos);
      if (integer) {
        try {
          return Long.parseLong(number);
        } catch (NumberFormatException e) {
          throw error(start, path, "integer is out of range for a long");
        }
      }
      double d = Double.parseDouble(number);
      if (Double.isInfinite(d)) {
        throw error(start, path, "number is out of range for a double");
      }
      return d;
    }

    private static boolean isDigit(char c) {
      return c >= '0' && c <= '9';
    }
  }
}
