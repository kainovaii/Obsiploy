package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.livecomponents.*;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.Prop;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.deployment.PortMode;
import fr.kainovaii.obsideploy.app.deployment.monitor.ContainerMetricsSnapshot;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.services.AppService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/** Active container info, metrics and stdout/stderr (newest line at the bottom). */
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

    private App loadApp() { return appService.findBySlug(slug); }

    private static String nz(String v) { return v == null ? "" : v.trim(); }

    public boolean isHasApp() { return loadApp() != null; }

    public String getAppName() { App a = loadApp(); return a == null ? "" : nz(a.getName()); }

    public String getAppSubdomain() { App a = loadApp(); return a == null ? "" : nz(a.getSubdomain()); }

    public String getAppPort() { App a = loadApp(); return a == null ? "" : String.valueOf(a.getInternalPort()); }

    public String getAppRepo() { App a = loadApp(); return a == null ? "" : nz(a.getRepoUrl()); }

    public String getAppBranch() { App a = loadApp(); return a == null ? "" : nz(a.getBranch()); }

    public String getContainerId() { App a = loadApp(); return a == null ? "" : nz(a.getActiveContainerId()); }

    public boolean isHasContainer() { return !getContainerId().isEmpty(); }

    /** Host port Docker published for the active container ("" if none). */
    public String getPublicPort()
    {
        App a = loadApp();
        if (a == null || nz(a.getActiveContainerId()).isEmpty())
        {
            return "";
        }
        String port = PortMode.hostPort(nz(a.getActiveContainerId()), a.getInternalPort());
        return port == null ? "" : port;
    }

    /** http://PUBLIC_HOST:<published port>, "" if the container has no published port. */
    public String getPublicUrl()
    {
        String port = getPublicPort();
        return port.isEmpty() ? "" : PortMode.baseUrl() + ":" + port;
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