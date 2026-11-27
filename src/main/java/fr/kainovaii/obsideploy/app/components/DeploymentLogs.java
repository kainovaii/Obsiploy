package fr.kainovaii.obsideploy.app.components;
import com.obsidian.core.livecomponents.*;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.Prop;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.deployment.DeploymentEngine;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.models.Deployment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@LiveComponentImpl
public class DeploymentLogs extends LiveComponent
{
    @Prop
    private String deploymentId;

    private Deployment cached;
    private boolean loaded = false;

    private DeploymentEngine engine()
    {
        return DeploymentRuntimeHolder.get().deploymentEngine();
    }

    private Deployment deployment()
    {
        if (!loaded)
        {
            cached = engine().findByJobId(deploymentId);
            loaded = true;
        }
        return cached;
    }

    @Action
    public void refresh()
    {
        loaded = false;
    }

    public String getDeploymentId() { return deploymentId; }

    public boolean isFound() { return deployment() != null; }

    public String getStatus()
    {
        Deployment d = deployment();
        return d == null || d.getStatus() == null ? "NOT FOUND" : d.getStatus().toUpperCase();
    }

    public boolean isDone()
    {
        String s = getStatus();
        return s.equals("RUNNING") || s.equals("FAILED") || s.equals("BROKEN") || s.equals("NOT FOUND");
    }

    public boolean isBad()
    {
        String s = getStatus();
        return s.equals("FAILED") || s.equals("BROKEN");
    }

    public String getContainer()
    {
        Deployment d = deployment();
        String c = d == null || d.getContainerId() == null ? "" : d.getContainerId().trim();
        return c.isEmpty() ? "—" : c.substring(0, Math.min(12, c.length()));
    }

    public List<String> getLines()
    {
        return engine().getLogs(deploymentId).stream()
                .map(l -> l.replaceAll("\u001B\\[[;\\d]*[A-Za-z]", ""))
                .toList();
    }

    @Override
    public String template() { return "components/deployment-logs.html"; }
}
