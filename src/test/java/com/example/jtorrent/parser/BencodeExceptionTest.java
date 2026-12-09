package com.example.jtorrent.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import static org.junit.jupiter.api.Assertions.*;

@DisplayName("BencodeException Tests")
class BencodeExceptionTest {

    @Test
    @DisplayName("Create exception with message")
    void testCreateWithMessage() {
        String message = "Invalid bencode format";
        BencodeException exception = new BencodeException(message);
        assertEquals(message, exception.getMessage());
    }

    @Test
    @DisplayName("Create exception with message and cause")
    void testCreateWithMessageAndCause() {
        String message = "Parsing failed";
        Throwable cause = new IllegalArgumentException("Invalid input");
        BencodeException exception = new BencodeException(message, cause);

        assertEquals(message, exception.getMessage());
        assertEquals(cause, exception.getCause());
    }

    @Test
    @DisplayName("Is a checked exception so callers must handle malformed input")
    void isACheckedException() {
        assertTrue(Exception.class.isAssignableFrom(BencodeException.class));
        assertFalse(RuntimeException.class.isAssignableFrom(BencodeException.class));
    }

    private static BencodeException parseFailure(String input) {
        return assertThrows(BencodeException.class,
                () -> new BencodeParser(input.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)).parse());
    }

    @Test
    @DisplayName("Parser reports unterminated integers with their position")
    void parserReportsUnterminatedIntegerWithPosition() {
        String message = parseFailure("i42").getMessage();
        assertTrue(message.contains("Unterminated integer at position 1"), message);
    }

    @Test
    @DisplayName("Parser reports leading zeros in integers")
    void parserReportsLeadingZeros() {
        assertTrue(parseFailure("i042e").getMessage().contains("Leading zeros"));
    }

    @Test
    @DisplayName("Parser reports unsorted dictionary keys naming both keys")
    void parserReportsUnsortedDictionaryKeys() {
        String message = parseFailure("d1:b1:x1:a1:ye").getMessage();

        assertTrue(message.contains("not sorted"), message);
        assertTrue(message.contains("'b'") && message.contains("'a'"), message);
    }

    @Test
    @DisplayName("Parser reports truncated input")
    void parserReportsTruncatedInput() {
        assertTrue(parseFailure("5:ab").getMessage().length() > 0);
        assertTrue(parseFailure("l").getMessage().contains("Unterminated list")
                || parseFailure("l").getMessage().contains("Unexpected end"));
    }
}
