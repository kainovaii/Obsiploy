package fr.kainovaii.obsideploy.app.http.controllers.admin;

import com.obsidian.core.database.DB;
import com.obsidian.core.di.annotations.Inject;
import com.obsidian.core.http.controller.BaseController;
import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.auth.Auth;
import com.obsidian.core.security.csrf.annotations.CsrfProtect;
import com.obsidian.core.security.role.HasRole;
import fr.kainovaii.obsideploy.app.deployment.PortMode;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.User;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import fr.kainovaii.obsideploy.app.repository.UserRepository;
import spark.Request;
import spark.Response;

import java.lang.management.ManagementFactory;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static spark.Spark.halt;

/**
 * Admin console: /admin (overview), /admin/users, /admin/settings.
 * Apps are shared; owner_id only feeds the per-user app limit. Settings come from env vars (read-only).
 */
@Controller
@HasRole("ADMIN")
public class AdminController extends BaseController
{
    @Inject
    UserRepository userRepository;

    private final AppRepository appRepository = new AppRepository();

    @GET(value = "/admin", name = "admin.index")
    private Object index(Request req, Response res)
    {
        Map<String, Object> m = base(req);

        List<Map<String, Object>> containers = new ArrayList<>();
        int running = 0;
        int totalApps;

        List<App> apps = DB.withConnection(() -> new ArrayList<>(appRepository.findAll()));
        totalApps = apps.size();

        String host = env("PUBLIC_HOST", "localhost");
        for (App app : apps)
        {
            String cid = app.getActiveContainerId();
            if (cid == null || cid.isBlank()) continue;

            String state = sh(10, "docker", "inspect", "-f", "{{.State.Status}}", cid);
            boolean isRunning = "running".equals(state);
            if (isRunning) running++;

            String cpu = "—", mem = "—", route = "";
            if (isRunning)
            {
                String stats = sh(15, "docker", "stats", "--no-stream", "--format", "{{.CPUPerc}}|{{.MemUsage}}", cid);
                if (stats != null && stats.contains("|"))
                {
                    String[] p = stats.split("\\|", 2);
                    cpu = p[0].trim();
                    mem = p[1].split("/")[0].trim();
                }
                try {
                    String port = PortMode.hostPort(cid, app.getInternalPort());
                    if (port != null && !port.isBlank()) route = host + ":" + port;
                } catch (Exception ignored) {}
            }

            Map<String, Object> c = new LinkedHashMap<>();
            c.put("id", app.getId());
            c.put("slug", app.getSlug());
            c.put("domain", route);
            c.put("running", isRunning);
            c.put("state", state == null || state.isBlank() ? "missing" : state);
            c.put("cpu", cpu);
            c.put("memory", mem);
            containers.add(c);
        }

        List<User> users = DB.withConnection(() -> new ArrayList<>(userRepository.findAll()));
        long admins = users.stream().filter(u -> "ADMIN".equals(u.getRole())).count();

        com.sun.management.OperatingSystemMXBean os =
                (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        long total = os.getTotalMemorySize();
        long used = total - os.getFreeMemorySize();
        double load = os.getCpuLoad();

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalApps", totalApps);
        stats.put("runningContainers", running);
        stats.put("totalUsers", users.size());
        stats.put("adminUsers", admins);
        stats.put("cpuUsage", load < 0 ? "n/a" : String.format("%.0f%%", load * 100));
        stats.put("cpuCores", os.getAvailableProcessors());
        stats.put("memUsed", human(used));
        stats.put("memTotal", human(total));

        m.put("stats", stats);
        m.put("containers", containers);
        return render("admin/home.html", m);
    }

    @POST(value = "/admin/containers/:id/stop", name = "admin.containers.stop")
    @CsrfProtect
    private Object stopContainer(Request req, Response res)
    {
        App app = DB.withConnection(() -> appRepository.findBy("id", req.params(":id")));
        if (app == null) return back(res, "/admin", "error", "App not found.");

        String cid = app.getActiveContainerId();
        if (cid == null || cid.isBlank()) return back(res, "/admin", "error", "No container for this app.");

        // Only the container Obsiploy itself recorded for this app can be stopped from here.
        String out = sh(45, "docker", "stop", cid);
        return out == null
                ? back(res, "/admin", "error", "docker stop failed for " + app.getSlug() + ".")
                : back(res, "/admin", "notice", app.getSlug() + " stopped.");
    }

    // ───────────────────────── Users ─────────────────────────

    @GET(value = "/admin/users", name = "admin.users")
    private Object users(Request req, Response res)
    {
        String q = Optional.ofNullable(req.queryParams("q")).orElse("").trim().toLowerCase();

        List<Map<String, Object>> rows = new ArrayList<>();
        DB.withConnection(() -> {
            for (User u : userRepository.findAll())
            {
                if (!q.isEmpty() && !u.getUsername().toLowerCase().contains(q)) continue;
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("id", u.getId());
                r.put("username", u.getUsername());
                r.put("role", u.getRole() == null ? "USER" : u.getRole());
                r.put("self", u.getUsername().equals(currentUsername()));
                r.put("maxApps", u.getInteger("max_apps") == null ? 3 : u.getInteger("max_apps"));
                long uid = ((Number) u.getId()).longValue();
                r.put("appsCount", appRepository.findAll().stream()
                        .filter(a -> a.get("owner_id") != null && ((Number) a.get("owner_id")).longValue() == uid).count());
                rows.add(r);
            }
            return null;
        });

        Map<String, Object> m = base(req);
        m.put("users", rows);
        m.put("search", q);
        return render("admin/users.html", m);
    }

    @POST(value = "/admin/users", name = "admin.users.create")
    @CsrfProtect
    private Object createUser(Request req, Response res)
    {
        String username = Optional.ofNullable(req.queryParams("username")).orElse("").trim();
        String password = Optional.ofNullable(req.queryParams("password")).orElse("");
        String role = "ADMIN".equals(req.queryParams("role")) ? "ADMIN" : "USER";

        if (!username.matches("[A-Za-z0-9_.-]{3,32}"))
            return back(res, "/admin/users", "error", "Username: 3-32 chars (letters, digits, _ . -).");
        if (password.length() < 8)
            return back(res, "/admin/users", "error", "Password must be at least 8 characters.");
        if (DB.withConnection(() -> userRepository.findByUsername(username)) != null)
            return back(res, "/admin/users", "error", "Username already taken.");

        DB.withTransaction(() -> {
            User u = userRepository.create(username, Auth.hashPassword(password));
            if (!"USER".equals(role)) { u.set("role", role); u.saveIt(); }
            return null;
        });
        return back(res, "/admin/users", "notice", "User " + username + " created.");
    }

    @POST(value = "/admin/users/:id/role", name = "admin.users.role")
    @CsrfProtect
    private Object toggleRole(Request req, Response res)
    {
        User u = DB.withConnection(() -> userRepository.findById(req.params(":id")));
        if (u == null) return back(res, "/admin/users", "error", "User not found.");

        boolean demote = "ADMIN".equals(u.getRole());
        if (demote && u.getUsername().equals(currentUsername()))
            return back(res, "/admin/users", "error", "You can't demote yourself.");
        if (demote && adminCount() <= 1)
            return back(res, "/admin/users", "error", "Can't demote the last admin.");

        DB.withTransaction(() -> { u.set("role", demote ? "USER" : "ADMIN"); u.saveIt(); return null; });
        return back(res, "/admin/users", "notice", u.getUsername() + " is now " + (demote ? "USER" : "ADMIN") + ".");
    }

    @POST(value = "/admin/users/:id/max-apps", name = "admin.users.maxapps")
    @CsrfProtect
    private Object setMaxApps(Request req, Response res)
    {
        User u = DB.withConnection(() -> userRepository.findById(req.params(":id")));
        if (u == null) return back(res, "/admin/users", "error", "User not found.");
        int max;
        try { max = Integer.parseInt(req.queryParams("maxApps").trim()); }
        catch (Exception e) { return back(res, "/admin/users", "error", "Invalid number."); }
        if (max < 0 || max > 1000) return back(res, "/admin/users", "error", "Max apps: 0 (unlimited) to 1000.");

        DB.withTransaction(() -> { u.set("max_apps", max); u.saveIt(); return null; });
        return back(res, "/admin/users", "notice", u.getUsername() + ": max apps = " + (max == 0 ? "unlimited" : max) + ".");
    }

    @POST(value = "/admin/users/:id/delete", name = "admin.users.delete")
    @CsrfProtect
    private Object deleteUser(Request req, Response res)
    {
        User u = DB.withConnection(() -> userRepository.findById(req.params(":id")));
        if (u == null) return back(res, "/admin/users", "error", "User not found.");

        if (u.getUsername().equals(currentUsername()))
            return back(res, "/admin/users", "error", "You can't delete your own account.");
        if ("ADMIN".equals(u.getRole()) && adminCount() <= 1)
            return back(res, "/admin/users", "error", "Can't delete the last admin.");

        String name = u.getUsername();
        DB.withTransaction(() -> { u.delete(); return null; });
        return back(res, "/admin/users", "notice", "User " + name + " deleted.");
    }

    // ───────────────────────── System ─────────────────────────

    @GET(value = "/admin/settings", name = "admin.settings")
    private Object settings(Request req, Response res)
    {
        Map<String, Object> m = base(req);
        m.put("routeMode", PortMode.enabled() ? "port" : "caddy");
        m.put("portMode", PortMode.enabled());
        m.put("publicHost", env("PUBLIC_HOST", "localhost"));
        m.put("portBase", env("PORT_BASE", "20000"));
        m.put("dockerNetwork", env("DOCKER_NETWORK", "paas-net"));
        m.put("caddyRoutesDir", env("CADDY_ROUTES_DIR", "/etc/caddy/routes"));
        String ver = sh(10, "docker", "version", "-f", "{{.Server.Version}}");
        m.put("dockerVersion", ver == null ? "unreachable" : ver);
        return render("admin/settings.html", m);
    }

    @POST(value = "/admin/maintenance/reload-caddy", name = "admin.maintenance.caddy")
    @CsrfProtect
    private Object reloadCaddy(Request req, Response res)
    {
        if (PortMode.enabled())
            return back(res, "/admin/settings", "error", "Caddy is not used in port mode.");
        String out = sh(30, "docker", "exec", "caddy", "caddy", "reload", "--config", "/etc/caddy/Caddyfile");
        return out == null
                ? back(res, "/admin/settings", "error", "Caddy reload failed.")
                : back(res, "/admin/settings", "notice", "Caddy reloaded.");
    }

    @POST(value = "/admin/maintenance/prune-images", name = "admin.maintenance.prune")
    @CsrfProtect
    private Object pruneImages(Request req, Response res)
    {
        String out = sh(120, "docker", "image", "prune", "-f");
        if (out == null) return back(res, "/admin/settings", "error", "Image prune failed.");
        String last = out.lines().reduce((a, b) -> b).orElse("Done.");
        return back(res, "/admin/settings", "notice", last);
    }

    // ───────────────────────── Helpers ─────────────────────────

    private Map<String, Object> base(Request req)
    {
        Map<String, Object> m = new HashMap<>();
        String dockerVer = sh(10, "docker", "version", "-f", "{{.Server.Version}}");
        boolean dockerOk = dockerVer != null && !dockerVer.isBlank();
        boolean proxyOk;
        String proxyStatus;
        if (PortMode.enabled()) { proxyOk = true; proxyStatus = "port mode"; }
        else {
            String s = sh(10, "docker", "inspect", "-f", "{{.State.Status}}", "caddy");
            proxyOk = "running".equals(s);
            proxyStatus = s == null || s.isBlank() ? "missing" : s;
        }
        long up = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;

        m.put("healthy", dockerOk);
        m.put("host", env("PUBLIC_HOST", "localhost"));
        m.put("dockerOk", dockerOk);
        m.put("dockerStatus", dockerOk ? "v" + dockerVer : "unreachable");
        m.put("caddyOk", proxyOk);
        m.put("caddyStatus", proxyStatus);
        m.put("uptime", String.format("%dd %dh %dm", up / 86400, (up % 86400) / 3600, (up % 3600) / 60));
        m.put("error", Optional.ofNullable(req.queryParams("error")).orElse(""));
        m.put("notice", Optional.ofNullable(req.queryParams("notice")).orElse(""));
        return m;
    }

    private String currentUsername()
    {
        try { return getLoggedUser().getUsername(); } catch (Exception e) { return ""; }
    }

    private long adminCount()
    {
        return DB.withConnection(() -> userRepository.findAll().stream()
                .filter(u -> "ADMIN".equals(u.getRole())).count());
    }

    private Object back(Response res, String path, String key, String msg)
    {
        res.redirect(path + "?" + key + "=" + URLEncoder.encode(msg, StandardCharsets.UTF_8));
        halt();
        return null;
    }

    private static String env(String k, String def)
    {
        String v = System.getenv(k);
        return v == null || v.isBlank() ? def : v;
    }

    private static String human(long bytes)
    {
        double gb = bytes / 1024.0 / 1024.0 / 1024.0;
        return gb >= 1 ? String.format("%.1f GB", gb) : String.format("%.0f MB", bytes / 1024.0 / 1024.0);
    }

    /** Runs a command, returns trimmed stdout+stderr, or null on non-zero exit / timeout. */
    private static String sh(int timeoutSec, String... cmd)
    {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) { p.destroyForcibly(); return null; }
            return p.exitValue() == 0 ? out : null;
        } catch (Exception e) {
            return null;
        }
    }
}