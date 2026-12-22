package org.kordamp.json.xml;

import org.junit.Test;
import org.kordamp.json.JSON;
import org.kordamp.json.JSONException;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class TestXMLSerializerXxe {
    private static final String MAX_DEPTH = XMLSerializer.MAX_DEPTH_PROPERTY;

    @Test
    public void doctypeIsRejectedByDefault() {
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY e \"v\">]><r>&e;</r>";
        try {
            new XMLSerializer().read(xml);
            fail("expected JSONException");
        } catch (JSONException expected) {
            // ok
        }
    }

    @Test
    public void externalFileEntityIsRejectedOrNotExpanded() throws Exception {
        File f = File.createTempFile("xxe", ".txt");
        f.deleteOnExit();
        try (Writer w = new FileWriter(f)) {
            w.write("TOPSECRET");
        }
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY e SYSTEM \"" + f.toURI() + "\">]><r>&e;</r>";
        try {
            JSON json = new XMLSerializer().read(xml);
            fail("expected JSONException but got " + json);
        } catch (JSONException expected) {
            // ok
        }
    }

    @Test
    public void externalEntityNotExpandedEvenWhenDoctypeAllowed() throws Exception {
        File f = File.createTempFile("xxe", ".txt");
        f.deleteOnExit();
        try (Writer w = new FileWriter(f)) {
            w.write("TOPSECRET");
        }
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY e SYSTEM \"" + f.toURI() + "\">]><r>&e;</r>";
        String old = System.getProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY);
        System.setProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY, "true");
        try {
            String out;
            try {
                JSON json = new XMLSerializer().read(xml);
                out = String.valueOf(json);
            } catch (JSONException e) {
                out = "";
            }
            assertTrue("file content leaked: " + out, !out.contains("TOPSECRET"));
        } finally {
            if (old == null) System.clearProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY);
            else System.setProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY, old);
        }
    }

    @Test
    public void plainXmlStillParses() {
        assertNotNull(new XMLSerializer().read("<o><a>1</a><b xmlns:x=\"urn:x\"><x:c>2</x:c></b></o>"));
    }

    @Test
    public void namespacesAndAttributesAreKeptInOutput() {
        String xml = "<o xmlns=\"urn:d\"><x:a xmlns:x=\"urn:x\" x:attr=\"v\">1</x:a></o>";
        String out = String.valueOf(new XMLSerializer().read(xml));
        assertTrue("missing default namespace: " + out, out.contains("\"@xmlns\":\"urn:d\""));
        assertTrue("missing prefixed namespace: " + out, out.contains("urn:x"));
        assertTrue("missing attribute value: " + out, out.contains("\"v\""));
    }

    @Test
    public void nestingOf500ParsesWithDefaultLimit() {
        System.clearProperty(MAX_DEPTH);
        try {
            assertNotNull(new XMLSerializer().read(nested(500)));
        } finally {
            System.clearProperty(MAX_DEPTH);
        }
    }

    @Test
    public void nestingAtLimitParsesAndLimitPlusOneThrows() {
        System.setProperty(MAX_DEPTH, "50");
        try {
            assertNotNull(new XMLSerializer().read(nested(50)));
            try {
                new XMLSerializer().read(nested(51));
                fail("expected JSONException for nesting above the limit");
            } catch (JSONException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("Maximum XML nesting depth exceeded"));
            }
        } finally {
            System.clearProperty(MAX_DEPTH);
        }
    }

    @Test
    public void deepNestingThrowsJSONExceptionNotStackOverflow() {
        System.clearProperty(MAX_DEPTH);
        try {
            new XMLSerializer().read(nested(3000));
            fail("expected JSONException for 3000 nested elements");
        } catch (JSONException expected) {
            // ok: no StackOverflowError escaped
        } finally {
            System.clearProperty(MAX_DEPTH);
        }
    }

    @Test(timeout = 20000)
    public void doctypeAllowedStillExpandsInternalEntity() {
        String old = System.getProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY);
        System.setProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY, "true");
        try {
            String xml = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY e \"ENTV\">]><r><c>&e;</c></r>";
            String out = String.valueOf(new XMLSerializer().read(xml));
            assertTrue("internal entity not expanded: " + out, out.contains("ENTV"));
        } finally {
            restoreDoctypeProperty(old);
            System.clearProperty(MAX_DEPTH);
        }
    }

    @Test(timeout = 20000)
    public void doctypeAllowedDoesNotLeakExternalFileEntity() throws Exception {
        File f = File.createTempFile("xxe", ".txt");
        f.deleteOnExit();
        try (Writer w = new FileWriter(f)) {
            w.write("TOPSECRET");
        }
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY e SYSTEM \"" + f.toURI() + "\">]><r><c>&e;</c></r>";
        String old = System.getProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY);
        System.setProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY, "true");
        try {
            String out;
            try {
                out = String.valueOf(new XMLSerializer().read(xml));
            } catch (JSONException e) {
                out = "";
            }
            assertTrue("file content leaked: " + out, !out.contains("TOPSECRET"));
        } finally {
            restoreDoctypeProperty(old);
            System.clearProperty(MAX_DEPTH);
        }
    }

    @Test(timeout = 20000)
    public void doctypeAllowedDoesNotFetchExternalDtd() throws Exception {
        String old = System.getProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY);
        System.setProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY, "true");
        try {
            final AtomicBoolean fetched = new AtomicBoolean();
            try (final ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                Thread accept = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try (Socket client = server.accept()) {
                            fetched.set(true);
                        } catch (IOException e) {
                            // the server socket was closed without any connection
                        }
                    }
                });
                accept.start();
                String xml = "<?xml version=\"1.0\"?><!DOCTYPE r SYSTEM \"http://127.0.0.1:"
                    + server.getLocalPort() + "/x.dtd\"><r><c>x</c></r>";
                try {
                    new XMLSerializer().read(xml);
                } catch (JSONException e) {
                    // rejecting the document is fine, fetching the DTD is not
                }
                accept.join(500);
                assertFalse("the external DTD was fetched", fetched.get());
            }
        } finally {
            restoreDoctypeProperty(old);
            System.clearProperty(MAX_DEPTH);
        }
    }

    @Test
    public void defaultDepthLimitIsExactly512() {
        System.clearProperty(MAX_DEPTH);
        assertNotNull(new XMLSerializer().read(nested(512)));
        assertDepthRejected(nested(513));
    }

    @Test
    public void depthPropertyIsClampedToThousand() throws Throwable {
        System.setProperty(MAX_DEPTH, "100000");
        try {
            onLargeStack(new Runnable() {
                @Override
                public void run() {
                    assertNotNull(new XMLSerializer().read(nested(1000)));
                    assertDepthRejected(nested(1001));
                }
            });
        } finally {
            System.clearProperty(MAX_DEPTH);
        }
    }

    @Test
    public void stackOverflowIsReportedAsJSONException() throws Throwable {
        new XMLSerializer().read(nested(3));
        final Throwable[] failure = new Throwable[1];
        Thread t = new Thread(null, new Runnable() {
            @Override
            public void run() {
                try {
                    new XMLSerializer().read(nested(500));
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

    /** The old code, which copied each child once per level, needed about 16 seconds here. */
    @Test(timeout = 60000)
    public void manyDeepSiblingChainsAreNotCopiedPerLevel() throws Throwable {
        System.clearProperty(MAX_DEPTH);
        StringBuilder sb = new StringBuilder("<r>");
        for (int i = 0; i < 10; i++) {
            sb.append(nested(510));
        }
        final String xml = sb.append("</r>").toString();
        onLargeStack(new Runnable() {
            @Override
            public void run() {
                long start = System.nanoTime();
                new XMLSerializer().read(xml);
                long ms = (System.nanoTime() - start) / 1000000;
                assertTrue("read took " + ms + " ms", ms < 6000);
            }
        });
    }

    @Test
    public void excludedKeysAreStillDroppedFromNestedElements() {
        String out = String.valueOf(new XMLSerializer().read(
            "<r><a><class>x</class><b>1</b></a><c><metaClass>y</metaClass></c><c><d>2</d></c></r>"));
        assertEquals("{\"a\":{\"b\":\"1\"},\"c\":[{},{\"d\":\"2\"}]}", out);
    }

    @Test
    public void repeatedSiblingsKeepOrderWhenAccumulated() {
        String out = String.valueOf(new XMLSerializer().read(
            "<r><a><x>1</x></a><b>2</b><a>3</a><a><y>4</y></a></r>"));
        assertEquals("{\"a\":[{\"x\":\"1\"},\"3\",{\"y\":\"4\"}],\"b\":\"2\"}", out);
    }

    private static void assertDepthRejected(String xml) {
        try {
            new XMLSerializer().read(xml);
            fail("expected JSONException");
        } catch (JSONException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("Maximum XML nesting depth exceeded"));
        }
    }

    private static void onLargeStack(final Runnable body) throws Throwable {
        final Throwable[] failure = new Throwable[1];
        Thread t = new Thread(null, new Runnable() {
            @Override
            public void run() {
                try {
                    body.run();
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

    private static void restoreDoctypeProperty(String old) {
        if (old == null) System.clearProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY);
        else System.setProperty(XMLSerializer.ALLOW_DOCTYPE_PROPERTY, old);
    }

    private static String nested(int depth) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; i++) {
            sb.append("<a>");
        }
        sb.append("x");
        for (int i = 0; i < depth; i++) {
            sb.append("</a>");
        }
        return sb.toString();
    }
}
