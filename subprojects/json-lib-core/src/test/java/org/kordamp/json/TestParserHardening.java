package org.kordamp.json;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestRule;
import org.junit.runner.Description;
import org.junit.runners.model.Statement;
import org.kordamp.json.processors.JsonValueProcessor;
import org.kordamp.json.util.JsonEventListener;
import org.kordamp.json.util.JSONTokener;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Regression tests for parser hardening (nesting depth, quadratic copying,
 * numeric token limits).
 */
public class TestParserHardening {
    /**
     * Runs every test on a thread with a large stack. Parsing at depth 1000 needs
     * roughly 450 KB, so these tests would otherwise depend on the JVM's default
     * stack size (and fail with a StackOverflowError on a small one).
     */
    @Rule
    public final TestRule largeStack = new TestRule() {
        @Override
        public Statement apply(final Statement base, Description description) {
            return new Statement() {
                @Override
                public void evaluate() throws Throwable {
                    final Throwable[] failure = new Throwable[1];
                    Thread t = new Thread(null, new Runnable() {
                        @Override
                        public void run() {
                            try {
                                base.evaluate();
                            } catch (Throwable e) {
                                failure[0] = e;
                            }
                        }
                    }, "large-stack-test", 64L * 1024 * 1024);
                    t.start();
                    t.join();
                    if (failure[0] != null) {
                        throw failure[0];
                    }
                }
            };
        }
    };

    private static final String DEPTH_PROPERTY = "json.parser.maxDepth";
    private static final String NUMBER_LENGTH_PROPERTY = "json.parser.maxNumberLength";

    private static String nestedObjects(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append("{\"a\":");
        sb.append("1");
        for (int i = 0; i < n; i++) sb.append('}');
        return sb.toString();
    }

    private static String nestedArrays(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append('[');
        sb.append("1");
        for (int i = 0; i < n; i++) sb.append(']');
        return sb.toString();
    }

    /**
     * Alternates objects and arrays. When {@code startWithObject} is true the outermost
     * level is an object, otherwise an array. Level i is an object when
     * (i % 2 == 0) == startWithObject.
     */
    private static String mixedNesting(int n, boolean startWithObject) {
        StringBuilder open = new StringBuilder();
        StringBuilder close = new StringBuilder();
        boolean[] isObject = new boolean[n];
        for (int i = 0; i < n; i++) {
            isObject[i] = ((i % 2 == 0) == startWithObject);
            open.append(isObject[i] ? "{\"a\":" : "[");
        }
        open.append("1");
        for (int i = n - 1; i >= 0; i--) {
            close.append(isObject[i] ? '}' : ']');
        }
        return open.append(close).toString();
    }

    private static String digits(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append('1');
        return sb.toString();
    }

    private static void clearLimitProperties() {
        System.clearProperty(DEPTH_PROPERTY);
        System.clearProperty(NUMBER_LENGTH_PROPERTY);
    }

    private static void assertObjectParseFails(String json) {
        try {
            JSONObject.fromObject(json);
            fail("expected JSONException");
        } catch (JSONException expected) {
            // ok
        }
    }

    private static void assertArrayParseFails(String json) {
        try {
            JSONArray.fromObject(json);
            fail("expected JSONException");
        } catch (JSONException expected) {
            // ok
        }
    }

    private static void assertSerializerFails(String json) {
        try {
            JSONSerializer.toJSON(json);
            fail("expected JSONException");
        } catch (JSONException expected) {
            // ok
        }
    }

    @Test(expected = JSONException.class)
    public void deepObjectsAreRejected() {
        JSONObject.fromObject(nestedObjects(10000));
    }

    @Test(expected = JSONException.class)
    public void deepArraysAreRejected() {
        JSONArray.fromObject(nestedArrays(10000));
    }

    @Test(expected = JSONException.class)
    public void deepArraysAreRejectedViaSerializer() {
        JSONSerializer.toJSON(nestedArrays(50000));
    }

    @Test
    public void moderateNestingStillParses() {
        JSONObject o = JSONObject.fromObject(nestedObjects(100));
        JSONObject cur = o;
        for (int i = 1; i < 100; i++) cur = cur.getJSONObject("a");
        assertEquals(1, cur.getInt("a"));
        JSONArray.fromObject(nestedArrays(100));
    }

    @Test
    public void depthBoundaryIsExactly512ForObjectsArraysAndMixed() {
        // Default json.parser.maxDepth is 512: 512 levels parse, 513 are rejected.
        JSONObject.fromObject(nestedObjects(512));
        JSONArray.fromObject(nestedArrays(512));
        JSONSerializer.toJSON(mixedNesting(512, true));
        JSONSerializer.toJSON(mixedNesting(512, false));

        assertObjectParseFails(nestedObjects(513));
        assertArrayParseFails(nestedArrays(513));
        assertSerializerFails(mixedNesting(513, true));
        assertSerializerFails(mixedNesting(513, false));
    }

    /**
     * Uses ONE tokener for a failing parse followed by a successful parse. A failed
     * nextValue unwinds every enterNesting through its finally block, so the depth
     * counter must be back at 0. The source is "[[...600...]]|[1]": after the failure
     * the read position is inside the deep run, so skipPast("|") moves to the second
     * value, which must then parse on the same tokener.
     */
    @Test
    public void depthCounterIsRestoredOnSameTokenerAfterFailure() {
        JSONTokener tokener = new JSONTokener(nestedArrays(600) + "|[1]");
        try {
            tokener.nextValue();
            fail("expected JSONException");
        } catch (JSONException expected) {
            // ok
        }
        assertEquals(0, tokener.getNestingDepth());

        tokener.skipPast("|");
        Object second = tokener.nextValue();
        assertTrue("second value should be a JSONArray, was " + second, second instanceof JSONArray);
        assertEquals(1, ((JSONArray) second).getInt(0));
        assertEquals(0, tokener.getNestingDepth());
    }

    @Test
    public void parsedChildrenAreNotCopied() {
        // Each deep copy of a child fires the start event again, so the count shows any copying.
        final int[] started = new int[2];
        JsonConfig config = new JsonConfig();
        config.enableEventTriggering();
        config.addJsonEventListener(new JsonEventListener() {
            @Override
            public void onObjectStart() {
                started[0]++;
            }

            @Override
            public void onArrayStart() {
                started[1]++;
            }

            @Override
            public void onArrayEnd() {
            }

            @Override
            public void onObjectEnd() {
            }

            @Override
            public void onElementAdded(int index, Object element) {
            }

            @Override
            public void onPropertySet(String key, Object value, boolean accumulated) {
            }

            @Override
            public void onError(JSONException jsone) {
            }

            @Override
            public void onWarning(String warning) {
            }
        });

        JSONObject.fromObject(nestedObjects(100), config);
        assertEquals(100, started[0]);
        JSONArray.fromObject(nestedArrays(100), config);
        assertEquals(100, started[1]);
    }

    @Test
    public void stackOverflowIsReportedAsJSONException() throws Throwable {
        // warm up, so that no class gets initialised on the small stack
        JSONObject.fromObject("{\"a\":[{}]}");
        JSONArray.fromObject("[{}]");
        JSONSerializer.toJSON("[]");

        assertStackOverflowIsConverted(new Runnable() {
            @Override
            public void run() {
                JSONObject.fromObject(nestedObjects(500));
            }
        });
        assertStackOverflowIsConverted(new Runnable() {
            @Override
            public void run() {
                JSONArray.fromObject(nestedArrays(500));
            }
        });
    }

    @Test
    public void stackOverflowInToJsonLeavesNoFalseCycle() {
        // A chain of beans: with nested maps the overflow happens in hashCode(), before any
        // instance is tracked for cycle detection.
        Node deep = null;
        for (int i = 0; i < 200000; i++) {
            deep = new Node(deep);
        }
        // on a small stack of its own: the class-level rule provides a very large one
        final Node input = deep;
        final Throwable[] failures = new Throwable[2];
        Thread t = new Thread(null, new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < failures.length; i++) {
                    try {
                        JSONSerializer.toJSON(input);
                    } catch (Throwable e) {
                        failures[i] = e;
                    }
                }
            }
        }, "small-stack-cycle-test", 512 * 1024);
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        for (Throwable failure : failures) {
            assertTrue("expected JSONException, was " + failure, failure instanceof JSONException);
            assertTrue(failure.getMessage(), failure.getMessage().contains("stack overflow"));
        }
    }

    /** A bean with a constant hashCode, so that only the conversion itself recurses. */
    public static final class Node {
        private final Node next;

        Node(Node next) {
            this.next = next;
        }

        public Node getNext() {
            return next;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    private static void assertStackOverflowIsConverted(final Runnable parse) throws Throwable {
        final Throwable[] failure = new Throwable[1];
        Thread t = new Thread(null, new Runnable() {
            @Override
            public void run() {
                try {
                    parse.run();
                } catch (Throwable e) {
                    failure[0] = e;
                }
            }
        }, "tiny-stack-test", 160 * 1024);
        t.start();
        t.join();
        assertTrue("expected JSONException, was " + failure[0], failure[0] instanceof JSONException);
        assertTrue(failure[0].getMessage(), failure[0].getMessage().contains("stack overflow"));
    }

    @Test
    public void excludedKeysWithFunctionValuesAreDropped() {
        JSONArray a = JSONArray.fromObject("[{\"class\":function(){return 1;},\"b\":1}]");
        assertFalse(a.getJSONObject(0).has("class"));
        assertEquals(1, a.getJSONObject(0).getInt("b"));
    }

    @Test
    public void duplicateKeysWithNestedChildrenStillMerge() {
        JSONObject o = JSONObject.fromObject("{\"a\":{\"x\":1},\"a\":{\"x\":2},\"b\":[[1],[2]]}");
        JSONArray a = o.getJSONArray("a");
        assertEquals(2, a.size());
        assertEquals(2, a.getJSONObject(1).getInt("x"));
        assertEquals(2, o.getJSONArray("b").size());
    }

    @Test
    public void scalarThenObjectDuplicateKeyMergesToArray() {
        // Old semantics: scalar then object -> [1, {"b":2}]
        JSONObject o = JSONObject.fromObject("{\"a\":1,\"a\":{\"b\":2}}");
        JSONArray a = o.getJSONArray("a");
        assertEquals(2, a.size());
        assertEquals(1, a.getInt(0));
        assertEquals(2, a.getJSONObject(1).getInt("b"));
    }

    @Test
    public void arrayThenArrayDuplicateKeyMergesToNestedArray() {
        // Old semantics: array then array -> [1, [2]]
        JSONObject o = JSONObject.fromObject("{\"a\":[1],\"a\":[2]}");
        JSONArray a = o.getJSONArray("a");
        assertEquals(2, a.size());
        assertEquals(1, a.getInt(0));
        assertEquals(2, a.getJSONArray(1).getInt(0));
    }

    @Test
    public void functionLiteralsNestedInObjectsAndArraysStillParse() {
        JSONObject o = JSONObject.fromObject("{\"f\":function(){return 1;},\"n\":{\"g\":function(x){return x;}}}");
        assertTrue("expected JSONFunction, was " + o.get("f"), o.get("f") instanceof JSONFunction);
        assertTrue(o.getJSONObject("n").get("g") instanceof JSONFunction);

        JSONArray a = JSONArray.fromObject("[function(){return 1;},{\"a\":1}]");
        assertEquals(2, a.size());
        assertTrue("expected JSONFunction, was " + a.get(0), a.get(0) instanceof JSONFunction);
        assertTrue(a.get(1) instanceof JSONObject);
    }

    @Test
    public void nestedParseWithValueProcessorsRegisteredStillWorks() {
        final int[] calls = new int[1];
        JsonValueProcessor counting = new JsonValueProcessor() {
            public Object processArrayValue(Object value, JsonConfig jsonConfig) {
                calls[0]++;
                return value;
            }

            public Object processObjectValue(String key, Object value, JsonConfig jsonConfig) {
                calls[0]++;
                return value instanceof JSONArray ? "replaced" : value;
            }
        };
        JsonConfig config = new JsonConfig();
        config.registerJsonValueProcessor(JSONObject.class, counting);
        config.registerJsonValueProcessor(JSONArray.class, counting);

        JSONObject o = JSONObject.fromObject("{\"a\":{\"b\":[{\"c\":1}]}}", config);
        assertEquals("replaced", o.getJSONObject("a").getString("b"));
        assertTrue("value processor was never invoked", calls[0] > 0);
    }

    @Test
    public void maxDepthPropertyInvalidValuesFallBackToDefault() {
        try {
            String[] invalid = {"0", "-5", "abc"};
            for (String value : invalid) {
                System.setProperty(DEPTH_PROPERTY, value);
                JSONArray.fromObject(nestedArrays(512));
                assertArrayParseFails(nestedArrays(513));
                JSONObject.fromObject(nestedObjects(512));
                assertObjectParseFails(nestedObjects(513));
            }
        } finally {
            clearLimitProperties();
        }
    }

    @Test
    public void maxDepthPropertyIsHonouredWhenSmall() {
        try {
            System.setProperty(DEPTH_PROPERTY, "3");
            JSONArray.fromObject(nestedArrays(3));
            JSONObject.fromObject(nestedObjects(3));
            assertArrayParseFails(nestedArrays(4));
            assertObjectParseFails(nestedObjects(4));
        } finally {
            clearLimitProperties();
        }
    }

    @Test
    public void maxDepthPropertyIsClampedToThousand() {
        try {
            for (String value : new String[]{"99999999999", "5000"}) {
                System.setProperty(DEPTH_PROPERTY, value);
                JSONArray.fromObject(nestedArrays(1000));
                JSONObject.fromObject(nestedObjects(1000));
                assertArrayParseFails(nestedArrays(1001));
                assertObjectParseFails(nestedObjects(1001));
            }
        } finally {
            clearLimitProperties();
        }
    }

    @Test(expected = JSONException.class)
    public void hugeNumberTokenIsRejected() {
        StringBuilder sb = new StringBuilder("{\"n\":");
        for (int i = 0; i < 100000; i++) sb.append('9');
        sb.append('}');
        JSONObject.fromObject(sb.toString());
    }

    @Test(expected = JSONException.class)
    public void hugeNumberTokenInArrayIsRejected() {
        StringBuilder sb = new StringBuilder("[1");
        for (int i = 0; i < 100000; i++) sb.append('0');
        sb.append(']');
        JSONArray.fromObject(sb.toString());
    }

    @Test
    public void numberTokenLengthBoundaryIsExactly1000ByDefault() {
        JSONObject.fromObject("{\"n\":" + digits(1000) + "}");
        assertObjectParseFails("{\"n\":" + digits(1001) + "}");
        assertArrayParseFails("[" + digits(1001) + "]");
    }

    @Test
    public void leadingMinusCountsTowardNumberLength() {
        JSONObject.fromObject("{\"n\":-" + digits(999) + "}");
        assertObjectParseFails("{\"n\":-" + digits(1000) + "}");
    }

    @Test
    public void unquotedDigitLeadingKeyIsSubjectToNumberLength() {
        JSONObject.fromObject("{" + digits(1000) + ":1}");
        assertObjectParseFails("{" + digits(1001) + ":1}");
    }

    @Test
    public void maxNumberLengthPropertyIsHonouredWhenSmall() {
        try {
            System.setProperty(NUMBER_LENGTH_PROPERTY, "5");
            JSONArray a = JSONArray.fromObject("[12345]");
            assertEquals(1, a.size());
            assertArrayParseFails("[123456]");
        } finally {
            clearLimitProperties();
        }
    }

    @Test
    public void maxNumberLengthPropertyFallsBackToDefaultForInvalidValues() {
        try {
            for (String value : new String[]{"0", "-5", "abc"}) {
                System.setProperty(NUMBER_LENGTH_PROPERTY, value);
                JSONArray.fromObject("[" + digits(1000) + "]");
                assertArrayParseFails("[" + digits(1001) + "]");
            }
        } finally {
            clearLimitProperties();
        }
    }

    @Test
    public void maxNumberLengthPropertyIsClampedToOneMillion() {
        // The length check runs before number conversion, so the over-limit input
        // is rejected without building a 1,000,001-digit BigInteger.
        try {
            System.setProperty(NUMBER_LENGTH_PROPERTY, "99999999999");
            assertArrayParseFails("[" + digits(1000001) + "]");
        } finally {
            clearLimitProperties();
        }
    }

    @Test
    public void bigDecimalMagnitudeEdges() {
        // 1e9999: precision - scale = 1 + 9999 = 10000, accepted.
        JSONObject.fromObject("{\"n\":1e9999}");
        // 1e10000: precision - scale = 10001, rejected.
        assertObjectParseFails("{\"n\":1e10000}");
        // 1e-10000: scale = 10000, accepted.
        JSONObject.fromObject("{\"n\":1e-10000}");
        // 1e-10001: scale = 10001, rejected.
        assertObjectParseFails("{\"n\":1e-10001}");
    }

    @Test
    public void extremeExponentIsRejected() {
        assertObjectParseFails("{\"n\":1e999999999}");
    }

    @Test
    public void extremeNegativeExponentIsRejected() {
        assertObjectParseFails("{\"n\":1e-999999999}");
    }

    @Test
    public void ordinaryNumbersStillParse() {
        JSONObject o = JSONObject.fromObject("{\"i\":42,\"d\":1.5,\"e\":1e10,\"big\":123456789012345678901234567890,\"s\":\"x\"}");
        assertEquals(42, o.getInt("i"));
        assertEquals(1.5d, o.getDouble("d"), 0.0);
        assertEquals(1e10, o.getDouble("e"), 0.0);
        assertEquals(new java.math.BigInteger("123456789012345678901234567890"), o.get("big"));
    }

    @Test
    public void octalLegacyBehaviorUnchanged() {
        assertEquals(8, JSONObject.fromObject("{\"n\":010}").getInt("n"));
    }

    @Test
    public void toStringOfMaxSupportedDepthDoesNotOverflow() {
        JSONObject o = JSONObject.fromObject(nestedObjects(500));
        o.toString();
        o.toString(2);

        JSONArray a = JSONArray.fromObject(nestedArrays(500));
        a.toString();
        a.toString(2);
    }
}
