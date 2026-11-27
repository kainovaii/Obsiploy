package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.livecomponents.*;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.Prop;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.deployment.monitor.ContainerMetricsSnapshot;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.services.AppService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@LiveComponentImpl
public class ContainerView extends LiveComponent
{
    @Prop
    private String slug;

    private final AppService appService = new AppService();

    @Action
    public void refresh()
    {
        // re-render only
    }

    public String getSlug() { return slug; }

    public Map<String, Object> getInfo()
    {
        App app = appService.findBySlug(slug);
        if (app == null)
        {
            return null;
        }
        String container = app.getActiveContainerId() == null ? "" : app.getActiveContainerId().trim();

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", app.getName());
        m.put("subdomain", app.getSubdomain());
        m.put("port", app.getInternalPort());
        m.put("repo", app.getRepoUrl());
        m.put("branch", app.getBranch());
        m.put("container", container);
        return m;
    }

    public boolean isHasContainer()
    {
        Map<String, Object> info = getInfo();
        return info != null && !((String) info.get("container")).isEmpty();
    }

    public List<Map<String, String>> getMetrics()
    {
        List<Map<String, String>> out = new ArrayList<>();
        ContainerMetricsSnapshot s = DeploymentRuntimeHolder.get().monitorCollector().latestForApp(slug);
        if (s == null)
        {
            return out;
        }
        out.add(card("Running", s.running() ? "yes" : "no"));
        out.add(card("CPU", String.format("%.2f%%", s.cpuPercent())));
        out.add(card("Memory", bytes(s.memoryUsedBytes()) + " / " + bytes(s.memoryLimitBytes())));
        out.add(card("Restarts", String.valueOf(s.restartCount())));
        return out;
    }

    public List<String> getLogLines()
    {
        try
        {
            return DeploymentRuntimeHolder.get().deploymentEngine().containerLogs(slug, 200).stream()
                .map(l -> l.replaceAll("\u001B\\[[;\\d]*[A-Za-z]", ""))
                .toList();
        }
        catch (NoSuchElementException e)
        {
            return List.of(e.getMessage());
        }
        catch (Exception e)
        {
            return List.of("Failed to read container logs: " + e.getMessage());
        }
    }

    @Override
    public String template() { return "components/container-view.html"; }

    private Map<String, String> card(String label, String value)
    {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("value", value);
        return m;
    }

    private String bytes(long v)
    {
        if (v >= 1024L * 1024 * 1024) return String.format("%.2f GiB", v / (1024.0 * 1024 * 1024));
        if (v >= 1024L * 1024) return String.format("%.1f MiB", v / (1024.0 * 1024));
        if (v >= 1024L) return String.format("%.1f KiB", v / 1024.0);
        return v + " B";
    }
}