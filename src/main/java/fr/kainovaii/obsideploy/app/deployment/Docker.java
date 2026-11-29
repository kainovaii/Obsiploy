package fr.kainovaii.obsideploy.app.deployment.docker;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Single entry point for every call to the Docker CLI.
 *
 * A Docker instance targets one daemon: the local one, or a remote one through
 * "docker -H ssh://user@host". Nothing else in the code base should spell out "docker".
 */
public final class Docker
{
    private static final Docker LOCAL = new Docker(null);

    /** Only ssh:// and tcp:// endpoints, no spaces or shell/option characters. */
    private static final String HOST_PATTERN = "(ssh|tcp)://[A-Za-z0-9_.@:\\[\\]-]+";

    private final String host;

    private Docker(String host)
    {
        this.host = host;
    }

    public static Docker local()
    {
        return LOCAL;
    }

    /** null or blank = local daemon. */
    public static Docker forHost(String host)
    {
        if (host == null || host.isBlank())
        {
            return LOCAL;
        }
        String h = host.trim();
        if (!h.matches(HOST_PATTERN))
        {
            throw new IllegalArgumentException("Invalid Docker host: " + h);
        }
        return new Docker(h);
    }

    public boolean isLocal()
    {
        return host == null;
    }

    /** Full command line: docker [-H host] args... (mutable list). */
    public List<String> cmd(String... args)
    {
        List<String> out = new ArrayList<>();
        out.add("docker");
        if (host != null)
        {
            out.add("-H");
            out.add(host);
        }
        out.addAll(Arrays.asList(args));
        return out;
    }

    /** One-shot command: trimmed stdout+stderr, or null on non-zero exit, error or timeout. */
    public String run(int timeoutSec, String... args)
    {
        Path tmp = null;
        try
        {
            // Output goes to a temp file so that a hanging command (unreachable ssh host)
            // can't block us in a read: the timeout below is a real one.
            tmp = Files.createTempFile("docker-out-", ".txt");
            Process p = new ProcessBuilder(cmd(args))
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.to(tmp.toFile()))
                    .start();
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS))
            {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
                return null;
            }
            String out = Files.readString(tmp, StandardCharsets.UTF_8).trim();
            return p.exitValue() == 0 ? out : null;
        }
        catch (Exception e)
        {
            return null;
        }
        finally
        {
            if (tmp != null)
            {
                try { Files.deleteIfExists(tmp); } catch (Exception ignored) {}
            }
        }
    }
}
