package fr.kainovaii.obsideploy.app.security;

import com.obsidian.core.database.DB;
import com.obsidian.core.security.auth.Auth;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Deployment;
import fr.kainovaii.obsideploy.app.models.User;
import fr.kainovaii.obsideploy.app.repository.AppRepository;

import java.util.HashMap;
import java.util.Map;

/**
 * Single place for the "admin or owner of the app" rule.
 * Apps without owner are admin-only. If the logged user can't be resolved, access is not
 * restricted here (the routes/pages are already behind @RequireLogin).
 */
public final class AppAccess
{
    private static final AppRepository APPS = new AppRepository();

    private AppAccess() {}

    public static User currentUser()
    {
        try { Object u = Auth.user(); return u instanceof User ? (User) u : null; }
        catch (Exception e) { return null; }
    }

    public static boolean isAdmin()
    {
        User me = currentUser();
        return me == null || "ADMIN".equals(me.getRole());
    }

    public static boolean canAccess(App app)
    {
        if (app == null) return false;
        User me = currentUser();
        if (me == null || "ADMIN".equals(me.getRole())) return true;
        Object owner = app.get("owner_id");
        return owner != null && ((Number) owner).longValue() == ((Number) me.getId()).longValue();
    }

    public static boolean canAccessSlug(String slug)
    {
        if (slug == null || slug.isBlank()) return false;
        App app = DB.withConnection(() -> APPS.findBySlug(slug));
        return canAccess(app);
    }

    public static Map<String, App> appsById()
    {
        Map<String, App> m = new HashMap<>();
        DB.withConnection(() -> {
            for (App a : APPS.findAll()) m.put(String.valueOf(a.getId()), a);
            return null;
        });
        return m;
    }

    /** A deployment is accessible when its app is (deployments of deleted apps: admin only). */
    public static boolean canAccess(Map<String, App> apps, Deployment d)
    {
        if (isAdmin()) return true;
        return canAccess(apps.get(String.valueOf(d.getAppId())));
    }
}