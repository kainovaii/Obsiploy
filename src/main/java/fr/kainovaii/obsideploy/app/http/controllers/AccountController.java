package fr.kainovaii.obsideploy.app.http.controllers;

import com.obsidian.core.database.DB;
import com.obsidian.core.di.annotations.Inject;
import com.obsidian.core.http.controller.BaseController;
import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.auth.Auth;
import com.obsidian.core.security.auth.LoginLockedException;
import com.obsidian.core.security.csrf.annotations.CsrfProtect;
import com.obsidian.core.security.user.RequireLogin;
import fr.kainovaii.obsideploy.app.models.User;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import fr.kainovaii.obsideploy.app.repository.UserRepository;
import spark.Request;
import spark.Response;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Personal space: account info and password change. */
@Controller
@RequireLogin
public class AccountController extends BaseController
{
    @Inject
    UserRepository userRepository;

    private final AppRepository appRepository = new AppRepository();

    @GET(value = "/account", name = "account.index")
    private Object index(Request req, Response res)
    {
        User me = currentUser();
        Map<String, Object> m = new HashMap<>();
        if (me == null)
        {
            m.put("username", "");
            m.put("role", "");
            m.put("appsCount", "0");
            m.put("appsLimit", "");
            return render("account.html", m);
        }

        long myId = ((Number) me.getId()).longValue();
        long owned = DB.withConnection(() -> appRepository.findAll().stream()
                .filter(a -> a.get("owner_id") != null && ((Number) a.get("owner_id")).longValue() == myId)
                .count());
        Integer max = me.getInteger("max_apps");
        boolean unlimited = "ADMIN".equals(me.getRole()) || max == null || max == 0;

        m.put("username", me.getUsername());
        m.put("role", me.getRole() == null ? "USER" : me.getRole());
        m.put("appsCount", String.valueOf(owned));
        m.put("appsLimit", unlimited ? "unlimited" : String.valueOf(max));
        return render("account.html", m);
    }

    @POST(value = "/account/password", name = "account.password")
    @CsrfProtect
    private Object changePassword(Request req, Response res)
    {
        User me = currentUser();
        if (me == null) return redirectWithError("Not logged in.", "/login");

        String current = Optional.ofNullable(req.queryParams("current")).orElse("");
        String next = Optional.ofNullable(req.queryParams("password")).orElse("");
        String confirm = Optional.ofNullable(req.queryParams("password_confirmation")).orElse("");

        if (next.length() < 8)
            return redirectWithError("New password must be at least 8 characters.", "/account");
        if (!next.equals(confirm))
            return redirectWithError("Password confirmation does not match.", "/account");
        if (next.equals(current))
            return redirectWithError("New password must be different from the current one.", "/account");

        // Verify the current password through the normal login path (also counts toward the lockout).
        try
        {
            if (!Auth.login(me.getUsername(), current))
                return redirectWithError("Current password is incorrect.", "/account");
        }
        catch (LoginLockedException e)
        {
            return redirectWithError(e.getMessage(), "/account");
        }

        long myId = ((Number) me.getId()).longValue();
        DB.withTransaction(() -> {
            User fresh = userRepository.findById(myId);
            fresh.set("password", Auth.hashPassword(next));
            fresh.saveIt();
            return null;
        });
        return redirectWithSuccess("Password updated.", "/account");
    }

    private User currentUser()
    {
        try { Object u = Auth.user(); return u instanceof User ? (User) u : null; }
        catch (Exception e) { return null; }
    }
}