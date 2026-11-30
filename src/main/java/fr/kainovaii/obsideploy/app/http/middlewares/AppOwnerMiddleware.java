package fr.kainovaii.obsideploy.app.http.middlewares;

import com.obsidian.core.database.DB;
import com.obsidian.core.http.middleware.Middleware;   // adjust import if needed
import com.obsidian.core.security.auth.Auth;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.deployment.PortMode;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Deployment;
import fr.kainovaii.obsideploy.app.models.User;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import spark.Request;
import spark.Response;

/**
 * Blocks access to an app's pages/API unless the user is an ADMIN or owns the app.
 * Handles /apps/:slug/**, /api/apps/:slug/** and /deployments/:id, /api/deployments/:id/**
 * (deployment → app lookup). Apps without owner are admin-only.
 */
public class AppOwnerMiddleware implements Middleware
{
    private final AppRepository appRepository = new AppRepository();

    @Override
    public void handle(Request req, Response res) throws Exception
    {
        PortMode.rememberHost(req);   // links to apps follow the host the browser uses (when PUBLIC_HOST is unset)

        User me = currentUser();
        if (me == null || "ADMIN".equals(me.getRole())) return;   // @RequireLogin handles anonymous

        App app = resolveApp(req.pathInfo());
        if (app == null) return;                                   // nothing to check / let the controller answer 404

        long myId = ((Number) me.getId()).longValue();
        Object owner = app.get("owner_id");
        if (owner != null && ((Number) owner).longValue() == myId) return;

        if (req.pathInfo().startsWith("/api/"))
        {
            res.status(403);
            res.type("application/json");
            res.body("{\"error\":\"Forbidden\"}");
        }
        else
        {
            res.redirect("/apps");
        }
        throw new Exception("Forbidden: not the owner of " + app.getSlug());
    }

    private App resolveApp(String path)
    {
        String[] p = path.split("/");
        for (int i = 0; i < p.length - 1; i++)
        {
            String next = p[i + 1];
            if (next.isBlank()) continue;

            if ("apps".equals(p[i]))
            {
                return DB.withConnection(() -> appRepository.findBySlug(next));
            }
            if ("deployments".equals(p[i]))
            {
                Deployment dep = DeploymentRuntimeHolder.get().deploymentEngine().findByJobId(next);
                if (dep == null) return null;
                return DB.withConnection(() -> appRepository.findById(dep.getAppId()));
            }
        }
        return null;
    }

    private static User currentUser()
    {
        try { Object u = Auth.user(); return u instanceof User ? (User) u : null; }
        catch (Exception e) { return null; }
    }
}