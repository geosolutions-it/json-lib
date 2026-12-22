/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Copyright 2006-2025 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.kordamp.json.util;

import org.apache.commons.lang3.math.NumberUtils;
import org.kordamp.json.JSONArray;
import org.kordamp.json.JSONException;
import org.kordamp.json.JSONNull;
import org.kordamp.json.JSONObject;
import org.kordamp.json.JsonConfig;
import org.kordamp.json.regexp.RegexpUtils;


/**
 * A JSONTokener takes a source string and extracts characters and tokens from
 * it. It is used by the JSONObject and JSONArray constructors to parse JSON
 * source strings.
 *
 * @author JSON.org
 * @version 4
 */
public class JSONTokener {
    /**
     * Compatibility switch for numeric coercion semantics inherited from
     * json-lib 2.x, which in turn aligned with commons-lang 2.6
     * (org.apache.commons.lang.math.NumberUtils) behavior.
     * <p>
     * Default is true to preserve historical rounding/coercion patterns.
     */
    public static final String LEGACY_NUMBER_COERCION_PROPERTY = "json.compatibility.legacyNumberCoercion";
    private static volatile boolean legacyNumberCoercionEnabled =
        Boolean.parseBoolean(System.getProperty(LEGACY_NUMBER_COERCION_PROPERTY, "true"));

    /** Default maximum nesting depth accepted by the parser. */
    static final int PARSER_MAXDEPTH_DEFAULT = 512;
    /**
     * Hard upper bound for json.parser.maxDepth. Close to this bound a 1 MB thread stack can still
     * overflow, depending on the JVM and on how much of the stack the caller already uses; the
     * overflow is then reported as a JSONException. The default of 512 leaves more headroom at
     * 1 MB, but can overflow too on 512 KB stacks.
     */
    static final int PARSER_MAXDEPTH_ALLOWED = 1000;
    /** Default maximum length of a numeric token. */
    static final int PARSER_MAXNUMBERLENGTH_DEFAULT = 1000;
    /** Hard upper bound for json.parser.maxNumberLength. */
    static final int PARSER_MAXNUMBERLENGTH_ALLOWED = 1000000;
    /**
     * Limit applied by {@link #checkNumberResult(Number)} to a BigDecimal's scale and to
     * (precision - scale). Accepted range: |scale| &lt;= 10000 and |precision - scale| &lt;= 10000.
     * For a value with one significant digit this admits magnitudes from 1e-10000 up to 1e9999;
     * 1e10000 is rejected because its precision - scale is 10001. The positive exponent limit
     * is 9999 for any number of digits; the negative limit shrinks as digits are added.
     */
    static final int MAX_BIGDECIMAL_MAGNITUDE = 10000;

    private int depth;
    private final int maxDepth = readIntProperty("json.parser.maxDepth", PARSER_MAXDEPTH_DEFAULT, PARSER_MAXDEPTH_ALLOWED);
    private final int maxNumberLength = readIntProperty("json.parser.maxNumberLength", PARSER_MAXNUMBERLENGTH_DEFAULT, PARSER_MAXNUMBERLENGTH_ALLOWED);

    /**
     * The index of the next character.
     */
    private int myIndex;
    /**
     * The source string being tokenized.
     */
    private String mySource;

    /**
     * Construct a JSONTokener from a string.
     *
     * @param s A source string.
     */
    public JSONTokener(String s) {
        this.myIndex = 0;
        if (s != null) {
            s = s.trim();
        } else {
            s = "";
        }
        if (s.length() > 0) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if (first == '[' && last != ']') {
                throw syntaxError("Found starting '[' but missing ']' at the end.");
            }
            if (first == '{' && last != '}') {
                throw syntaxError("Found starting '{' but missing '}' at the end.");
            }
        }
        this.mySource = s;
    }

    /**
     * Get the hex value of a character (base16).
     *
     * @param c A character between '0' and '9' or between 'A' and 'F' or between
     *          'a' and 'f'.
     *
     * @return An int between 0 and 15, or -1 if c was not a hex digit.
     */
    public static int dehexchar(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'A' && c <= 'F') {
            return c - ('A' - 10);
        }
        if (c >= 'a' && c <= 'f') {
            return c - ('a' - 10);
        }
        return -1;
    }

    /**
     * Back up one character. This provides a sort of lookahead capability, so
     * that you can test for a digit or letter before attempting to parse the
     * next number or identifier.
     */
    public void back() {
        if (this.myIndex > 0) {
            this.myIndex -= 1;
        }
    }

    public int length() {
        if (this.mySource == null) {
            return 0;
        }
        return this.mySource.length();
    }

    public boolean matches(String pattern) {
        String str = this.mySource.substring(this.myIndex);
        return RegexpUtils.getMatcher(pattern)
            .matches(str);
    }

    public boolean startsWith(String prefix) {
        return this.mySource.startsWith(prefix, this.myIndex);
    }

    /**
     * Determine if the source string still contains characters that next() can
     * consume.
     *
     * @return true if not yet at the end of the source.
     */
    public boolean more() {
        return this.myIndex < this.mySource.length();
    }

    /**
     * Get the next character in the source string.
     *
     * @return The next character, or 0 if past the end of the source string.
     */
    public char next() {
        if (more()) {
            char c = this.mySource.charAt(this.myIndex);
            this.myIndex += 1;
            return c;
        }
        return 0;
    }

    /**
     * Consume the next character, and check that it matches a specified
     * character.
     *
     * @param c The character to match.
     *
     * @return The character.
     *
     * @throws JSONException if the character does not match.
     */
    public char next(char c) {
        char n = next();
        if (n != c) {
            throw syntaxError("Expected '" + c + "' and instead saw '" + n + "'.");
        }
        return n;
    }

    /**
     * Get the next n characters.
     *
     * @param n The number of characters to take.
     *
     * @return A string of n characters.
     *
     * @throws JSONException Substring bounds error if there are not n characters
     *                       remaining in the source string.
     */
    public String next(int n) {
        int i = this.myIndex;
        int j = i + n;
        if (j >= this.mySource.length()) {
            throw syntaxError("Substring bounds error");
        }
        this.myIndex += n;
        return this.mySource.substring(i, j);
    }

    /**
     * Get the next char in the string, skipping whitespace and comments
     * (slashslash, slashstar, and hash).
     *
     * @return A character, or 0 if there are no more characters.
     *
     * @throws JSONException
     */
    public char nextClean() {
        for (; ; ) {
            char c = next();
            if (c == '/') {
                switch (next()) {
                    case '/':
                        do {
                            c = next();
                        } while (c != '\n' && c != '\r' && c != 0);
                        break;
                    case '*':
                        for (; ; ) {
                            c = next();
                            if (c == 0) {
                                throw syntaxError("Unclosed comment.");
                            }
                            if (c == '*') {
                                if (next() == '/') {
                                    break;
                                } else if (!more()) {
                                    return 0;
                                }
                                back();
                            }
                        }
                        break;
                    default:
                        back();
                        return '/';
                }
            } else if (c == '#') {
                do {
                    c = next();
                } while (c != '\n' && c != '\r' && c != 0);
            } else if (c == 0 || c > ' ') {
                return c;
            }
        }
    }

    /**
     * Return the characters up to the next close quote character. Backslash
     * processing is done. The formal JSON format does not allow strings in
     * single quotes, but an implementation is allowed to accept them.
     *
     * @param quote The quoting character, either <code>"</code>&nbsp;<small>(double
     *              quote)</small> or <code>'</code>&nbsp;<small>(single quote)</small>.
     *
     * @return A String.
     *
     * @throws JSONException Unterminated string.
     */
    public String nextString(char quote) {
        char c;
        StringBuffer sb = new StringBuffer();
        for (; ; ) {
            c = next();
            switch (c) {
                case 0:
                case '\n':
                case '\r':
                    throw syntaxError("Unterminated string");
                case '\\':
                    c = next();
                    switch (c) {
                        case 'b':
                            sb.append('\b');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 'u':
                            sb.append((char) Integer.parseInt(next(4), 16));
                            break;
                        case 'x':
                            sb.append((char) Integer.parseInt(next(2), 16));
                            break;
                        default:
                            sb.append(c);
                    }
                    break;
                default:
                    if (c == quote) {
                        return sb.toString();
                    }
                    sb.append(c);
            }
        }
    }

    /**
     * Get the text up but not including the specified character or the end of
     * line, whichever comes first.
     *
     * @param d A delimiter character.
     *
     * @return A string.
     */
    public String nextTo(char d) {
        StringBuffer sb = new StringBuffer();
        for (; ; ) {
            char c = next();
            if (c == d || c == 0 || c == '\n' || c == '\r') {
                if (c != 0) {
                    back();
                }
                return sb.toString()
                    .trim();
            }
            sb.append(c);
        }
    }

    /**
     * Get the text up but not including one of the specified delimeter
     * characters or the end of line, whichever comes first.
     *
     * @param delimiters A set of delimiter characters.
     *
     * @return A string, trimmed.
     */
    public String nextTo(String delimiters) {
        char c;
        StringBuffer sb = new StringBuffer();
        for (; ; ) {
            c = next();
            if (delimiters.indexOf(c) >= 0 || c == 0 || c == '\n' || c == '\r') {
                if (c != 0) {
                    back();
                }
                return sb.toString()
                    .trim();
            }
            sb.append(c);
        }
    }

    /**
     * Reads a positive integer system property. Numeric values above {@code hardCap}
     * (including values beyond Integer.MAX_VALUE) are clamped to {@code hardCap}.
     * Non-numeric, zero and negative values return {@code defaultValue}.
     */
    private static int readIntProperty(String name, int defaultValue, int hardCap) {
        String value = System.getProperty(name);
        if (value == null) {
            return defaultValue;
        }
        try {
            java.math.BigInteger v = new java.math.BigInteger(value.trim());
            if (v.signum() <= 0) {
                return defaultValue;
            }
            if (v.compareTo(java.math.BigInteger.valueOf(hardCap)) > 0) {
                return hardCap;
            }
            return v.intValue();
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * Returns the current nesting depth (number of open object/array levels).
     */
    public int getNestingDepth() {
        return depth;
    }

    /**
     * Must be called when starting to parse a nested object/array; every call
     * must be paired with {@link #exitNesting()} in a finally block.
     *
     * @throws JSONException if the maximum nesting depth is exceeded
     */
    public void enterNesting() {
        if (depth >= maxDepth) {
            throw new JSONException("Maximum nesting depth exceeded (" + maxDepth + ")");
        }
        depth++;
    }

    public void exitNesting() {
        if (depth > 0) {
            depth--;
        }
    }

    private static void checkNumberResult(Number n) {
        if (n instanceof java.math.BigDecimal) {
            java.math.BigDecimal bd = (java.math.BigDecimal) n;
            long scale = bd.scale();
            long precisionMinusScale = (long) bd.precision() - scale;
            if (Math.abs(scale) > MAX_BIGDECIMAL_MAGNITUDE || Math.abs(precisionMinusScale) > MAX_BIGDECIMAL_MAGNITUDE) {
                throw new JSONException("Number exponent/scale out of range");
            }
        }
    }

    /**
     * Get the next value. The value can be a Boolean, Double, Integer,
     * JSONArray, JSONObject, Long, or String, or the JSONObject.NULL object.
     *
     * @return An object.
     *
     * @throws JSONException If syntax error.
     */
    public Object nextValue() {
        return nextValue(new JsonConfig());
    }

    /**
     * Get the next value. The value can be a Boolean, Double, Integer,
     * JSONArray, JSONObject, Long, or String, or the JSONObject.NULL object.
     *
     * @return An object.
     *
     * @throws JSONException If syntax error.
     */
    public Object nextValue(JsonConfig jsonConfig) {
        char c = nextClean();
        String s;

        switch (c) {
            case '"':
            case '\'':
                return nextString(c);
            case '{':
                back();
                return JSONObject.fromObject(this, jsonConfig);
            case '[':
                back();
                return JSONArray.fromObject(this, jsonConfig);
            default:
                // empty
        }

      /*
       * Handle unquoted text. This could be the values true, false, or null, or
       * it can be a number. An implementation (such as this one) is allowed to
       * also accept non-standard forms. Accumulate characters until we reach
       * the end of the text or a formatting character.
       */

        StringBuffer sb = new StringBuffer();
        char b = c;
        while (c >= ' ' && ",:]}/\\\"[{;=#".indexOf(c) < 0) {
            sb.append(c);
            c = next();
        }
        back();

      /*
       * If it is true, false, or null, return the proper value.
       */

        s = sb.toString()
            .trim();
        if (s.equals("")) {
            throw syntaxError("Missing value.");
        }
        if (s.equalsIgnoreCase("true")) {
            return Boolean.TRUE;
        }
        if (s.equalsIgnoreCase("false")) {
            return Boolean.FALSE;
        }
        if (s.equals("null") ||
            (jsonConfig.isJavascriptCompliant() && s.equals("undefined"))) {
            return JSONNull.getInstance();
        }

      /*
       * If it might be a number, try converting it. We support the 0- and 0x-
       * conventions. If a number cannot be produced, then the value will just
       * be a string. Note that the 0-, 0x-, plus, and implied string
       * conventions are non-standard. A JSON parser is free to accept non-JSON
       * forms as long as it accepts all correct JSON forms.
       */

        if ((b >= '0' && b <= '9') || b == '.' || b == '-' || b == '+') {
            if (s.length() > maxNumberLength) {
                throw new JSONException("Numeric token too long (" + s.length() + " > " + maxNumberLength + ")");
            }
            // NOTE: leading-zero tokens such as "010" are deliberately still
            // parsed as octal (legacy json-lib behavior kept for compatibility).
            if (b == '0') {
                if (s.length() > 2 && (s.charAt(1) == 'x' || s.charAt(1) == 'X')) {
                    try {
                        return new Integer(Integer.parseInt(s.substring(2), 16));
                    } catch (Exception e) {
                  /* Ignore the error */
                    }
                } else {
                    try {
                        return new Integer(Integer.parseInt(s, 8));
                    } catch (Exception e) {
                  /* Ignore the error */
                    }
                }
            }

            Number number;
            try {
                number = createNumber(s);
            } catch (Exception e) {
                return s;
            }
            checkNumberResult(number);
            return number;
        }

        if (JSONUtils.isFunctionHeader(s) || JSONUtils.isFunction(s)) {
            return s;
        }
        switch (peek()) {
            case ',':
            case '}':
            case '{':
            case '[':
            case ']':
                throw new JSONException("Unquotted string '" + s + "'");
        }

        return s;
    }

    /**
     * Look at the next character in the source string.
     *
     * @return The next character, or 0 if past the end of the source string.
     */
    public char peek() {
        if (more()) {
            char c = this.mySource.charAt(this.myIndex);
            return c;
        }
        return 0;
    }

    public void reset() {
        this.myIndex = 0;
    }

    /**
     * Skip characters until past the requested string. If it is not found, we
     * are left at the end of the source.
     *
     * @param to A string to skip past.
     */
    public void skipPast(String to) {
        this.myIndex = this.mySource.indexOf(to, this.myIndex);
        if (this.myIndex < 0) {
            this.myIndex = this.mySource.length();
        } else {
            this.myIndex += to.length();
        }
    }

    /**
     * Skip characters until the next character is the requested character. If
     * the requested character is not found, no characters are skipped.
     *
     * @param to A character to skip to.
     *
     * @return The requested character, or zero if the requested character is not
     * found.
     */
    public char skipTo(char to) {
        char c;
        int index = this.myIndex;
        do {
            c = next();
            if (c == 0) {
                this.myIndex = index;
                return c;
            }
        } while (c != to);
        back();
        return c;
    }

    /**
     * Make a JSONException to signal a syntax error.
     *
     * @param message The error message.
     *
     * @return A JSONException object, suitable for throwing
     */
    public JSONException syntaxError(String message) {
        return new JSONException(message + toString());
    }

    /**
     * Make a printable string of this JSONTokener.
     *
     * @return " at character [this.myIndex] of [this.mySource]"
     */
    public String toString() {
        return " at character " + this.myIndex + " of " + this.mySource;
    }

    /**
     * Parses numbers honoring the optional compatibility mode.
     * <p>
     * Legacy mode intentionally preserves json-lib 2.x coercion behavior that
     * users observed with commons-lang 2.6 number parsing rules. Non-legacy
     * mode delegates directly to commons-lang3 NumberUtils.
     * Compatibility mode is controlled by
     * {@link #LEGACY_NUMBER_COERCION_PROPERTY} (default {@code true}).
     *
     * @param str number token text
     *
     * @return a parsed {@link Number}
     *
     * @throws NumberFormatException if the token is malformed
     */
    private static Number createNumber(String str) {
        if (!isLegacyNumberCoercionEnabled()) {
            return NumberUtils.createNumber(str);
        }

        char lastChar = str.charAt(str.length() - 1);
        boolean requestType = !Character.isDigit(lastChar) && lastChar != '.';
        int decPos = str.indexOf('.');
        // Classic commons-lang 2.x trick: indexOf() returns -1 when absent, so
        // when exactly one of 'e'/'E' exists this resolves to its index.
        // If both appear (malformed input), the computed position is invalid.
        int expPos = str.indexOf('e') + str.indexOf('E') + 1;

        if (!requestType && decPos < 0 && expPos < 0) {
            return NumberUtils.createNumber(str);
        }

        return parseFloatingPoint(str, lastChar, requestType, decPos, expPos);
    }

    private static Number parseFloatingPoint(String str, char lastChar, boolean requestType, int decPos, int expPos) {
        String mant = getMantissaForFloatingPoint(str, requestType, decPos, expPos);

        if (requestType) {
            String exp = expPos > -1 && expPos < str.length() - 1 ? str.substring(expPos + 1, str.length() - 1) : null;
            String numeric = str.substring(0, str.length() - 1);
            boolean allZeros = isAllZeros(mant) && isAllZeros(exp);
            switch (lastChar) {
                case 'f':
                case 'F':
                    try {
                        Float f = NumberUtils.createFloat(numeric);
                        if (!(f.isInfinite() || (f.floatValue() == 0.0F && !allZeros))) {
                            return f;
                        }
                    } catch (NumberFormatException ignored) {
                        // ignore the bad number
                    }
                    // fall through
                case 'd':
                case 'D':
                    try {
                        Double d = NumberUtils.createDouble(numeric);
                        if (!(d.isInfinite() || (d.doubleValue() == 0.0D && !allZeros))) {
                            return d;
                        }
                    } catch (NumberFormatException ignored) {
                        // ignore the bad number
                    }
                    return NumberUtils.createBigDecimal(numeric);
                default:
                    return NumberUtils.createNumber(str);
            }
        }

        String exp = expPos > -1 && expPos < str.length() - 1 ? str.substring(expPos + 1) : null;
        boolean allZeros = isAllZeros(mant) && isAllZeros(exp);
        try {
            Float f = NumberUtils.createFloat(str);
            if (!(f.isInfinite() || (f.floatValue() == 0.0F && !allZeros))) {
                return f;
            }
        } catch (NumberFormatException ignored) {
            // ignore the bad number
        }
        try {
            Double d = NumberUtils.createDouble(str);
            if (!(d.isInfinite() || (d.doubleValue() == 0.0D && !allZeros))) {
                return d;
            }
        } catch (NumberFormatException ignored) {
            // ignore the bad number
        }
        return NumberUtils.createBigDecimal(str);
    }

    private static String getMantissaForFloatingPoint(String str, boolean requestType, int decPos, int expPos) {
        if (decPos > -1) {
            if (expPos > -1) {
                if (expPos < decPos || expPos > str.length()) {
                    throw new NumberFormatException(str + " is not a valid number.");
                }
            }
            return getMantissa(str, decPos);
        }

        if (expPos > -1) {
            if (expPos > str.length()) {
                throw new NumberFormatException(str + " is not a valid number.");
            }
            return getMantissa(str, expPos);
        }
        return getMantissa(str, requestType ? str.length() - 1 : str.length());
    }

    private static String getMantissa(String str, int stopPos) {
        char firstChar = str.charAt(0);
        boolean hasSign = firstChar == '-' || firstChar == '+';
        if (str.length() <= (hasSign ? 1 : 0) || str.length() < stopPos) {
            throw new NumberFormatException(str + " is not a valid number.");
        }
        return hasSign ? str.substring(1, stopPos) : str.substring(0, stopPos);
    }

    private static boolean isAllZeros(String str) {
        if (str == null) {
            return true;
        }
        for (int i = str.length() - 1; i >= 0; i--) {
            if (str.charAt(i) != '0') {
                return false;
            }
        }
        return str.length() > 0;
    }

    /**
     * Defaults to true for backward compatibility with json-lib 2.x numeric
     * coercion behavior.
     */
    private static boolean isLegacyNumberCoercionEnabled() {
        return legacyNumberCoercionEnabled;
    }

    /**
     * Reloads the numeric compatibility flag from the current system property
     * value. This is mainly useful in tests that toggle the property at
     * runtime.
     */
    public static void reloadLegacyNumberCoercionCompatibility() {
        legacyNumberCoercionEnabled = Boolean.parseBoolean(System.getProperty(
            LEGACY_NUMBER_COERCION_PROPERTY,
            "true"));
    }
}
