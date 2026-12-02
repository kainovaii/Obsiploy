package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.database.DB;
import com.obsidian.core.livecomponents.*;
import com.obsidian.core.security.auth.Auth;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.State;
import com.obsidian.core.livecomponents.core.ComponentResponse;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.deployment.NodeResolver;
import fr.kainovaii.obsideploy.app.deployment.PortMode;
import fr.kainovaii.obsideploy.app.deployment.monitor.ContainerMetricsSnapshot;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Deployment;
import fr.kainovaii.obsideploy.app.models.Node;
import fr.kainovaii.obsideploy.app.models.User;
import fr.kainovaii.obsideploy.app.repository.NodeRepository;
import fr.kainovaii.obsideploy.app.services.AppService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@LiveComponentImpl
public class AppsList extends LiveComponent
{
    @State
    private boolean showCreate = false;
    @State private String error = "";

    @State private String slug = "";
    @State private String name = "";
    @State private String repoUrl = "";
    @State private String branch = "main";
    @State private String dockerfilePath = "Dockerfile";
    @State private String contextPath = ".";
    @State private String internalPort = "8080";
    @State private String subdomain = "";
    /** "" = local node, otherwise the id of the chosen node. */
    @State private String nodeId = "";

    private final AppService appService = new AppService();

    @Action
    public void toggleCreate()
    {
        showCreate = !showCreate;
        error = "";
    }

    @Action
    public void pickNode(int id)
    {
        nodeId = id > 0 ? String.valueOf(id) : "";
    }

    @Action
    public void refresh()
    {
        // re-render only
    }

    @Action
    public void create()
    {
        try
        {
            // Per-user app limit (ADMIN or max_apps = 0 → unlimited)
            User me = currentUser();
            if (me != null && !"ADMIN".equals(me.getRole()))
            {
                int max = me.getInteger("max_apps") == null ? 3 : me.getInteger("max_apps");
                long myId = ((Number) me.getId()).longValue();
                long owned = appService.findAll().stream()
                        .filter(a -> a.get("owner_id") != null && ((Number) a.get("owner_id")).longValue() == myId)
                        .count();
                if (max > 0 && owned >= max)
                {
                    error = "App limit reached (" + max + "). Ask an admin to raise it.";
                    return;
                }
            }

            Long chosenNode = null;
            if (!nodeId.isBlank())
            {
                chosenNode = Long.parseLong(nodeId);
                Long wanted = chosenNode;
                Node n = DB.withConnection(() -> new NodeRepository().findById(wanted));
                if (n == null || !n.isEnabled())
                {
                    error = "This node is not available";
                    return;
                }
            }

            appService.create(slug, name, repoUrl, branch, dockerfilePath, contextPath, parsePort(internalPort), subdomain);
            finishCreate(slug, me == null ? null : ((Number) me.getId()).longValue(), chosenNode);
            resetForm();
            showCreate = false;
            error = "";
        }
        catch (IllegalArgumentException e)
        {
            error = e.getMessage();
        }
    }

    @Action
    public ComponentResponse deploy(int id)
    {
        try
        {
            App app = appService.findById(id);
            if (app == null || !canAccess(app))
            {
                error = "App not found";
                return null;
            }
            Deployment dep = DeploymentRuntimeHolder.get().deploymentEngine().enqueueDeployment(app.getSlug());
            return redirect("/deployments/" + dep.getJobId());
        }
        catch (Exception e)
        {
            error = e.getMessage() != null ? e.getMessage() : "Deploy failed";
            return null;
        }
    }

    @Action
    public void delete(int id)
    {
        try
        {
            App app = appService.findById(id);
            if (app == null || !canAccess(app) || !DeploymentRuntimeHolder.get().deploymentEngine().deleteApp(app.getSlug()))
            {
                error = "App not found";
                return;
            }
            error = "";
        }
        catch (Exception e)
        {
            error = e.getMessage() != null ? e.getMessage() : "Delete failed";
        }
    }

    public List<Map<String, Object>> getApps()
    {
        List<Map<String, Object>> out = new ArrayList<>();
        // latest deployment status per app (highest id wins)
        Map<String, Deployment> lastByApp = new LinkedHashMap<>();
        try
        {
            for (Deployment d : DeploymentRuntimeHolder.get().deploymentEngine().findAll())
            {
                String key = String.valueOf(d.getAppId());
                Deployment prev = lastByApp.get(key);
                if (prev == null || idOf(d) > idOf(prev)) lastByApp.put(key, d);
            }
        }
        catch (Exception ignored)
        {
        }

        User me = currentUser();
        boolean seeAll = me == null || "ADMIN".equals(me.getRole());
        long myId = me == null ? -1 : ((Number) me.getId()).longValue();
        for (App app : appService.findAll())
        {
            // ADMIN sees everything, a USER only sees the apps they own
            if (!seeAll && (app.get("owner_id") == null || ((Number) app.get("owner_id")).longValue() != myId)) continue;
            String container = app.getActiveContainerId() == null ? "" : app.getActiveContainerId().trim();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", app.getId());
            m.put("slug", app.getSlug());
            m.put("name", app.getName());
            m.put("subdomain", app.getSubdomain());
            m.put("container", container.isEmpty() ? "none" : container.substring(0, Math.min(12, container.length())));

            // live state, public port and last deployment status ("" instead of null for Pebble)
            boolean running = false;
            try
            {
                ContainerMetricsSnapshot snap = DeploymentRuntimeHolder.get().monitorCollector().latestForApp(app.getSlug());
                running = snap != null && snap.running();
            }
            catch (Exception ignored)
            {
            }
            String publicPort = "";
            if (!container.isEmpty())
            {
                try
                {
                    String p = PortMode.hostPort(app, container, app.getInternalPort());
                    publicPort = p == null ? "" : p;
                }
                catch (Exception ignored)
                {
                }
            }
            Deployment last = lastByApp.get(String.valueOf(app.getId()));
            String lastStatus = last == null || last.getStatus() == null ? "" : last.getStatus().toUpperCase();

            m.put("running", running);
            m.put("hasContainer", !container.isEmpty());
            m.put("publicPort", publicPort);
            m.put("publicUrl", PortMode.linkFor(app, publicPort));
            m.put("node", nodeName(app));
            m.put("domain", PortMode.primaryDomain(app));
            m.put("lastStatus", lastStatus);
            m.put("lastJob", last == null || last.getJobId() == null ? "" : last.getJobId());
            m.put("lastBad", lastStatus.equals("FAILED") || lastStatus.equals("BROKEN"));
            m.put("lastBusy", lastStatus.equals("QUEUED") || lastStatus.equals("BUILDING") || lastStatus.equals("STARTING"));
            out.add(m);
        }
        return out;
    }

    public boolean isShowCreate() { return showCreate; }

    /** Enabled nodes the user can pick in the creation form (empty = only the local machine). */
    public List<Map<String, Object>> getNodes()
    {
        List<Map<String, Object>> out = new ArrayList<>();
        try
        {
            for (Node n : DB.withConnection(() -> new NodeRepository().findAll()))
            {
                if (!n.isEnabled()) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", n.getId());
                m.put("name", n.getName());
                m.put("selected", String.valueOf(n.getId()).equals(nodeId));
                out.add(m);
            }
        }
        catch (Exception ignored) {}
        return out;
    }

    public boolean isLocalSelected() { return nodeId.isBlank(); }
    public String getError() { return error; }
    public String getSlug() { return slug; }
    public String getName() { return name; }
    public String getRepoUrl() { return repoUrl; }
    public String getBranch() { return branch; }
    public String getDockerfilePath() { return dockerfilePath; }
    public String getContextPath() { return contextPath; }
    public String getInternalPort() { return internalPort; }
    public String getSubdomain() { return subdomain; }

    @Override
    public String template() { return "components/apps-list.html"; }

    private static long idOf(Deployment d)
    {
        try { return Long.parseLong(String.valueOf(d.getId())); }
        catch (Exception e) { return 0L; }
    }

    /** ADMIN, or the owner of the app. */
    private boolean canAccess(App app)
    {
        User me = currentUser();
        if (me == null || "ADMIN".equals(me.getRole())) return true;
        Object owner = app.get("owner_id");
        return owner != null && ((Number) owner).longValue() == ((Number) me.getId()).longValue();
    }

    private User currentUser()
    {
        try { Object u = Auth.user(); return u instanceof User ? (User) u : null; }
        catch (Exception e) { return null; }
    }

    /** Sets the owner and the node of a freshly created app in one write. */
    private void finishCreate(String appSlug, Long userId, Long node)
    {
        if (userId == null && node == null) return;
        for (App a : appService.findAll())
        {
            if (appSlug.equals(a.getSlug()))
            {
                DB.withTransaction(() -> {
                    if (userId != null) a.set("owner_id", userId);
                    if (node != null) a.set("node_id", node);
                    a.saveIt();
                    return null;
                });
                return;
            }
        }
    }

    private String nodeName(App app)
    {
        try { Node n = NodeResolver.nodeOf(app); return n == null ? "" : n.getName(); }
        catch (Exception e) { return "unavailable"; }
    }

    private int parsePort(String raw)
    {
        try
        {
            return Integer.parseInt(raw == null ? "" : raw.trim());
        }
        catch (NumberFormatException e)
        {
            return 0;
        }
    }

    private void resetForm()
    {
        slug = "";
        name = "";
        repoUrl = "";
        branch = "main";
        dockerfilePath = "Dockerfile";
        contextPath = ".";
        internalPort = "8080";
        subdomain = "";
        nodeId = "";
    }
}
