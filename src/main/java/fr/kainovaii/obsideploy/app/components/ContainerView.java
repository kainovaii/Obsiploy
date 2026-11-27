package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.livecomponents.*;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.Prop;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;

import java.util.List;
import java.util.NoSuchElementException;

/** Container stdout/stderr (newest line at the bottom). Info and metrics live in ContainerSidebar. */
@LiveComponentImpl
public class ContainerView extends LiveComponent
{
    @Prop
    private String slug;

    @Action
    public void refresh()
    {
        // re-render only
    }

    public String getSlug() { return slug; }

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
}