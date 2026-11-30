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
 * Only the proxy host is managed (HTTP, websockets on); SSL is set up in NPM.
 */
public final class NpmClient
{
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)   // no h2c upgrade attempt on plain http
            .connectTimeout(Duration.ofSeconds(5)).build();
    private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*(\\d+)");
    private static final Pattern MESSAGE = Pattern.compile("\"message\"\\s*:\\s*\"([^\"]*)\"");

    private NpmClient() {}

    public static boolean configured()
    {
        return !env("NPM_URL").isEmpty() && !env("NPM_EMAIL").isEmpty()
                && !env("NPM_PASSWORD").isEmpty() && !env("NPM_FORWARD_HOST").isEmpty();
    }

    /** Creates a proxy host domain -> NPM_FORWARD_HOST:port. Returns its NPM id. */
    public static long createProxyHost(String domain, int port) throws Exception
    {
        String body = call("POST", "/api/nginx/proxy-hosts", hostJson(domain, port));
        Matcher m = ID.matcher(body);
        if (!m.find()) throw new IllegalStateException("NPM answered without an id");
        return Long.parseLong(m.group(1));
    }

    /** Updates a proxy host. Returns false when it no longer exists in NPM (404), so the caller can recreate it. */
    public static boolean updateProxyHost(long id, String domain, int port) throws Exception
    {
        try { call("PUT", "/api/nginx/proxy-hosts/" + id, hostJson(domain, port)); return true; }
        catch (NotFound e) { return false; }
    }

    /** Deletes a proxy host. An already missing host (404) is fine. */
    public static void deleteProxyHost(long id) throws Exception
    {
        try { call("DELETE", "/api/nginx/proxy-hosts/" + id, null); }
        catch (NotFound ignored) {}
    }

    // ───────────────────────── internals ─────────────────────────

    private static String hostJson(String domain, int port)
    {
        // domain is validated by the caller (letters, digits, dots, dashes only)
        return "{\"domain_names\":[\"" + domain + "\"],"
                + "\"forward_scheme\":\"http\","
                + "\"forward_host\":\"" + esc(env("NPM_FORWARD_HOST")) + "\","
                + "\"forward_port\":" + port + ","
                + "\"access_list_id\":0,\"certificate_id\":0,"
                + "\"ssl_forced\":false,\"hsts_enabled\":false,\"hsts_subdomains\":false,\"http2_support\":false,"
                + "\"block_exploits\":true,\"caching_enabled\":false,\"allow_websocket_upgrade\":true,"
                + "\"advanced_config\":\"\",\"meta\":{},\"locations\":[]}";
    }

    private static String token() throws Exception
    {
        String json = "{\"identity\":\"" + esc(env("NPM_EMAIL")) + "\",\"secret\":\"" + esc(env("NPM_PASSWORD")) + "\"}";
        HttpResponse<String> r = send(builder("/api/tokens").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build());
        if (r.statusCode() / 100 != 2) throw new IllegalStateException("NPM login failed (" + r.statusCode() + "): " + message(r.body()));
        Matcher m = TOKEN.matcher(r.body());
        if (!m.find()) throw new IllegalStateException("NPM login: no token in the answer");
        return m.group(1);
    }

    private static String call(String method, String path, String json) throws Exception
    {
        HttpRequest.Builder b = builder(path).header("Authorization", "Bearer " + token());
        if (json != null) b.header("Content-Type", "application/json");
        b.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));

        HttpResponse<String> r = send(b.build());
        if (r.statusCode() == 404) throw new NotFound();
        if (r.statusCode() / 100 != 2) throw new IllegalStateException("NPM " + method + " " + path + " (" + r.statusCode() + "): " + message(r.body()));
        return r.body();
    }

    private static HttpRequest.Builder builder(String path)
    {
        String base = env("NPM_URL").replaceAll("/+$", "");
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15));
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
        NotFound() { super("404 not found: check NPM_URL (admin interface address, e.g. http://192.168.20.10:81) and that the host id still exists"); }
    }
}
