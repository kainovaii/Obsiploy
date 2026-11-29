package fr.kainovaii.obsideploy.app.deployment;

import fr.kainovaii.obsideploy.app.deployment.docker.Docker;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Default mode (ROUTE_MODE unset or "port"): no Caddy, no domain. Each container is published on a random free host port
 * and the UI links to http://PUBLIC_HOST:PORT (PUBLIC_HOST defaults to "localhost").
 */
public final class PortMode
{
    private static final String MODE = envOr("ROUTE_MODE", "port");
    private static final boolean ENABLED = !("caddy".equalsIgnoreCase(MODE) || "network".equalsIgnoreCase(MODE));
    private static final int PORT_BASE = intEnv("PORT_BASE", 20000);
    private static final String PUBLIC_HOST = envOr("PUBLIC_HOST", "localhost");

    private PortMode() {}

    public static boolean enabled() { return ENABLED; }

    /** Stable host port for an app: PORT_BASE (default 20000) + app id. */
    public static int fixedPort(int appId) { return PORT_BASE + appId; }

    private static int intEnv(String key, int def)
    {
        try { return Integer.parseInt(System.getenv(key).trim()); }
        catch (Exception e) { return def; }
    }

    /** Host port published for this container, or null if unavailable. */
    public static String hostPort(String containerId, int internalPort)
    {
        if (containerId == null || containerId.isBlank()) return null;
        try
        {
            Process p = new ProcessBuilder(Docker.local().cmd("port", containerId, internalPort + "/tcp"))
                    .redirectErrorStream(true).start();
            if (!p.waitFor(10, TimeUnit.SECONDS)) { p.destroyForcibly(); return null; }
            String first = new String(p.getInputStream().readAllBytes()).lines().findFirst().orElse("").trim();
            int idx = first.lastIndexOf(':');
            return (p.exitValue() == 0 && idx >= 0) ? first.substring(idx + 1) : null;
        }
        catch (Exception e) { return null; }
    }

    /** "http://PUBLIC_HOST" */
    public static String baseUrl() { return "http://" + PUBLIC_HOST; }

    /** Clickable URL for an app's active container, or null (not in port mode / no port). */
    public static String url(String containerId, int internalPort)
    {
        String port = hostPort(containerId, internalPort);
        return port == null ? null : "http://" + PUBLIC_HOST + ":" + port;
    }

    private static String envOr(String key, String def)
    {
        String v = System.getenv(key);
        return v == null || v.isBlank() ? def : v.trim();
    }
}