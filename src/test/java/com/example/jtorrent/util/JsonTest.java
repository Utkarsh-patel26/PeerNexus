package com.example.jtorrent.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(String json) {
        return (Map<String, Object>) Json.parse(json);
    }

    private static void assertRejects(String json, String message) {
        assertThatThrownBy(() -> Json.parse(json)).isInstanceOf(JsonException.class).hasMessage(message);
    }

    @Test
    void nestedObjectsAndArraysKeepTheirShapeAndOrder() {
        Map<String, Object> root = object(" { \"a\" : { \"b\" : [ 1 , { \"c\" : null } , [ ] ] } , \"z\" : { } } ");

        assertThat(root.keySet()).containsExactly("a", "z");
        Map<?, ?> a = (Map<?, ?>) root.get("a");
        List<?> b = (List<?>) a.get("b");
        assertThat(b).hasSize(3);
        assertThat(b.get(0)).isEqualTo(1L);
        assertThat(((Map<?, ?>) b.get(1)).containsKey("c")).isTrue();
        assertThat(((Map<?, ?>) b.get(1)).get("c")).isNull();
        assertThat((List<?>) b.get(2)).isEmpty();
        assertThat((Map<?, ?>) root.get("z")).isEmpty();
    }

    @Test
    void stringEscapesAreDecodedIncludingQuoteBackslashAndUnicode() {
        assertThat(Json.parse("\"say \\\"hi\\\"\"")).isEqualTo("say \"hi\"");
        assertThat(Json.parse("\"C:\\\\data\\\\\"")).as("path ending in a backslash").isEqualTo("C:\\data\\");
        assertThat(Json.parse("\"\\u0041\\u00e9\"")).isEqualTo("A\u00e9");
        assertThat(Json.parse("\"\\ud83d\\ude00\"")).as("surrogate pair").isEqualTo("\uD83D\uDE00");
        assertThat(Json.parse("\"a\\/b\\b\\f\\n\\r\\t\"")).isEqualTo("a/b\b\f\n\r\t");
        assertThat(Json.parse("\"caf\u00e9 \u4e2d\"")).as("raw non-ASCII").isEqualTo("caf\u00e9 \u4e2d");
    }

    @Test
    void aTrailingBackslashBeforeTheClosingQuoteIsUnambiguous() {
        Map<String, Object> map = object("{\"downloadDirectory\": \"C:\\\\data\\\\\", \"next\": 1}");

        assertThat(map.get("downloadDirectory")).isEqualTo("C:\\data\\");
        assertThat(map.get("next")).isEqualTo(1L);
    }

    @Test
    void numbersAreLongsOrDoubles() {
        assertThat(Json.parse("0")).isEqualTo(0L);
        assertThat(Json.parse("-5")).isEqualTo(-5L);
        assertThat(Json.parse("9223372036854775807")).isEqualTo(Long.MAX_VALUE);
        assertThat(Json.parse("-9223372036854775808")).isEqualTo(Long.MIN_VALUE);
        assertThat(Json.parse("3.14")).isEqualTo(3.14);
        assertThat(Json.parse("-1.5e3")).isEqualTo(-1500.0);
        assertThat(Json.parse("1E2")).isEqualTo(100.0);
        assertThat(Json.parse("0.5")).isEqualTo(0.5);
    }

    @Test
    void booleansNullAndUnknownKeys() {
        Map<String, Object> map = object("{\"t\":true,\"f\":false,\"n\":null,\"somethingNew\":[1,2]}");

        assertThat(map.get("t")).isEqualTo(true);
        assertThat(map.get("f")).isEqualTo(false);
        assertThat(map).containsKey("n");
        assertThat(map.get("n")).isNull();
        assertThat(map.get("somethingNew")).isEqualTo(List.of(1L, 2L));
    }

    @Test
    void anyJsonValueIsAValidDocument() {
        assertThat(Json.parse("[]")).isEqualTo(List.of());
        assertThat(Json.parse("\"x\"")).isEqualTo("x");
        assertThat(Json.parse("true")).isEqualTo(true);
        assertThat(Json.parse("null")).isNull();
    }

    @Test
    void malformedInputIsRejectedWithTheExactPosition() {
        assertRejects("", "Invalid JSON at line 1, column 1 (at $): expected a value but found end of input");
        assertRejects("   ", "Invalid JSON at line 1, column 4 (at $): expected a value but found end of input");
        assertRejects("{\"maxPeers\": ", "Invalid JSON at line 1, column 14 (at $.maxPeers): expected a value but found end of input");
        assertRejects("{\"a\": 1,}", "Invalid JSON at line 1, column 9 (at $): expected a key but found '}'");
        assertRejects("{\"a\" 1}", "Invalid JSON at line 1, column 6 (at $.a): expected ':' but found '1'");
        assertRejects("{\"a\": 1 \"b\": 2}", "Invalid JSON at line 1, column 9 (at $): expected ',' or '}' but found '\"'");
        assertRejects("[1, 2", "Invalid JSON at line 1, column 6 (at $): expected ',' or ']' but found end of input");
        assertRejects("[1,]", "Invalid JSON at line 1, column 4 (at $[1]): expected a value but found ']'");
        assertRejects("{\"a\": tru}", "Invalid JSON at line 1, column 7 (at $.a): expected a value but found 't'");
        assertRejects("{\"a\": 01}", "Invalid JSON at line 1, column 7 (at $.a): numbers must not have leading zeros");
        assertRejects("{\"a\": 1.}", "Invalid JSON at line 1, column 9 (at $.a): expected a digit after the decimal point");
        assertRejects("{\"a\": -}", "Invalid JSON at line 1, column 8 (at $.a): expected a digit but found '}'");
        assertRejects("{\"a\": 99999999999999999999}",
                "Invalid JSON at line 1, column 7 (at $.a): integer is out of range for a long");
        assertRejects("{\"a\": 1} x", "Invalid JSON at line 1, column 10 (at $): unexpected 'x' after the end of the document");
        assertRejects("{\"a\": 1, \"a\": 2}", "Invalid JSON at line 1, column 10 (at $.a): duplicate key \"a\"");
    }

    @Test
    void malformedStringsAreRejectedWithTheExactPosition() {
        assertRejects("{\"a\": \"abc", "Invalid JSON at line 1, column 11 (at $.a): unterminated string");
        assertRejects("{\"a\": \"C:\\data\"}", "Invalid JSON at line 1, column 10 (at $.a): invalid escape '\\d'");
        assertRejects("\"\\u12G4\"", "Invalid JSON at line 1, column 6 (at $): invalid unicode escape");
        assertRejects("\"a\nb\"", "Invalid JSON at line 1, column 3 (at $): unescaped control character in string");
    }

    @Test
    void theLineAndColumnCountAcrossNewlines() {
        assertRejects("{\n  \"a\": 1,\n  \"b\": ?\n}",
                "Invalid JSON at line 3, column 8 (at $.b): expected a value but found '?'");
    }

    @Test
    void absurdNestingIsRejectedInsteadOfOverflowingTheStack() {
        String deep = "[".repeat(2000) + "]".repeat(2000);

        assertThatThrownBy(() -> Json.parse(deep)).isInstanceOf(JsonException.class)
                .hasMessageContaining("nesting is deeper than 256");
    }

    @Test
    void writingEscapesWhatMustBeEscaped() {
        assertThat(Json.write("a\"b\\c\n\t\u0001")).isEqualTo("\"a\\\"b\\\\c\\n\\t\\u0001\"");
        assertThat(Json.write("caf\u00e9")).as("non-ASCII is written as is").isEqualTo("\"caf\u00e9\"");
        assertThat(Json.write("C:\\data\\")).isEqualTo("\"C:\\\\data\\\\\"");
    }

    @Test
    void writingScalarsAndCollections() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("n", null);
        map.put("i", 5);
        map.put("l", 9_000_000_000L);
        map.put("d", 1.5);
        map.put("b", true);
        map.put("list", List.of(1, "two", List.of()));
        map.put("empty", Map.of());
        map.put("array", new int[] {1, 2});

        assertThat(Json.write(map)).isEqualTo(
                "{\"n\":null,\"i\":5,\"l\":9000000000,\"d\":1.5,\"b\":true,\"list\":[1,\"two\",[]],\"empty\":{},\"array\":[1,2]}");
    }

    @Test
    void anUnknownObjectIsWrittenAsItsText() {
        assertThat(Json.write(java.nio.file.Paths.get("x"))).isEqualTo("\"x\"");
    }

    @Test
    void nonFiniteNumbersCannotBeWritten() {
        assertThatThrownBy(() -> Json.write(Double.NaN)).isInstanceOf(JsonException.class)
                .hasMessage("Cannot write NaN or Infinity as JSON");
        assertThatThrownBy(() -> Json.write(List.of(Double.POSITIVE_INFINITY))).isInstanceOf(JsonException.class);
    }

    @Test
    void prettyPrintingIndentsByTwoSpaces() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("a", 1);
        map.put("list", List.of(1, 2));
        map.put("o", Map.of("k", "v"));
        map.put("e", List.of());

        assertThat(Json.writePretty(map)).isEqualTo(
                "{\n  \"a\": 1,\n  \"list\": [\n    1,\n    2\n  ],\n  \"o\": {\n    \"k\": \"v\"\n  },\n  \"e\": []\n}");
    }

    @Test
    void writingThenParsingGivesTheSameValue() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("text", "quote \" backslash \\ newline \n unicode \u00e9\uD83D\uDE00 control \u0007");
        map.put("path", "C:\\Users\\me\\");
        map.put("numbers", new ArrayList<Object>(List.of(0L, -1L, Long.MAX_VALUE, 2.5, -0.125)));
        map.put("nested", new LinkedHashMap<>(Map.of("k", new ArrayList<Object>(List.of(true, false)))));

        assertThat(Json.parse(Json.write(map))).isEqualTo(map);
        assertThat(Json.parse(Json.writePretty(map))).isEqualTo(map);
    }
}
