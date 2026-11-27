package fr.kainovaii.obsideploy.app.deployment.routing;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public class CaddyFileRouteController implements RouteController
{
    private static final Pattern SAFE_HOST = Pattern.compile("[A-Za-z0-9.*:-]+");

    private final Path routesDir;
    private final List<String> reloadCommand;

    /** "http://" when ROUTE_SCHEME=http (plain HTTP, no TLS), otherwise empty. */
    private final String scheme = "http".equalsIgnoreCase(System.getenv("ROUTE_SCHEME")) ? "http://" : "";

    /**
     * @param reloadCommand command run after each change so Caddy picks it up (empty = no reload, Caddy must watch the directory itself)
     */
    public CaddyFileRouteController(Path routesDir, List<String> reloadCommand)
    {
        this.routesDir = routesDir;
        this.reloadCommand = reloadCommand != null ? reloadCommand : List.of();
    }

    @Override
    public void bindRoute(String appSlug, String subdomain, String containerName, int internalPort) throws Exception
    {
        Files.createDirectories(routesDir);

        String host = scheme + requireSafeHost(subdomain);
        String upstream = containerName + ":" + internalPort;

        String snippet = """
            %s {
                reverse_proxy %s
            }
            """.formatted(host, upstream);

        String safeName = sanitizeSlug(appSlug);
        Path targetFile = routesDir.resolve(safeName + ".caddy");
        Path tempFile = routesDir.resolve("." + safeName + ".caddy.tmp");

        // Keep the previous route so we can roll back if Caddy rejects the new one
        String previous = Files.exists(targetFile) ? Files.readString(targetFile, StandardCharsets.UTF_8) : null;

        Files.writeString(tempFile, snippet, StandardCharsets.UTF_8);
        Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

        try
        {
            reload();
        }
        catch (Exception ex)
        {
            restore(targetFile, tempFile, previous);
            try { reload(); } catch (Exception ignored) { /* best effort: old route back in place */ }
            throw ex;
        }
    }

    @Override
    public void removeRoute(String appSlug) throws Exception
    {
        Path targetFile = routesDir.resolve(sanitizeSlug(appSlug) + ".caddy");
        if (Files.deleteIfExists(targetFile))
        {
            reload();
        }
    }

    private void restore(Path targetFile, Path tempFile, String previous) throws Exception
    {
        if (previous == null)
        {
            Files.deleteIfExists(targetFile);
            return;
        }
        Files.writeString(tempFile, previous, StandardCharsets.UTF_8);
        Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private void reload() throws Exception
    {
        if (reloadCommand.isEmpty())
        {
            return;
        }

        Process process = new ProcessBuilder(reloadCommand)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();

        if (!process.waitFor(15, TimeUnit.SECONDS))
        {
            process.destroyForcibly();
            throw new IllegalStateException("Caddy reload timed out");
        }
        if (process.exitValue() != 0)
        {
            throw new IllegalStateException("Caddy reload failed (exit " + process.exitValue() + ")");
        }
    }

    private String sanitizeSlug(String input)
    {
        return input == null ? "" : input.toLowerCase().replaceAll("[^a-z0-9-]", "-");
    }

    /** Rejects anything that could inject extra Caddyfile directives (spaces, braces, newlines...). */
    private String requireSafeHost(String host)
    {
        String trimmed = host == null ? "" : host.trim();
        if (!SAFE_HOST.matcher(trimmed).matches())
        {
            throw new IllegalArgumentException("Invalid subdomain: " + host);
        }
        return trimmed;
    }
}