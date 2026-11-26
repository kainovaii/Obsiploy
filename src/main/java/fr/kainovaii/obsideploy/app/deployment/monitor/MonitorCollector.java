package fr.kainovaii.obsideploy.app.deployment.monitor;

import com.obsidian.core.database.DB;
import fr.kainovaii.obsideploy.app.deployment.runtime.ContainerRuntime;
import fr.kainovaii.obsideploy.app.repository.AppRepository;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class MonitorCollector
{
    private final AppRepository appRepository;
    private final ContainerRuntime runtime;
    private final ConcurrentHashMap<String, ContainerMetricsSnapshot> latestBySlug = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "monitor-collector");
        t.setDaemon(true);
        return t;
    });

    public MonitorCollector(AppRepository appRepository, ContainerRuntime runtime)
    {
        this.appRepository = appRepository;
        this.runtime = runtime;
    }

    public void start(long periodSeconds)
    {
        scheduler.scheduleAtFixedRate(this::pollAll, 0, periodSeconds, TimeUnit.SECONDS);
    }

    public void stop()
    {
        scheduler.shutdownNow();
    }

    public ContainerMetricsSnapshot latestForApp(String appSlug)
    {
        return latestBySlug.get(appSlug);
    }

    private void pollAll()
    {
        // An exception escaping here would silently cancel all future runs.
        try
        {
            List<AppSnapshot> targets = DB.withConnection(() ->
                    appRepository.findAll().stream()
                            .filter(app -> app.getActiveContainerId() != null && !app.getActiveContainerId().isBlank())
                            .map(app -> new AppSnapshot(app.getSlug(), app.getActiveContainerId()))
                            .toList()
            );

            Set<String> active = new HashSet<>();
            for (AppSnapshot target : targets)
            {
                active.add(target.slug());
                try
                {
                    latestBySlug.put(target.slug(), runtime.inspectStats(target.slug(), target.containerId()));
                }
                catch (Exception ignored)
                {
                }
            }

            latestBySlug.keySet().retainAll(active);
        }
        catch (Exception ignored)
        {
        }
    }

    private record AppSnapshot(String slug, String containerId) {}
}
