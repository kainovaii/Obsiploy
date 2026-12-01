package fr.kainovaii.obsideploy.app.deployment.npm;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal client for the Nginx Proxy Manager API (unofficial, see the "Nginx Proxy Manager" Postman collection).
 * Configuration (environment): NPM_URL (e.g. http://192.168.20.10:81), NPM_EMAIL, NPM_PASSWORD,
 * NPM_FORWARD_HOST (address of THIS machine as seen from NPM). Disabled when one of them is missing.
 */
public final class NpmClient
{
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)   // no h2c upgrade attempt on plain http
            .connectTimeout(Duration.ofSeconds(5)).build();
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration ACME_TIMEOUT = Duration.ofSeconds(60);

    private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*(\\d+)");
    private static final Pattern MESSAGE = Pattern.compile("\"message\"\\s*:\\s*\"([^\"]*)\"");

    private NpmClient() {}

    public static boolean configured()
    {
        return !env("NPM_URL").isEmpty() && !env("NPM_EMAIL").isEmpty()
                && !env("NPM_PASSWORD").isEmpty() && !env("NPM_FORWARD_HOST").isEmpty();
    }

    /** Creates a plain HTTP proxy host domain -> NPM_FORWARD_HOST:port. Returns its NPM id. */
    public static long createProxyHost(String domain, int port) throws Exception
    {
        return createProxyHost(domain, port, 0L, false);
    }

    /** Creates a proxy host domain -> NPM_FORWARD_HOST:port with an optional SSL certificate. Returns its NPM id. */
    public static long createProxyHost(String domain, int port, long certificateId, boolean ssl) throws Exception
    {
        String body = call("POST", "/api/nginx/proxy-hosts", hostJson(domain, port, certificateId, ssl), DEFAULT_TIMEOUT);
        Matcher m = ID.matcher(body);
        if (!m.find()) throw new IllegalStateException("NPM answered without an id");
        return Long.parseLong(m.group(1));
    }

    /** Updates a proxy host in plain HTTP mode. Returns false when it no longer exists in NPM (404). */
    public static boolean updateProxyHost(long id, String domain, int port) throws Exception
    {
        return updateProxyHost(id, domain, port, 0L, false);
    }

    /** Updates a proxy host with an optional SSL certificate. Returns false when it no longer exists in NPM (404). */
    public static boolean updateProxyHost(long id, String domain, int port, long certificateId, boolean ssl) throws Exception
    {
        try
        {
            call("PUT", "/api/nginx/proxy-hosts/" + id, hostJson(domain, port, certificateId, ssl), DEFAULT_TIMEOUT);
            return true;
        }
        catch (NotFound e)
        {
            return false;
        }
    }

    /** Deletes a proxy host. An already missing host (404) is fine. */
    public static void deleteProxyHost(long id) throws Exception
    {
        try { call("DELETE", "/api/nginx/proxy-hosts/" + id, null, DEFAULT_TIMEOUT); }
        catch (NotFound ignored) {}
    }

    /**
     * Runs NPM's HTTP reachability test for the given domain before requesting a Let's Encrypt certificate.
     */
    public static String testHttpChallenge(String domain) throws Exception
    {
        String payload = "{\"domains\":[\"" + esc(domain) + "\"]}";
        return call("POST", "/api/nginx/certificates/test-http", payload, DEFAULT_TIMEOUT);
    }

    /**
     * Requests a new Let's Encrypt certificate via HTTP-01 challenge and returns the created certificate id.
     */
    public static long requestLetsEncryptCertificate(String domain, String letsEncryptEmail) throws Exception
    {
        String payload = "{"
                + "\"domain_names\":[\"" + esc(domain) + "\"],"
                + "\"provider\":\"letsencrypt\","
                + "\"meta\":{}"
                + "}";

        String body = call("POST", "/api/nginx/certificates", payload, ACME_TIMEOUT);
        Matcher m = ID.matcher(body);
        if (!m.find()) throw new IllegalStateException("NPM certificate response without an id");
        return Long.parseLong(m.group(1));
    }

    /** Deletes an SSL certificate by id (useful for rollback if proxy host binding fails). */
    public static void deleteCertificate(long certificateId) throws Exception
    {
        try { call("DELETE", "/api/nginx/certificates/" + certificateId, null, DEFAULT_TIMEOUT); }
        catch (NotFound ignored) {}
    }

    // ───────────────────────── internals ─────────────────────────

    private static String hostJson(String domain, int port, long certificateId, boolean ssl)
    {
        boolean useSsl = ssl && certificateId > 0;
        long certId = useSsl ? certificateId : 0L;

        // domain is validated by the caller (letters, digits, dots, dashes only)
        return "{\"domain_names\":[\"" + esc(domain) + "\"],"
                + "\"forward_scheme\":\"http\","
                + "\"forward_host\":\"" + esc(env("NPM_FORWARD_HOST")) + "\","
                + "\"forward_port\":" + port + ","
                + "\"access_list_id\":0,\"certificate_id\":" + certId + ","
                + "\"ssl_forced\":" + useSsl + ",\"hsts_enabled\":false,\"hsts_subdomains\":false,\"http2_support\":" + useSsl + ","
                + "\"block_exploits\":true,\"caching_enabled\":false,\"allow_websocket_upgrade\":true,"
                + "\"advanced_config\":\"\",\"meta\":{},\"locations\":[]}";
    }

    private static String token() throws Exception
    {
        String json = "{\"identity\":\"" + esc(env("NPM_EMAIL")) + "\",\"secret\":\"" + esc(env("NPM_PASSWORD")) + "\"}";
        HttpResponse<String> r = send(builder("/api/tokens", DEFAULT_TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build());
        if (r.statusCode() / 100 != 2) throw new IllegalStateException("NPM login failed (" + r.statusCode() + "): " + message(r.body()));
        Matcher m = TOKEN.matcher(r.body());
        if (!m.find()) throw new IllegalStateException("NPM login: no token in the answer");
        return m.group(1);
    }

    private static String call(String method, String path, String json, Duration timeout) throws Exception
    {
        HttpRequest.Builder b = builder(path, timeout).header("Authorization", "Bearer " + token());
        if (json != null) b.header("Content-Type", "application/json");
        b.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));

        HttpResponse<String> r = send(b.build());
        if (r.statusCode() == 404) throw new NotFound();
        if (r.statusCode() / 100 != 2) throw new IllegalStateException("NPM " + method + " " + path + " (" + r.statusCode() + "): " + message(r.body()));
        return r.body();
    }

    private static HttpRequest.Builder builder(String path, Duration timeout)
    {
        String base = env("NPM_URL").replaceAll("/+$", "");
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout);
    }

    private static HttpResponse<String> send(HttpRequest req) throws Exception
    {
        return HTTP.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static String message(String body)
    {
        Matcher m = MESSAGE.matcher(body == null ? "" : body);
        return m.find() ? m.group(1) : "no details";
    }

    private static String esc(String s)
    {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String env(String key)
    {
        return fr.kainovaii.obsideploy.app.deployment.EnvConfig.get(key);
    }

    private static final class NotFound extends Exception
    {
        NotFound() { super("404 not found: check NPM_URL (admin interface address, e.g. http://192.168.20.10:81) and that the resource id still exists"); }
    }
}