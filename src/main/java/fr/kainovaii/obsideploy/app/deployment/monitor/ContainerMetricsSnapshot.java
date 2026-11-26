package fr.kainovaii.obsideploy.app.deployment.monitor;

import java.time.Instant;

public record ContainerMetricsSnapshot(
        String appSlug,
        String containerId,
        boolean running,
        double cpuPercent,
        long memoryUsedBytes,
        long memoryLimitBytes,
        int restartCount,
        Instant collectedAt
) {}
