package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.database.DB;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Deployment;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import fr.kainovaii.obsideploy.app.security.AppAccess;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Banner shown on every page when the latest deployment of one of your apps FAILED.
 * State-based: it disappears by itself as soon as a newer deployment of that app succeeds
 * (or is started), so there is nothing to dismiss or persist.
 */
@LiveComponentImpl
public class FailureBanner extends LiveComponent
{
    private final AppRepository appRepository = new AppRepository();

    @Action
    public void refresh()
    {
        // re-render only
    }

    public List<Map<String, Object>> getFailures()
    {
        List<Map<String, Object>> out = new ArrayList<>();
        try
        {
            Map<String, App> apps = new HashMap<>();
            DB.withConnection(() -> {
                for (App a : appRepository.findAll()) apps.put(String.valueOf(a.getId()), a);
                return null;
            });

            // latest deployment per app (highest id)
            Map<String, Deployment> last = new LinkedHashMap<>();
            for (Deployment d : DeploymentRuntimeHolder.get().deploymentEngine().findAll())
            {
                String key = String.valueOf(d.getAppId());
                Deployment prev = last.get(key);
                if (prev == null || idOf(d) > idOf(prev)) last.put(key, d);
            }

            for (Map.Entry<String, Deployment> e : last.entrySet())
            {
                Deployment d = e.getValue();
                App app = apps.get(e.getKey());
                if (app == null || d.getStatus() == null || !"FAILED".equalsIgnoreCase(d.getStatus())) continue;
                if (!AppAccess.canAccess(app)) continue;

                Map<String, Object> m = new LinkedHashMap<>();
                m.put("slug", app.getSlug());
                m.put("jobId", d.getJobId() == null ? "" : d.getJobId());
                out.add(m);
            }
        }
        catch (Exception ignored)
        {
        }
        return out;
    }

    private static long idOf(Deployment d)
    {
        try { return Long.parseLong(String.valueOf(d.getId())); }
        catch (Exception e) { return 0L; }
    }

    @Override
    public String template() { return "components/failure-banner.html"; }
}