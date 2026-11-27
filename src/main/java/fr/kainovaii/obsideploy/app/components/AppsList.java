package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.livecomponents.*;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.State;
import com.obsidian.core.livecomponents.core.ComponentResponse;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Deployment;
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

    private final AppService appService = new AppService();

    @Action
    public void toggleCreate()
    {
        showCreate = !showCreate;
        error = "";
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
            appService.create(slug, name, repoUrl, branch, dockerfilePath, contextPath, parsePort(internalPort), subdomain);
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
            if (app == null)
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
            if (app == null || !DeploymentRuntimeHolder.get().deploymentEngine().deleteApp(app.getSlug()))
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
        for (App app : appService.findAll())
        {
            String container = app.getActiveContainerId() == null ? "" : app.getActiveContainerId().trim();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", app.getId());
            m.put("slug", app.getSlug());
            m.put("name", app.getName());
            m.put("subdomain", app.getSubdomain());
            m.put("container", container.isEmpty() ? "none" : container.substring(0, Math.min(12, container.length())));
            out.add(m);
        }
        return out;
    }

    public boolean isShowCreate() { return showCreate; }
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
    }
}
