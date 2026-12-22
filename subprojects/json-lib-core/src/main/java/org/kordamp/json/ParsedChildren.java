/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.kordamp.json;

import java.util.Iterator;

/**
 * Internal support for the converters shipped with this library, not part of the public API.
 * <p>
 * {@code element()} and {@code accumulate()} deep-copy a JSONObject or JSONArray value. A converter
 * that builds a tree bottom-up would copy every subtree once per nesting level, so it attaches the
 * children it has just created through this class instead. A child passed here must not be shared
 * with other code.
 */
public final class ParsedChildren {
    private ParsedChildren() {
    }

    /** Appends a value to an array, without copying it if it is a JSONObject or JSONArray. */
    public static void append(JSONArray target, Object value) {
        if (isContainer(value)) {
            target.addParsedChild(prepare(value));
        } else {
            target.element(value);
        }
    }

    /** Same as {@code target.accumulate(key, value)}, without copying containers. */
    public static void accumulate(JSONObject target, String key, Object value) {
        Object current = target.has(key) ? target.opt(key) : null;
        if (current == null) {
            if (isContainer(value)) {
                target.putParsedChild(key, prepare(value), new JsonConfig());
            } else {
                target.element(key, value);
            }
        } else if (current instanceof JSONArray) {
            append((JSONArray) current, value);
        } else if (isContainer(current) || isContainer(value)) {
            JSONArray merged = new JSONArray();
            append(merged, current);
            append(merged, value);
            target.replaceParsedChild(key, merged);
        } else {
            target.accumulate(key, value);
        }
    }

    private static boolean isContainer(Object value) {
        return value instanceof JSONArray
            || (value instanceof JSONObject && !((JSONObject) value).isNullObject());
    }

    /**
     * Applies to the child itself what copying it used to do: excluded keys are dropped and nested
     * arrays lose their expandElements flag. Deeper levels were handled when they were attached.
     */
    private static Object prepare(Object child) {
        if (child instanceof JSONObject) {
            JSONObject object = (JSONObject) child;
            for (Object excluded : new JsonConfig().getMergedExcludes()) {
                object.remove(excluded);
            }
            for (Iterator values = object.values().iterator(); values.hasNext(); ) {
                collapse(values.next());
            }
        } else {
            collapse(child);
            for (Iterator values = ((JSONArray) child).iterator(); values.hasNext(); ) {
                collapse(values.next());
            }
        }
        return child;
    }

    private static void collapse(Object value) {
        if (value instanceof JSONArray) {
            ((JSONArray) value).setExpandElements(false);
        }
    }
}
