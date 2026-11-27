package fr.kainovaii.obsideploy.app.deployment;

import fr.kainovaii.obsideploy.app.deployment.monitor.MonitorCollector;
import fr.kainovaii.obsideploy.app.deployment.routing.CaddyFileRouteController;
import fr.kainovaii.obsideploy.app.deployment.routing.RouteController;
import fr.kainovaii.obsideploy.app.deployment.runtime.CliContainerRuntime;
import fr.kainovaii.obsideploy.app.deployment.runtime.ContainerRuntime;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import fr.kainovaii.obsideploy.app.repository.DeploymentRepository;
import fr.kainovaii.obsideploy.app.http.websockets.DeploymentLogsSocket;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public class DeploymentBootstrap
{
    private final DeploymentEngine deploymentEngine;
    private final MonitorCollector monitorCollector;
    private final long monitorPeriodSeconds;
    private final AtomicBoolean started = new AtomicBoolean(false);

    public DeploymentBootstrap(
            AppRepository appRepository,
            DeploymentRepository deploymentRepository,
            Path workDir,
            Path caddyRoutesDir,
            String dockerNetwork,
            long monitorPeriodSeconds
    ) {
        ContainerRuntime runtime = new CliContainerRuntime();

        // Optional: e.g. CADDY_RELOAD_CMD="docker exec caddy caddy reload --config /etc/caddy/Caddyfile"
        RouteController routeController = new CaddyFileRouteController(caddyRoutesDir, parseCommand(System.getenv("CADDY_RELOAD_CMD")));

        this.deploymentEngine = new DeploymentEngine(
                appRepository,
                deploymentRepository,
                runtime,
                routeController,
                workDir,
                dockerNetwork,
                DeploymentLogsSocket::broadcastLog
        );

        this.monitorCollector = new MonitorCollector(appRepository, runtime);
        this.monitorPeriodSeconds = monitorPeriodSeconds;
    }

    /** Idempotent. Called by the holder once the instance is published. */
    public void start()
    {
        if (started.compareAndSet(false, true))
        {
            monitorCollector.start(monitorPeriodSeconds);
        }
    }

    public DeploymentEngine deploymentEngine()
    {
        return deploymentEngine;
    }

    public MonitorCollector monitorCollector()
    {
        return monitorCollector;
    }

    public void shutdown()
    {
        monitorCollector.stop();
    }

    private static List<String> parseCommand(String raw)
    {
        if (raw == null || raw.isBlank())
        {
            return List.of();
        }
        return Arrays.asList(raw.trim().split("\\s+"));
    }
}
