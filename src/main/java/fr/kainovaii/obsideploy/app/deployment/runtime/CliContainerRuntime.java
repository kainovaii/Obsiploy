package fr.kainovaii.obsideploy.app.deployment.runtime;

import fr.kainovaii.obsideploy.app.deployment.docker.Docker;
import fr.kainovaii.obsideploy.app.deployment.monitor.ContainerMetricsSnapshot;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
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
    private final Docker docker;
    /** Remote nodes only: host used to reach the published port of a container (its IP is not reachable from here). */
    private final String publicHost;

    public CliContainerRuntime()
    {
        this(Docker.local());
    }

    public CliContainerRuntime(Docker docker)
    {
        this(docker, null);
    }

    public CliContainerRuntime(Docker docker, String publicHost)
    {
        this.docker = docker;
        this.publicHost = publicHost == null || publicHost.isBlank() ? null : publicHost.trim();
    }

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
        List<String> cmd = docker.cmd(
                "build",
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
            int hostPort,
            Map<String, String> envVars,
            Map<String, String> labels
    ) throws Exception {
        List<String> cmd = new ArrayList<>(docker.cmd(
                "run", "-d",
                "--name", containerName,
                "--network", network,
                "--restart", "unless-stopped"
        ));

        addHardening(cmd);

        if (fr.kainovaii.obsideploy.app.deployment.PortMode.enabled())
        {
            cmd.add("-p");
            // fixed host port when given (stable across restarts), otherwise picked by Docker
            cmd.add(hostPort > 0 ? hostPort + ":" + internalPort : String.valueOf(internalPort));
        }

        // Passed through a private temp file rather than "-e K=V" so secrets don't show up in `ps`
        Path envFile = null;
        if (envVars != null && !envVars.isEmpty())
        {
            envFile = writeEnvFile(envVars);
            cmd.add("--env-file");
            cmd.add(envFile.toAbsolutePath().toString());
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

        String containerId;
        try
        {
            containerId = captureSingleOutput(cmd, 60).trim();
        }
        finally
        {
            if (envFile != null)
            {
                try
                {
                    Files.deleteIfExists(envFile);
                }
                catch (IOException ignored)
                {
                }
            }
        }
        if (containerId.isEmpty())
        {
            throw new IllegalStateException("Docker run did not return a container ID");
        }
        return containerId;
    }

    /**
     * Resource limits and hardening, all optional and set through environment variables:
     *   CONTAINER_MEMORY             e.g. 512m, 1g           (also disables swap for the container)
     *   CONTAINER_CPUS               e.g. 0.5, 2
     *   CONTAINER_PIDS_LIMIT         e.g. 256                (fork-bomb protection)
     *   CONTAINER_NO_NEW_PRIVILEGES  default true            (false to disable)
     *   CONTAINER_CAP_DROP_ALL       default false           (true drops all Linux capabilities)
     *   CONTAINER_READ_ONLY          default false           (true = read-only root fs + tmpfs /tmp)
     *   CONTAINER_RUNTIME            e.g. runsc (gVisor)     (OCI runtime to use)
     * Invalid values are ignored.
     */
    private void addHardening(List<String> cmd)
    {
        String mem = env("CONTAINER_MEMORY");
        if (mem != null && mem.matches("(?i)\\d+[bkmg]?"))
        {
            cmd.add("--memory");
            cmd.add(mem);
            cmd.add("--memory-swap");
            cmd.add(mem);
        }

        String cpus = env("CONTAINER_CPUS");
        if (cpus != null && cpus.matches("\\d+(\\.\\d+)?"))
        {
            cmd.add("--cpus");
            cmd.add(cpus);
        }

        String pids = env("CONTAINER_PIDS_LIMIT");
        if (pids != null && pids.matches("\\d+"))
        {
            cmd.add("--pids-limit");
            cmd.add(pids);
        }

        if (!"false".equalsIgnoreCase(env("CONTAINER_NO_NEW_PRIVILEGES")))
        {
            cmd.add("--security-opt");
            cmd.add("no-new-privileges");
        }

        // LXC/Proxmox hosts: Docker can't read the AppArmor profile list, set CONTAINER_APPARMOR=unconfined
        if ("unconfined".equalsIgnoreCase(env("CONTAINER_APPARMOR")))
        {
            cmd.add("--security-opt");
            cmd.add("apparmor=unconfined");
        }

        if ("true".equalsIgnoreCase(env("CONTAINER_CAP_DROP_ALL")))
        {
            cmd.add("--cap-drop");
            cmd.add("ALL");
        }

        if ("true".equalsIgnoreCase(env("CONTAINER_READ_ONLY")))
        {
            cmd.add("--read-only");
            cmd.add("--tmpfs");
            cmd.add("/tmp");
        }

        String runtime = env("CONTAINER_RUNTIME");
        if (runtime != null && runtime.matches("[A-Za-z0-9_.-]+"))
        {
            cmd.add("--runtime");
            cmd.add(runtime);
        }
    }

    private static String env(String key)
    {
        String v = System.getenv(key);
        return v == null || v.isBlank() ? null : v.trim();
    }

    public void restartContainer(String containerId) throws Exception
    {
        if (containerId == null || containerId.isBlank())
        {
            throw new IllegalArgumentException("Container ID is required");
        }
        runCommand(docker.cmd("restart", containerId.trim()), null, line -> {}, 30);
    }

    public String resolveContainerImage(String containerId) throws Exception
    {
        if (containerId == null || containerId.isBlank())
        {
            throw new IllegalArgumentException("Container ID is required");
        }
        return captureSingleOutput(
                docker.cmd("inspect", "-f", "{{.Config.Image}}", containerId.trim()), 15
        ).trim();
    }

    private Path writeEnvFile(Map<String, String> envVars) throws IOException
    {
        Path file;
        try
        {
            file = Files.createTempFile("obsideploy-env-", ".env",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        catch (UnsupportedOperationException e)
        {
            file = Files.createTempFile("obsideploy-env-", ".env"); // non-POSIX filesystem
        }

        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : envVars.entrySet())
        {
            sb.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
        }
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
        return file;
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
                        docker.cmd("inspect", "-f", "{{.State.Running}}", containerId), 15
                ).trim();
                if (!"true".equalsIgnoreCase(runningState))
                {
                    return false;
                }

                if (!docker.isLocal())
                {
                    // remote node: probe <public host>:<published port> instead of the container IP
                    String port = publishedPort(containerId, internalPort);
                    if (port != null && publicHost != null && probeHttp(publicHost, Integer.parseInt(port)))
                    {
                        return true;
                    }
                    throw new IllegalStateException("not ready");
                }

                String rawIps = captureSingleOutput(
                        docker.cmd("inspect", "-f", "{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}", containerId), 15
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

    private String publishedPort(String containerId, int internalPort) throws Exception
    {
        String out = captureSingleOutput(docker.cmd("port", containerId, internalPort + "/tcp"), 15).trim();
        String first = out.lines().findFirst().orElse("").trim();
        int idx = first.lastIndexOf(':');
        return idx >= 0 && first.substring(idx + 1).matches("\\d+") ? first.substring(idx + 1) : null;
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
            runCommand(docker.cmd("rm", "-f", containerId), null, line -> {}, 30);
        }
        catch (Exception ignored)
        {
        }
    }

    @Override
    public void stopContainer(String containerId) throws Exception
    {
        runCommand(docker.cmd("stop", containerId), null, line -> {}, 45);
    }

    @Override
    public void startContainer(String containerId) throws Exception
    {
        runCommand(docker.cmd("start", containerId), null, line -> {}, 30);
    }

    @Override
    public List<String> containerLogs(String containerId, int tail) throws Exception
    {
        String out = captureSingleOutput(
                docker.cmd("logs", "--tail", String.valueOf(tail), containerId), 15
        );
        return out.isEmpty() ? List.of() : List.of(out.split("\\R"));
    }

    @Override
    public ContainerMetricsSnapshot inspectStats(String appSlug, String containerId) throws Exception
    {
        String inspectRaw = captureSingleOutput(
                docker.cmd("inspect", "-f", "{{.State.Running}}|{{.RestartCount}}", containerId), 15
        ).trim();

        String[] inspectParts = inspectRaw.split("\\|");
        boolean running = inspectParts.length > 0 && "true".equalsIgnoreCase(inspectParts[0].trim());
        int restarts = inspectParts.length > 1 ? parseIntSafe(inspectParts[1].trim()) : 0;

        String statsRaw = captureSingleOutput(
                docker.cmd("stats", "--no-stream", "--format", "{{.CPUPerc}}|{{.MemUsage}}", containerId), 15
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
        java.util.List<String> tail = new java.util.ArrayList<>();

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
                tail.add(line);
                if (tail.size() > 8) tail.remove(0);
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
            throw new IllegalStateException("Command failed (exit " + exitCode + "): " + String.join(" ", command)
                    + (tail.isEmpty() ? "" : "\n" + String.join("\n", tail)));
        }
    }

    private String captureSingleOutput(List<String> command, int timeoutSeconds) throws Exception
    {
        StringBuilder sb = new StringBuilder();
        runCommand(command, null, line -> sb.append(line).append("\n"), timeoutSeconds);
        return sb.toString();
    }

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