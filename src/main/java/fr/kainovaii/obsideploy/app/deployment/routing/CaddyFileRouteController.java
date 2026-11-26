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

    /**
     * @param reloadCommand command run after each change so Caddy picks it up
     *                      (empty = no reload, Caddy must watch the directory itself)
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

        String host = requireSafeHost(subdomain);
        String upstream = containerName + ":" + internalPort;

        String snippet = """
            %s {
                reverse_proxy %s
            }
            """.formatted(host, upstream);

        String safeName = sanitizeSlug(appSlug);
        Path targetFile = routesDir.resolve(safeName + ".caddy");
        Path tempFile = routesDir.resolve("." + safeName + ".caddy.tmp");

        Files.writeString(tempFile, snippet, StandardCharsets.UTF_8);
        Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

        reload();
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
