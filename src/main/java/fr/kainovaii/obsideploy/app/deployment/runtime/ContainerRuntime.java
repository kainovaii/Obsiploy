package fr.kainovaii.obsideploy.app.deployment.runtime;

import fr.kainovaii.obsideploy.app.deployment.monitor.ContainerMetricsSnapshot;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public interface ContainerRuntime
{
    void cloneRepo(String repoUrl, String branch, Path targetDir, Consumer<String> logLine) throws Exception;

    void buildImage(String imageTag, Path contextDir, Path dockerfile, Consumer<String> logLine) throws Exception;

    String runContainer(
            String containerName,
            String imageTag,
            String network,
            int internalPort,
            int hostPort,
            Map<String, String> envVars,
            Map<String, String> labels
    ) throws Exception;

    boolean isHealthy(String containerId, int internalPort);

    void stopAndRemove(String containerId);

    /** Stops (without removing) a container. */
    void stopContainer(String containerId) throws Exception;

    /** Starts a stopped container again. */
    void startContainer(String containerId) throws Exception;

    List<String> containerLogs(String containerId, int tail) throws Exception;

    ContainerMetricsSnapshot inspectStats(String appSlug, String containerId) throws Exception;
}