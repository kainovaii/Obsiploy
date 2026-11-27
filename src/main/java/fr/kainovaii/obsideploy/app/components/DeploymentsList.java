package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.livecomponents.*;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.State;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.deployment.DeploymentEngine;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.deployment.DeploymentStatus;
import fr.kainovaii.obsideploy.app.models.Deployment;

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
        for (Deployment d : engine().findAll())
        {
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
            m.put("app", "app #" + d.getAppId());
            m.put("container", container.isEmpty() ? "none" : container.substring(0, Math.min(12, container.length())));
            m.put("canBreak", !status.equals("BROKEN") && !status.equals("FAILED"));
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

    private Deployment find(int id)
    {
        return engine().findAll().stream()
                .filter(d -> String.valueOf(d.getId()).equals(String.valueOf(id)))
                .findFirst()
                .orElse(null);
    }
}
