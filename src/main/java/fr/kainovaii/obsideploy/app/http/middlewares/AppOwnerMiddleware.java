package fr.kainovaii.obsideploy.app.http.middlewares;

import com.obsidian.core.database.DB;
import com.obsidian.core.http.middleware.Middleware;   // adjust import if needed
import com.obsidian.core.security.auth.Auth;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.User;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import spark.Request;
import spark.Response;

/**
 * Blocks access to /apps/:slug/** and /api/apps/:slug/** unless the user is an ADMIN
 * or owns the app. Apps without owner are admin-only.
 */
public class AppOwnerMiddleware implements Middleware
{
    private final AppRepository appRepository = new AppRepository();

    @Override
    public void handle(Request req, Response res) throws Exception
    {
        User me = currentUser();
        if (me == null || "ADMIN".equals(me.getRole())) return;   // @RequireLogin handles anonymous

        String slug = slugFromPath(req.pathInfo());
        if (slug == null) return;

        App app = DB.withConnection(() -> appRepository.findBySlug(slug));
        if (app == null) return;                                   // let the controller answer 404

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
        throw new Exception("Forbidden: not the owner of " + slug);
    }

    /** /apps/<slug>/... or /api/apps/<slug>/... */
    private static String slugFromPath(String path)
    {
        String[] p = path.split("/");
        for (int i = 0; i < p.length - 1; i++)
        {
            if ("apps".equals(p[i]) && !p[i + 1].isBlank()) return p[i + 1];
        }
        return null;
    }

    private static User currentUser()
    {
        try { Object u = Auth.user(); return u instanceof User ? (User) u : null; }
        catch (Exception e) { return null; }
    }
}