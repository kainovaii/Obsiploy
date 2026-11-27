package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.livecomponents.*;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.Prop;
import com.obsidian.core.livecomponents.annotations.State;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.deployment.PortMode;
import fr.kainovaii.obsideploy.app.deployment.monitor.ContainerMetricsSnapshot;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.services.AppService;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Sidebar of the container pages: app info, status, metrics and navigation (overview / edit / files). */
@LiveComponentImpl
public class ContainerSidebar extends LiveComponent
{
    @Prop
    private String slug;

    @Prop
    private String tab;

    @State private String error = "";
    @State private String notice = "";

    private final AppService appService = new AppService();

    @Action
    public void refresh()
    {
        // re-render; the "restarted" notice disappears on the next poll
        notice = "";
    }

    /** docker restart on the active container: same image and config, no rebuild. */
    @Action
    public void restart()
    {
        App a = loadApp();
        String containerId = a == null ? "" : nz(a.getActiveContainerId());
        if (containerId.isEmpty())
        {
            error = "No active container to restart";
            notice = "";
            return;
        }

        try
        {
            Process p = new ProcessBuilder("docker", "restart", containerId).redirectErrorStream(true).start();
            String out;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8)))
            {
                out = r.lines().reduce("", (x, y) -> x + y + "\n").trim();
            }
            if (!p.waitFor(60, TimeUnit.SECONDS))
            {
                p.destroyForcibly();
                error = "Restart timed out after 60s";
                notice = "";
                return;
            }
            if (p.exitValue() != 0)
            {
                error = "Restart failed: " + (out.isEmpty() ? "exit " + p.exitValue() : out);
                notice = "";
                return;
            }
            error = "";
            notice = "Container restarted";
        }
        catch (Exception e)
        {
            error = "Restart failed: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            notice = "";
        }
    }

    public String getError() { return error; }

    public String getNotice() { return notice; }

    private App loadApp() { return appService.findBySlug(slug); }

    private static String nz(String v) { return v == null ? "" : v.trim(); }

    public String getSlug() { return slug; }

    public boolean isOnOverview() { return "overview".equals(tab); }

    public boolean isOnEdit() { return "edit".equals(tab); }

    public boolean isOnFiles() { return "files".equals(tab); }

    public boolean isHasApp() { return loadApp() != null; }

    public String getAppName() { App a = loadApp(); return a == null ? "" : nz(a.getName()); }

    public String getAppPort() { App a = loadApp(); return a == null ? "" : String.valueOf(a.getInternalPort()); }

    public String getAppRepo() { App a = loadApp(); return a == null ? "" : nz(a.getRepoUrl()); }

    public String getAppBranch() { App a = loadApp(); return a == null ? "" : nz(a.getBranch()); }

    public String getContainerId()
    {
        App a = loadApp();
        String id = a == null ? "" : nz(a.getActiveContainerId());
        return id.length() > 12 ? id.substring(0, 12) : id;
    }

    public boolean isHasContainer() { App a = loadApp(); return a != null && !nz(a.getActiveContainerId()).isEmpty(); }

    public boolean isRunning()
    {
        ContainerMetricsSnapshot s = DeploymentRuntimeHolder.get().monitorCollector().latestForApp(slug);
        return s != null && s.running();
    }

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
        out.add(card("CPU", String.format("%.2f%%", s.cpuPercent())));
        out.add(card("Memory", bytes(s.memoryUsedBytes()) + " / " + bytes(s.memoryLimitBytes())));
        out.add(card("Restarts", String.valueOf(s.restartCount())));
        return out;
    }

    @Override
    public String template() { return "components/container-sidebar.html"; }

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