package com.aurorawarmup.sql;

import com.aurorawarmup.config.ConfigException;

import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/**
 * The SQL the load test will execute, loaded from a file or supplied inline.
 *
 * <p>Validates that the input contains exactly one non-empty top-level statement.
 * "Top-level" means a {@code ;} that is not inside a single-quoted literal,
 * a double-quoted identifier, a line comment ({@code --}), or a block comment
 * ({@code /* ... *}{@code /}). Dollar-quoted strings are not currently
 * recognized — wrap such queries in a function and {@code SELECT myfunc()}.</p>
 */
public final class SqlSource {

    private final String sql;

    private SqlSource(String sql) { this.sql = sql; }

    public String sql() { return sql; }

    public static SqlSource fromInline(String raw) {
        if (raw == null) throw new ConfigException("SQL is required");
        return new SqlSource(validateSingleStatement(raw));
    }

    public static SqlSource fromFile(Path path) {
        try {
            String contents = Files.readString(path);
            return new SqlSource(validateSingleStatement(contents));
        } catch (NoSuchFileException e) {
            throw new ConfigException("SQL file not found: " + path);
        } catch (java.io.IOException e) {
            throw new ConfigException("Failed to read SQL file " + path + ": " + e.getMessage());
        }
    }

    private static String validateSingleStatement(String raw) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) throw new ConfigException("SQL is empty");

        int firstTopLevelSemi = findFirstTopLevelSemicolon(trimmed);
        if (firstTopLevelSemi < 0) {
            return trimmed;
        }
        // Trailing semicolon (only whitespace/comments after it) is fine; otherwise reject.
        String after = trimmed.substring(firstTopLevelSemi + 1).trim();
        if (after.isEmpty()) {
            String body = trimmed.substring(0, firstTopLevelSemi).trim();
            if (body.isEmpty()) throw new ConfigException("SQL is empty");
            return body;
        }
        // Confirm `after` actually contains another statement, not just more comments/whitespace.
        if (findFirstTopLevelSemicolon(after) >= 0 || !isOnlyCommentsOrBlank(after)) {
            throw new ConfigException(
                    "SQL must be a single statement; got multiple separated by ';'. "
                  + "Note: dollar-quoted strings ($$...$$) aren't recognized by the parser; "
                  + "wrap such queries in a server-side function and call SELECT myfunc().");
        }
        // After the trailing-semicolon path didn't catch it, treat as single.
        return trimmed.substring(0, firstTopLevelSemi).trim();
    }

    private static boolean isOnlyCommentsOrBlank(String s) {
        // Walk the string with the same state machine, ignoring everything but
        // detecting whether any "code" character (non-whitespace, non-comment) appears.
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '-' && i + 1 < n && s.charAt(i + 1) == '-') {
                while (i < n && s.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) i++;
                i = Math.min(n, i + 2);
                continue;
            }
            return false;
        }
        return true;
    }

    /** Returns the index of the first {@code ;} that's not inside a quote/comment, or -1. */
    private static int findFirstTopLevelSemicolon(String s) {
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);

            // Line comment
            if (c == '-' && i + 1 < n && s.charAt(i + 1) == '-') {
                while (i < n && s.charAt(i) != '\n') i++;
                continue;
            }
            // Block comment
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) i++;
                i = Math.min(n, i + 2);
                continue;
            }
            // Single-quoted literal
            if (c == '\'') {
                i++;
                while (i < n) {
                    if (s.charAt(i) == '\'') {
                        if (i + 1 < n && s.charAt(i + 1) == '\'') { i += 2; continue; } // escaped ''
                        i++;
                        break;
                    }
                    i++;
                }
                continue;
            }
            // Double-quoted identifier
            if (c == '"') {
                i++;
                while (i < n) {
                    if (s.charAt(i) == '"') {
                        if (i + 1 < n && s.charAt(i + 1) == '"') { i += 2; continue; } // escaped ""
                        i++;
                        break;
                    }
                    i++;
                }
                continue;
            }
            if (c == ';') return i;
            i++;
        }
        return -1;
    }
}
