package fr.kainovaii.obsideploy.app.deployment.runtime;

import fr.kainovaii.obsideploy.app.deployment.monitor.ContainerMetricsSnapshot;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public class CliContainerRuntime implements ContainerRuntime
{
    @Override
    public void cloneRepo(String repoUrl, String branch, Path targetDir, Consumer<String> logLine) throws Exception
    {
        // "--" prevents a repo URL starting with "-" from being parsed as a git option
        List<String> cmd = List.of(
                "git", "clone", "--depth", "1", "--branch", branch, "--", repoUrl, targetDir.toAbsolutePath().toString()
        );
        runCommand(cmd, null, logLine, 120);
    }

    @Override
    public void buildImage(String imageTag, Path contextDir, Path dockerfile, Consumer<String> logLine) throws Exception
    {
        List<String> cmd = List.of(
                "docker", "build",
                "-t", imageTag,
                "-f", dockerfile.toAbsolutePath().toString(),
                contextDir.toAbsolutePath().toString()
        );
        runCommand(cmd, contextDir, logLine, 600);
    }

    @Override
    public String runContainer(
            String containerName,
            String imageTag,
            String network,
            int internalPort,
            Map<String, String> envVars,
            Map<String, String> labels
    ) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(
                "docker", "run", "-d",
                "--name", containerName,
                "--network", network,
                "--restart", "unless-stopped"
        ));

        if (fr.kainovaii.obsideploy.app.deployment.PortMode.enabled())
        {
            cmd.add("-p");
            cmd.add(String.valueOf(internalPort)); // host port picked by Docker
        }

        if (envVars != null)
        {
            for (Map.Entry<String, String> entry : envVars.entrySet())
            {
                cmd.add("-e");
                cmd.add(entry.getKey() + "=" + entry.getValue());
            }
        }

        if (labels != null)
        {
            for (Map.Entry<String, String> entry : labels.entrySet())
            {
                cmd.add("--label");
                cmd.add(entry.getKey() + "=" + entry.getValue());
            }
        }

        cmd.add(imageTag);

        String containerId = captureSingleOutput(cmd, 60).trim();
        if (containerId.isEmpty())
        {
            throw new IllegalStateException("Docker run did not return a container ID");
        }
        return containerId;
    }

    @Override
    public boolean isHealthy(String containerId, int internalPort)
    {
        int maxAttempts = 20;
        long delayMs = 1000L;

        for (int attempt = 1; attempt <= maxAttempts; attempt++)
        {
            try
            {
                String runningState = captureSingleOutput(
                        List.of("docker", "inspect", "-f", "{{.State.Running}}", containerId), 15
                ).trim();
                if (!"true".equalsIgnoreCase(runningState))
                {
                    return false;
                }

                String rawIps = captureSingleOutput(
                        List.of("docker", "inspect", "-f", "{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}", containerId), 15
                ).trim();

                String ip = Arrays.stream(rawIps.split("\\s+"))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .findFirst()
                        .orElse("");

                if (!ip.isEmpty() && probeHttp(ip, internalPort))
                {
                    return true;
                }
            }
            catch (Exception ignored)
            {
            }

            try
            {
                Thread.sleep(delayMs);
            }
            catch (InterruptedException ie)
            {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        return false;
    }

    private boolean probeHttp(String ip, int port)
    {
        HttpURLConnection conn = null;
        try
        {
            URL url = new URL("http://" + ip + ":" + port + "/");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(1500);
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            return code >= 200 && code < 500;
        }
        catch (Exception ex)
        {
            return false;
        }
        finally
        {
            if (conn != null)
            {
                conn.disconnect();
            }
        }
    }

    @Override
    public void stopAndRemove(String containerId)
    {
        try
        {
            runCommand(List.of("docker", "rm", "-f", containerId), null, line -> {}, 30);
        }
        catch (Exception ignored)
        {
        }
    }

    @Override
    public List<String> containerLogs(String containerId, int tail) throws Exception
    {
        String out = captureSingleOutput(
                List.of("docker", "logs", "--tail", String.valueOf(tail), containerId), 15
        );
        return out.isEmpty() ? List.of() : List.of(out.split("\\R"));
    }

    @Override
    public ContainerMetricsSnapshot inspectStats(String appSlug, String containerId) throws Exception
    {
        String inspectRaw = captureSingleOutput(
                List.of("docker", "inspect", "-f", "{{.State.Running}}|{{.RestartCount}}", containerId), 15
        ).trim();

        String[] inspectParts = inspectRaw.split("\\|");
        boolean running = inspectParts.length > 0 && "true".equalsIgnoreCase(inspectParts[0].trim());
        int restarts = inspectParts.length > 1 ? parseIntSafe(inspectParts[1].trim()) : 0;

        String statsRaw = captureSingleOutput(
                List.of("docker", "stats", "--no-stream", "--format", "{{.CPUPerc}}|{{.MemUsage}}", containerId), 15
        ).trim();

        double cpuPercent = 0.0;
        long memUsed = 0L;
        long memLimit = 0L;

        if (!statsRaw.isEmpty() && statsRaw.contains("|"))
        {
            String[] statsParts = statsRaw.split("\\|", 2);
            cpuPercent = parseCpuPercent(statsParts[0].trim());
            long[] memPair = parseMemUsage(statsParts[1].trim());
            memUsed = memPair[0];
            memLimit = memPair[1];
        }

        return new ContainerMetricsSnapshot(
                appSlug, containerId, running, cpuPercent, memUsed, memLimit, restarts, Instant.now()
        );
    }

    // ───────────────────────── Process helpers ─────────────────────────

    /**
     * Runs a command, streaming merged stdout/stderr line by line.
     * A watchdog thread enforces the timeout even if the process blocks without output.
     */
    private void runCommand(List<String> command, Path workingDir, Consumer<String> logLine, int timeoutSeconds) throws Exception
    {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (workingDir != null)
        {
            pb.directory(workingDir.toFile());
        }
        pb.redirectErrorStream(true);

        Process process = pb.start();
        AtomicBoolean timedOut = new AtomicBoolean(false);

        Thread watchdog = new Thread(() -> {
            try
            {
                if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS))
                {
                    timedOut.set(true);
                    process.destroyForcibly();
                }
            }
            catch (InterruptedException ignored)
            {
            }
        }, "cmd-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream())))
        {
            String line;
            while ((line = reader.readLine()) != null)
            {
                if (logLine != null)
                {
                    logLine.accept(line);
                }
            }
        }

        process.waitFor();
        watchdog.interrupt();

        if (timedOut.get())
        {
            throw new IllegalStateException("Command timed out after " + timeoutSeconds + "s: " + String.join(" ", command));
        }

        int exitCode = process.exitValue();
        if (exitCode != 0)
        {
            throw new IllegalStateException("Command failed (exit " + exitCode + "): " + String.join(" ", command));
        }
    }

    private String captureSingleOutput(List<String> command, int timeoutSeconds) throws Exception
    {
        StringBuilder sb = new StringBuilder();
        runCommand(command, null, line -> sb.append(line).append("\n"), timeoutSeconds);
        return sb.toString();
    }

    // ───────────────────────── Parsing ─────────────────────────

    private int parseIntSafe(String value)
    {
        try
        {
            return Integer.parseInt(value);
        }
        catch (Exception e)
        {
            return 0;
        }
    }

    private double parseCpuPercent(String raw)
    {
        try
        {
            return Double.parseDouble(raw.replace("%", "").trim());
        }
        catch (Exception e)
        {
            return 0.0;
        }
    }

    private long[] parseMemUsage(String raw)
    {
        String[] parts = raw.split("/");
        if (parts.length != 2)
        {
            return new long[]{0L, 0L};
        }
        return new long[]{parseSizeToBytes(parts[0].trim()), parseSizeToBytes(parts[1].trim())};
    }

    private long parseSizeToBytes(String sizeStr)
    {
        try
        {
            String upper = sizeStr.toUpperCase().replace(" ", "");
            double factor = 1.0;
            String numPart = upper;

            if (upper.endsWith("GIB")) { factor = 1024.0 * 1024.0 * 1024.0; numPart = upper.replace("GIB", ""); }
            else if (upper.endsWith("MIB")) { factor = 1024.0 * 1024.0; numPart = upper.replace("MIB", ""); }
            else if (upper.endsWith("KIB")) { factor = 1024.0; numPart = upper.replace("KIB", ""); }
            else if (upper.endsWith("GB")) { factor = 1_000_000_000.0; numPart = upper.replace("GB", ""); }
            else if (upper.endsWith("MB")) { factor = 1_000_000.0; numPart = upper.replace("MB", ""); }
            else if (upper.endsWith("KB")) { factor = 1_000.0; numPart = upper.replace("KB", ""); }
            else if (upper.endsWith("B")) { factor = 1.0; numPart = upper.replace("B", ""); }

            return (long) (Double.parseDouble(numPart) * factor);
        }
        catch (Exception e)
        {
            return 0L;
        }
    }
}