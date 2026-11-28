package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.database.DB;
import com.obsidian.core.livecomponents.*;
import com.obsidian.core.security.auth.Auth;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.State;
import com.obsidian.core.livecomponents.core.ComponentResponse;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.deployment.DeploymentEngine;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.deployment.DeploymentStatus;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Deployment;
import fr.kainovaii.obsideploy.app.models.User;
import fr.kainovaii.obsideploy.app.repository.AppRepository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@LiveComponentImpl
public class DeploymentsList extends LiveComponent
{
    @State
    private String filter = "ALL";
    @State private String error = "";

    private final AppRepository appRepository = new AppRepository();

    private DeploymentEngine engine()
    {
        return DeploymentRuntimeHolder.get().deploymentEngine();
    }

    @Action
    public void refresh()
    {
        // re-render only
    }

    @Action
    public void breakDeployment(int id)
    {
        Deployment dep = find(id);
        if (dep == null || !engine().breakDeployment(dep.getJobId()))
        {
            error = "Deployment not found";
            return;
        }
        error = "";
    }

    @Action
    public ComponentResponse rollback(int id)
    {
        Deployment dep = find(id);
        if (dep == null)
        {
            error = "Deployment not found";
            return null;
        }
        try
        {
            Deployment created = engine().enqueueRollback(dep.getJobId());
            return redirect("/deployments/" + created.getJobId());
        }
        catch (Exception e)
        {
            error = e.getMessage() != null ? e.getMessage() : "Rollback failed";
            return null;
        }
    }

    @Action
    public void deleteDeployment(int id)
    {
        Deployment dep = find(id);
        if (dep == null || !engine().deleteDeployment(dep.getJobId()))
        {
            error = "Deployment not found";
            return;
        }
        error = "";
    }

    public List<Map<String, Object>> getDeployments()
    {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, App> apps = appsById();
        for (Deployment d : engine().findAll())
        {
            // ADMIN sees everything, a USER only the deployments of their own apps
            if (!canAccess(apps, d)) continue;

            String status = d.getStatus() == null ? "UNKNOWN" : d.getStatus().toUpperCase();
            if (!"ALL".equals(filter) && !status.equals(filter))
            {
                continue;
            }

            String container = d.getContainerId() == null ? "" : d.getContainerId().trim();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.getId());
            m.put("jobId", d.getJobId());
            m.put("status", status);
            App owner = apps.get(String.valueOf(d.getAppId()));
            m.put("app", owner != null ? owner.getSlug() : "app #" + d.getAppId());
            m.put("container", container.isEmpty() ? "none" : container.substring(0, Math.min(12, container.length())));
            m.put("canBreak", !status.equals("BROKEN") && !status.equals("FAILED"));
            // a past successful deployment that is not the one currently live
            String live = owner != null && owner.getActiveContainerId() != null ? owner.getActiveContainerId().trim() : "";
            m.put("canRollback", owner != null && status.equals("RUNNING") && !container.isEmpty() && !container.equals(live));
            m.put("bad", status.equals("BROKEN") || status.equals("FAILED"));
            m.put("ok", status.equals("RUNNING"));
            out.add(m);
        }
        return out;
    }

    public List<String> getStatuses()
    {
        List<String> out = new ArrayList<>();
        out.add("ALL");
        for (DeploymentStatus s : DeploymentStatus.values())
        {
            out.add(s.name());
        }
        return out;
    }

    public String getFilter() { return filter; }
    public String getError() { return error; }

    @Override
    public String template() { return "components/deployments-list.html"; }

    private Map<String, App> appsById()
    {
        Map<String, App> m = new java.util.HashMap<>();
        DB.withConnection(() -> {
            for (App a : appRepository.findAll()) m.put(String.valueOf(a.getId()), a);
            return null;
        });
        return m;
    }

    /** ADMIN, or the owner of the deployment's app. */
    private boolean canAccess(Map<String, App> apps, Deployment d)
    {
        User me = currentUser();
        if (me == null || "ADMIN".equals(me.getRole())) return true;
        App a = apps.get(String.valueOf(d.getAppId()));
        if (a == null) return false;
        Object owner = a.get("owner_id");
        return owner != null && ((Number) owner).longValue() == ((Number) me.getId()).longValue();
    }

    private User currentUser()
    {
        try { Object u = Auth.user(); return u instanceof User ? (User) u : null; }
        catch (Exception e) { return null; }
    }

    private Deployment find(int id)
    {
        Map<String, App> apps = appsById();
        return engine().findAll().stream()
                .filter(d -> String.valueOf(d.getId()).equals(String.valueOf(id)))
                .filter(d -> canAccess(apps, d))
                .findFirst()
                .orElse(null);
    }
}