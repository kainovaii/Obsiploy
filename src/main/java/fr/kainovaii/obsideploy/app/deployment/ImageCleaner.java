package fr.kainovaii.obsideploy.app.deployment;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Removes old image tags of an app after a successful deploy.
 * Images are tagged "<slug>:<jobId>"; docker lists them newest first, so we keep the first N
 * (IMAGE_KEEP, default 3: the live one + rollback candidates) and remove the rest.
 * "docker rmi" without -f refuses images still used by a container, so it can't break a running app.
 */
public final class ImageCleaner
{
    private ImageCleaner() {}

    public static void prune(String repo)
    {
        try
        {
            int keep = keepCount();
            String out = run(20, "docker", "images", repo, "--format", "{{.Tag}}");
            if (out == null) return;

            List<String> tags = new ArrayList<>();
            for (String line : out.split("\\R"))
            {
                String t = line.trim();
                if (!t.isEmpty() && !"<none>".equals(t)) tags.add(t);
            }

            for (int i = keep; i < tags.size(); i++)
            {
                run(60, "docker", "rmi", repo + ":" + tags.get(i));
            }
        }
        catch (Exception ignored)
        {
            // cleanup must never fail a deployment
        }
    }

    private static int keepCount()
    {
        try { return Math.max(1, Integer.parseInt(System.getenv("IMAGE_KEEP").trim())); }
        catch (Exception e) { return 3; }
    }

    private static String run(int timeoutSec, String... cmd)
    {
        try
        {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) { p.destroyForcibly(); return null; }
            return p.exitValue() == 0 ? out : null;
        }
        catch (Exception e)
        {
            return null;
        }
    }
}