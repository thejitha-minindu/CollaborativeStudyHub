package com.studyhub.concurrent;

import com.studyhub.common.NetworkConfig;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * [MEMBER 5: Multithreading & URL/HTTP Networking]
 * Asynchronous worker resolving URL syntax, DNS InetAddress, HTTP connection,
 * and parsing HTML titles for live chat link preview cards.
 */
public class LinkPreviewCallable implements Callable<LinkPreview> {

    private static final Pattern TITLE_PATTERN = Pattern.compile("<title\\b[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final int MAX_REDIRECTS = 3;
    private static final int MAX_HTML_CHARS = 32_768;
    private final String rawUrl;

    public LinkPreviewCallable(String rawUrl) {
        this.rawUrl = rawUrl != null ? rawUrl.trim() : "";
    }

    private static boolean isBlockedAddress(InetAddress addr) {
        return addr == null
            || addr.isAnyLocalAddress()
            || addr.isLoopbackAddress()
            || addr.isLinkLocalAddress()
            || addr.isSiteLocalAddress()
            || addr.isMulticastAddress();
    }

    @Override
    public LinkPreview call() {
        long startTime = System.currentTimeMillis();
        String hostIp = "UNKNOWN";
        String currentUrl = rawUrl;

        for (int redirectCount = 0; redirectCount <= MAX_REDIRECTS; redirectCount++) {
            // Step 1: URI syntax & scheme validation
            URI uri;
            try {
                uri = new URI(currentUrl);
                String scheme = uri.getScheme();
                if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                    return LinkPreview.fallback(rawUrl, hostIp, "Unsupported URL scheme");
                }
                if (uri.getHost() == null) {
                    return LinkPreview.fallback(rawUrl, hostIp, "Malformed URI / Missing Host");
                }
            } catch (URISyntaxException e) {
                return LinkPreview.fallback(rawUrl, hostIp, "URI Syntax Error: " + e.getMessage());
            }

            // Step 2: URL conversion
            URL url;
            try {
                url = uri.toURL();
            } catch (MalformedURLException e) {
                return LinkPreview.fallback(rawUrl, hostIp, "Malformed URL: " + e.getMessage());
            }

            // Step 3: DNS resolution + SSRF private/local address guard
            try {
                InetAddress address = InetAddress.getByName(url.getHost());
                hostIp = address.getHostAddress();
                if (isBlockedAddress(address)) {
                    return LinkPreview.fallback(rawUrl, hostIp, "Blocked private/local address");
                }
            } catch (UnknownHostException e) {
                return LinkPreview.fallback(rawUrl, hostIp, "DNS Unknown Host");
            } catch (Exception e) {
                return LinkPreview.fallback(rawUrl, hostIp, "DNS Lookup Failed: " + e.getMessage());
            }

            // Step 4: HTTP connection (manual redirect handling to re-verify SSRF rules)
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(NetworkConfig.HTTP_CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(NetworkConfig.HTTP_READ_TIMEOUT_MS);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", "StudyHub-LinkPreview/1.0 (Java JDK)");
                connection.setRequestProperty("Accept", "text/html,application/xhtml+xml");

                int statusCode = connection.getResponseCode();
                if ((statusCode == 301 || statusCode == 302 || statusCode == 303 || statusCode == 307 || statusCode == 308)
                        && redirectCount < MAX_REDIRECTS) {
                    String location = connection.getHeaderField("Location");
                    if (location != null && !location.isBlank()) {
                        currentUrl = uri.resolve(location.trim()).toString();
                        continue;
                    }
                }

                long latencyMs = System.currentTimeMillis() - startTime;
                String title = extractTitle(connection);
                if (title == null || title.isEmpty()) {
                    title = uri.getHost() + " (HTTP " + statusCode + ")";
                }

                return new LinkPreview(rawUrl, hostIp, statusCode, title, latencyMs, statusCode >= 200 && statusCode < 400);

            } catch (java.net.SocketTimeoutException e) {
                long latencyMs = System.currentTimeMillis() - startTime;
                return new LinkPreview(rawUrl, hostIp, 0, "OFFLINE / TIMEOUT (" + latencyMs + "ms)", latencyMs, false);
            } catch (Exception e) {
                long latencyMs = System.currentTimeMillis() - startTime;
                return new LinkPreview(rawUrl, hostIp, 0, "OFFLINE (" + e.getClass().getSimpleName() + ")", latencyMs, false);
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        return LinkPreview.fallback(rawUrl, hostIp, "Too many redirects");
    }

    private String extractTitle(HttpURLConnection connection) {
        try {
            InputStream stream = connection.getInputStream();
            if (stream == null) return null;

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder(4096);
                char[] buf = new char[4096];
                int total = 0;
                int read;
                while (total < MAX_HTML_CHARS && (read = reader.read(buf, 0, Math.min(buf.length, MAX_HTML_CHARS - total))) != -1) {
                    sb.append(buf, 0, read);
                    total += read;
                    if (sb.indexOf("</title>") >= 0 || sb.indexOf("</TITLE>") >= 0) {
                        break;
                    }
                }
                Matcher matcher = TITLE_PATTERN.matcher(sb.toString());
                if (matcher.find()) {
                    String rawTitle = matcher.group(1).trim().replaceAll("\\s+", " ");
                    return decodeHtmlEntities(rawTitle);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String decodeHtmlEntities(String text) {
        if (text == null || !text.contains("&")) return text;
        String result = text
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ");
        Matcher num = Pattern.compile("&#(\\d+);").matcher(result);
        StringBuffer sb = new StringBuffer();
        while (num.find()) {
            try {
                int code = Integer.parseInt(num.group(1));
                num.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(code))));
            } catch (Exception ignored) {
                num.appendReplacement(sb, num.group(0));
            }
        }
        num.appendTail(sb);
        return sb.toString();
    }
}
