package com.vision.app;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * The real transport: one plain HTTP GET per call, no retries and no resume.
 *
 * A response must be 200 and the final URL after redirects must keep the scheme that
 * was requested, so a redirect cannot downgrade an https download to plain http. A
 * host change is allowed because pinned model URLs commonly redirect to a CDN.
 * Timeouts are set on both connect and read so a stalled transfer cannot hang a
 * background job forever.
 *
 * Nothing in the app constructs this class yet.
 */
public final class HttpModelTransport implements ModelDownload.Transport {
    public static final int CONNECT_TIMEOUT_MILLIS = 15_000;
    public static final int READ_TIMEOUT_MILLIS = 30_000;
    public static final String USER_AGENT = "Vision";

    /** Opens and configures one connection. A seam so the rules can be tested. */
    interface ConnectionFactory {
        HttpURLConnection open(URL target) throws IOException;
    }

    private static final ConnectionFactory DEFAULT_FACTORY = new ConnectionFactory() {
        @Override public HttpURLConnection open(URL target) throws IOException {
            return configure((HttpURLConnection) target.openConnection());
        }
    };

    /** The settings every download uses. Package-private so a test can assert them. */
    static HttpURLConnection configure(HttpURLConnection connection) {
        connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
        connection.setReadTimeout(READ_TIMEOUT_MILLIS);
        connection.setInstanceFollowRedirects(true);
        connection.setUseCaches(false);
        connection.setRequestProperty("User-Agent", USER_AGENT);
        return connection;
    }

    private final ConnectionFactory factory;

    public HttpModelTransport() {
        this(DEFAULT_FACTORY);
    }

    HttpModelTransport(ConnectionFactory factory) {
        if (factory == null) throw new IllegalArgumentException("connection factory is null");
        this.factory = factory;
    }

    @Override public InputStream open(String url) throws IOException {
        if (url == null) throw new IllegalArgumentException("download URL is null");
        URL target = new URL(url);
        HttpURLConnection connection = factory.open(target);
        int status;
        try {
            status = connection.getResponseCode();
        } catch (IOException e) {
            connection.disconnect();
            throw new IOException("download failed for " + target.getHost() + ": " + e.getMessage(), e);
        }
        if (status != HttpURLConnection.HTTP_OK) {
            connection.disconnect();
            throw new IOException("download failed with HTTP " + status + " for " + target.getHost());
        }
        if (!isAcceptable(target.getProtocol(), connection.getURL())) {
            connection.disconnect();
            throw new IOException("download was redirected to a different scheme than the one requested");
        }
        try {
            return connection.getInputStream();
        } catch (IOException e) {
            connection.disconnect();
            throw new IOException("download body could not be read: " + e.getMessage(), e);
        }
    }

    /** The final URL must keep the requested scheme; the host may change. */
    static boolean isAcceptable(String requestedScheme, URL finalUrl) {
        return requestedScheme != null && finalUrl != null
                && requestedScheme.equalsIgnoreCase(finalUrl.getProtocol());
    }
}
