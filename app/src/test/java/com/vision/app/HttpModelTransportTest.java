package com.vision.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * The HTTP transport's rules, with a fake connection: configuration is applied, a
 * 200 body is handed back, a non-200 is reported, and a scheme-changing redirect is
 * refused. No socket and no network.
 */
public class HttpModelTransportTest {

    static byte[] body() {
        byte[] data = new byte[100_000];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i * 13);
        return data;
    }

    static final class FakeConnection extends HttpURLConnection {
        int status = 200;
        byte[] payload = body();
        URL finalUrl;
        IOException bodyFailure;
        boolean disconnected;
        Integer connectTimeout;
        Integer readTimeout;
        Boolean followRedirects;
        Boolean caches;
        String userAgent;

        FakeConnection(URL url) {
            super(url);
            finalUrl = url;
        }

        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() { }
        @Override public int getResponseCode() { return status; }
        @Override public URL getURL() { return finalUrl; }
        @Override public InputStream getInputStream() throws IOException {
            if (bodyFailure != null) throw bodyFailure;
            return new ByteArrayInputStream(payload);
        }
        @Override public void setConnectTimeout(int timeout) { connectTimeout = timeout; }
        @Override public void setReadTimeout(int timeout) { readTimeout = timeout; }
        @Override public void setInstanceFollowRedirects(boolean follow) { followRedirects = follow; }
        @Override public void setUseCaches(boolean use) { caches = use; }
        @Override public void setRequestProperty(String key, String value) {
            if ("User-Agent".equals(key)) userAgent = value;
        }
    }

    /** A transport whose only connection is the fake, and which records the URL asked for. */
    static final class FakeTransport implements HttpModelTransport.ConnectionFactory {
        final FakeConnection connection;
        URL requested;

        FakeTransport(FakeConnection connection) { this.connection = connection; }

        @Override public HttpURLConnection open(URL target) {
            requested = target;
            return connection;
        }

        HttpModelTransport transport() {
            return new HttpModelTransport(this);
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        return out.toByteArray();
    }

    @Test public void aBodyIsDeliveredByteForByte() throws Exception {
        URL url = new URL("https://huggingface.co/x/model.gguf");
        FakeConnection connection = new FakeConnection(url);
        FakeTransport transport = new FakeTransport(connection);
        try (InputStream in = transport.transport().open(url.toString())) {
            assertArrayEquals(body(), readAll(in));
        }
        assertEquals(url, transport.requested);
        assertFalse(connection.disconnected);
    }

    @Test public void theConnectionIsConfiguredBoundedAndUncached() throws Exception {
        URL url = new URL("https://huggingface.co/x/model.gguf");
        FakeConnection connection = new FakeConnection(url);
        HttpModelTransport.configure(connection);
        assertEquals(Integer.valueOf(HttpModelTransport.CONNECT_TIMEOUT_MILLIS), connection.connectTimeout);
        assertEquals(Integer.valueOf(HttpModelTransport.READ_TIMEOUT_MILLIS), connection.readTimeout);
        assertEquals(Boolean.TRUE, connection.followRedirects);
        assertEquals(Boolean.FALSE, connection.caches);
        assertEquals(HttpModelTransport.USER_AGENT, connection.userAgent);
    }

    @Test public void aNonOkStatusIsReportedAndTheConnectionIsClosed() throws Exception {
        URL url = new URL("https://huggingface.co/x/model.gguf");
        FakeConnection connection = new FakeConnection(url);
        connection.status = 404;
        try {
            new FakeTransport(connection).transport().open(url.toString());
            fail("a 404 must be reported");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("404"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("huggingface.co"));
        }
        assertTrue(connection.disconnected);
    }

    @Test public void aRedirectToAnotherSchemeIsRefused() throws Exception {
        URL url = new URL("https://huggingface.co/x/model.gguf");
        FakeConnection connection = new FakeConnection(url);
        connection.finalUrl = new URL("http://cdn.example.com/model.gguf");
        try {
            new FakeTransport(connection).transport().open(url.toString());
            fail("a downgraded redirect must be refused");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("scheme"));
        }
        assertTrue(connection.disconnected);
    }

    @Test public void aRedirectToAnotherHostIsAllowed() throws Exception {
        URL url = new URL("https://huggingface.co/x/model.gguf");
        FakeConnection connection = new FakeConnection(url);
        connection.finalUrl = new URL("https://cdn-lfs.huggingface.co/x/model.gguf");
        try (InputStream in = new FakeTransport(connection).transport().open(url.toString())) {
            assertArrayEquals(body(), readAll(in));
        }
    }

    @Test public void aBodyThatCannotBeReadIsReportedAndTheConnectionIsClosed() throws Exception {
        URL url = new URL("https://huggingface.co/x/model.gguf");
        FakeConnection connection = new FakeConnection(url);
        connection.bodyFailure = new IOException("socket closed");
        try {
            new FakeTransport(connection).transport().open(url.toString());
            fail("a failing body must be reported");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("socket closed"));
        }
        assertTrue(connection.disconnected);
    }

    @Test public void aNullUrlIsRefused() throws Exception {
        FakeConnection connection = new FakeConnection(new URL("https://huggingface.co/x/model.gguf"));
        try {
            new FakeTransport(connection).transport().open(null);
            fail("a null URL must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        } catch (IOException unexpected) {
            fail("a null URL should be refused before any connection");
        }
    }

    @Test public void theFinalUrlMustKeepTheRequestedScheme() throws Exception {
        assertTrue(HttpModelTransport.isAcceptable("https", new URL("https://cdn.example.com/model.gguf")));
        assertFalse("an https download must not land on plain http",
                HttpModelTransport.isAcceptable("https", new URL("http://cdn.example.com/model.gguf")));
        assertFalse(HttpModelTransport.isAcceptable("https", null));
        assertFalse(HttpModelTransport.isAcceptable(null, new URL("https://cdn.example.com/model.gguf")));
    }

    @Test public void timeoutsAreBounded() {
        assertEquals(15_000, HttpModelTransport.CONNECT_TIMEOUT_MILLIS);
        assertEquals(30_000, HttpModelTransport.READ_TIMEOUT_MILLIS);
        assertTrue(HttpModelTransport.CONNECT_TIMEOUT_MILLIS < HttpModelTransport.READ_TIMEOUT_MILLIS);
    }
}
