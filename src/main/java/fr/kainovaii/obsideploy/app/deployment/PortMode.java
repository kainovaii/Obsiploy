package fr.kainovaii.obsideploy.app.deployment;

import fr.kainovaii.obsideploy.app.deployment.docker.Docker;
import fr.kainovaii.obsideploy.app.models.App;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Default mode (ROUTE_MODE unset or "port"): no Caddy, no domain. Each container is published on a random free host port
 * and the UI links to http://HOST:PORT. HOST is PUBLIC_HOST if set, otherwise the host the browser used
 * to reach Obsiploy, otherwise "localhost".
 */
public final class PortMode
{
    private static final String MODE = envOr("ROUTE_MODE", "port");
    private static final boolean ENABLED = !("caddy".equalsIgnoreCase(MODE) || "network".equalsIgnoreCase(MODE));
    private static final int PORT_BASE = intEnv("PORT_BASE", 20000);
    /** Explicit host from the environment, or null: then the host the browser used is reused (see rememberHost). */
    private static final String PUBLIC_HOST = envOr("PUBLIC_HOST", null);
    private static volatile String seenHost = null;

    private PortMode() {}

    public static boolean enabled() { return ENABLED; }

    /** Stable host port for an app: PORT_BASE (default 20000) + app id. */
    public static int fixedPort(int appId) { return PORT_BASE + appId; }

    private static int intEnv(String key, int def)
    {
        try { return Integer.parseInt(EnvConfig.get(key)); }
        catch (Exception e) { return def; }
    }

    /** Host port published for this container on the local daemon, or null if unavailable. */
    public static String hostPort(String containerId, int internalPort)
    {
        return hostPort(Docker.local(), containerId, internalPort);
    }

    /** Same, for the node the app lives on. */
    public static String hostPort(App app, String containerId, int internalPort)
    {
        Docker d = NodeResolver.dockerOrNull(app);
        return d == null ? null : hostPort(d, containerId, internalPort);
    }

    public static String hostPort(Docker docker, String containerId, int internalPort)
    {
        if (containerId == null || containerId.isBlank()) return null;
        try
        {
            Process p = new ProcessBuilder(docker.cmd("port", containerId, internalPort + "/tcp"))
                    .redirectErrorStream(true).start();
            if (!p.waitFor(10, TimeUnit.SECONDS)) { p.destroyForcibly(); return null; }
            String first = new String(p.getInputStream().readAllBytes()).lines().findFirst().orElse("").trim();
            int idx = first.lastIndexOf(':');
            return (p.exitValue() == 0 && idx >= 0) ? first.substring(idx + 1) : null;
        }
        catch (Exception e) { return null; }
    }

    /**
     * Remembers the host the browser used to reach Obsiploy (used only when PUBLIC_HOST is not set).
     * Call it from a page controller / middleware: req.raw().getServerName() is the host without the port.
     */
    public static void rememberHost(spark.Request req)
    {
        if (PUBLIC_HOST != null || req == null) return;
        try
        {
            String h = req.raw().getServerName();
            if (h == null || h.isBlank() || !h.matches("[A-Za-z0-9.\\-\\[\\]:]{1,253}")) return;
            if (h.contains(":") && !h.startsWith("[")) h = "[" + h + "]";   // bare IPv6
            seenHost = h;
        }
        catch (Exception ignored) {}
    }

    private static String host()
    {
        if (PUBLIC_HOST != null) return PUBLIC_HOST;
        String h = seenHost;
        return h != null ? h : "localhost";
    }

    /** "http://PUBLIC_HOST" (or the host the browser used when PUBLIC_HOST is unset) */
    public static String baseUrl() { return "http://" + host(); }

    /** Clickable URL for an app's active container, or null (not in port mode / no port). */
    public static String url(String containerId, int internalPort)
    {
        String port = hostPort(containerId, internalPort);
        return port == null ? null : "http://" + host() + ":" + port;
    }

    /** Link to an app: its custom domain when set, else http://HOST:port. "" when the app has no public port. */
    /** First (primary) custom domain of the app, or "". */
    public static String primaryDomain(App app)
    {
        String d = app == null ? null : app.getString("custom_domain");
        if (d == null || d.isBlank()) return "";
        return d.trim().split("[,\\s;]+")[0];
    }

    public static String linkFor(App app, String port)
    {
        if (port == null || port.isEmpty()) return "";
        String d = app == null ? null : app.getString("custom_domain");
        if (d != null && !d.isBlank())
        {
            // https when automatic SSL is on (NPM configured, NPM_LETSENCRYPT not false) or NPM_PUBLIC_SCHEME=https
            boolean ssl = fr.kainovaii.obsideploy.app.deployment.npm.NpmClient.sslAvailable();
            String scheme = ssl ? "https" : envOr("NPM_PUBLIC_SCHEME", "http");
            return scheme + "://" + d.split("[,\\s;]+")[0].trim();
        }
        String nodeHost = NodeResolver.publicHostOf(app);
        return (nodeHost != null ? "http://" + nodeHost : baseUrl()) + ":" + port;
    }

    private static String envOr(String key, String def)
    {
        String v = EnvConfig.get(key);
        return v.isBlank() ? def : v;
    }
}