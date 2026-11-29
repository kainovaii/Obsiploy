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
import fr.kainovaii.obsideploy.app.deployment.docker.Docker;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Node;
import fr.kainovaii.obsideploy.app.models.User;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import fr.kainovaii.obsideploy.app.repository.NodeRepository;
import fr.kainovaii.obsideploy.app.repository.UserRepository;
import spark.Request;
import spark.Response;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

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

    @Inject
    NodeRepository nodeRepository;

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

            String state = docker(10, "inspect", "-f", "{{.State.Status}}", cid);
            boolean isRunning = "running".equals(state);
            if (isRunning) running++;

            String cpu = "—", mem = "—", route = "";
            if (isRunning)
            {
                String stats = docker(15, "stats", "--no-stream", "--format", "{{.CPUPerc}}|{{.MemUsage}}", cid);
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
        String out = docker(45, "stop", cid);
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

    // ───────────────────────── Nodes ─────────────────────────

    @GET(value = "/admin/nodes", name = "admin.nodes")
    private Object nodes(Request req, Response res)
    {
        List<App> apps = DB.withConnection(() -> new ArrayList<>(appRepository.findAll()));
        List<Node> nodes = DB.withConnection(() -> new ArrayList<>(nodeRepository.findAll()));

        List<Map<String, Object>> rows = new ArrayList<>();
        List<CompletableFuture<Map<String, Object>>> probes = new ArrayList<>();

        // the local daemon is implicit: apps with node_id = null live there
        rows.add(nodeRow("local", "local", "", env("PUBLIC_HOST", "localhost"), true, true, countApps(apps, null)));
        probes.add(CompletableFuture.supplyAsync(() -> probe("")));

        for (Node n : nodes)
        {
            long id = ((Number) n.getId()).longValue();
            rows.add(nodeRow(String.valueOf(id), n.getName(), n.getSshHost(), n.getPublicHost(), n.isEnabled(), false, countApps(apps, id)));
            String ssh = n.getSshHost();
            probes.add(CompletableFuture.supplyAsync(() -> probe(ssh)));
        }

        // probes run in parallel, each one is bounded by its own timeout
        for (int i = 0; i < rows.size(); i++)
        {
            rows.get(i).putAll(probes.get(i).join());
        }

        Map<String, Object> m = base(req);
        m.put("nodes", rows);
        return render("admin/nodes.html", m);
    }

    @POST(value = "/admin/nodes", name = "admin.nodes.create")
    @CsrfProtect
    private Object createNode(Request req, Response res)
    {
        String name = Optional.ofNullable(req.queryParams("name")).orElse("").trim().toLowerCase();
        String ssh = Optional.ofNullable(req.queryParams("ssh_host")).orElse("").trim();
        String pub = Optional.ofNullable(req.queryParams("public_host")).orElse("").trim();

        if (!name.matches("[a-z0-9][a-z0-9-]{0,30}") || "local".equals(name))
            return back(res, "/admin/nodes", "error", "Name: lowercase letters, digits and dashes (not 'local').");
        if (!pub.matches("[A-Za-z0-9.-]{1,253}"))
            return back(res, "/admin/nodes", "error", "Public host: a hostname or IP address.");
        try { Docker.forHost(ssh); }
        catch (IllegalArgumentException e)
        {
            return back(res, "/admin/nodes", "error", "SSH address must look like ssh://user@host.");
        }
        if (ssh.isBlank())
            return back(res, "/admin/nodes", "error", "SSH address is required.");
        if (DB.withConnection(() -> nodeRepository.findByName(name)) != null)
            return back(res, "/admin/nodes", "error", "A node with this name already exists.");

        // never register a node we can't talk to
        Map<String, Object> p = probe(ssh);
        if (!(Boolean) p.get("online"))
            return back(res, "/admin/nodes", "error",
                    "Can't reach " + ssh + ": check the SSH key, known_hosts (connect once by hand), Docker and the firewall.");

        DB.withTransaction(() -> nodeRepository.create(name, ssh, pub));
        return back(res, "/admin/nodes", "notice", "Node " + name + " added (Docker " + p.get("version") + ").");
    }

    @POST(value = "/admin/nodes/:id/test", name = "admin.nodes.test")
    @CsrfProtect
    private Object testNode(Request req, Response res)
    {
        String ssh;
        String label;
        if ("local".equals(req.params(":id")))
        {
            ssh = "";
            label = "local";
        }
        else
        {
            Node n = findNode(req.params(":id"));
            if (n == null) return back(res, "/admin/nodes", "error", "Node not found.");
            ssh = n.getSshHost();
            label = n.getName();
        }
        Map<String, Object> p = probe(ssh);
        return (Boolean) p.get("online")
                ? back(res, "/admin/nodes", "notice", label + " is online: Docker " + p.get("version") + " (" + p.get("ms") + " ms).")
                : back(res, "/admin/nodes", "error", label + " is unreachable.");
    }

    @POST(value = "/admin/nodes/:id/toggle", name = "admin.nodes.toggle")
    @CsrfProtect
    private Object toggleNode(Request req, Response res)
    {
        Node n = findNode(req.params(":id"));
        if (n == null) return back(res, "/admin/nodes", "error", "Node not found.");

        boolean enable = !n.isEnabled();
        DB.withTransaction(() -> { n.set("enabled", enable ? 1 : 0); n.saveIt(); return null; });
        return back(res, "/admin/nodes", "notice",
                n.getName() + (enable ? " enabled." : " disabled: it won't be offered for new apps (existing apps keep running)."));
    }

    @POST(value = "/admin/nodes/:id/delete", name = "admin.nodes.delete")
    @CsrfProtect
    private Object deleteNode(Request req, Response res)
    {
        Node n = findNode(req.params(":id"));
        if (n == null) return back(res, "/admin/nodes", "error", "Node not found.");

        long id = ((Number) n.getId()).longValue();
        List<App> apps = DB.withConnection(() -> new ArrayList<>(appRepository.findAll()));
        long used = countApps(apps, id);
        if (used > 0)
            return back(res, "/admin/nodes", "error", n.getName() + " still hosts " + used + " app(s): move or delete them first.");

        String name = n.getName();
        DB.withTransaction(() -> { n.delete(); return null; });
        return back(res, "/admin/nodes", "notice", "Node " + name + " removed.");
    }

    private Node findNode(String rawId)
    {
        try { return DB.withConnection(() -> nodeRepository.findById(Long.parseLong(rawId))); }
        catch (Exception e) { return null; }
    }

    /** Apps hosted on a node (null = local daemon). */
    private static long countApps(List<App> apps, Long nodeId)
    {
        return apps.stream().filter(a -> {
            Object v = a.get("node_id");
            return nodeId == null ? v == null : v != null && ((Number) v).longValue() == nodeId;
        }).count();
    }

    private static Map<String, Object> nodeRow(String id, String name, String ssh, String pub, boolean enabled, boolean local, long apps)
    {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", id);
        r.put("name", name);
        r.put("sshHost", ssh);
        r.put("publicHost", pub);
        r.put("enabled", enabled);
        r.put("local", local);
        r.put("apps", apps);
        return r;
    }

    /** docker version on the node ("" = local daemon): online flag, server version, round-trip in ms. */
    private static Map<String, Object> probe(String sshHost)
    {
        Map<String, Object> r = new LinkedHashMap<>();
        long t = System.nanoTime();
        String version = null;
        try { version = Docker.forHost(sshHost).run(10, "version", "-f", "{{.Server.Version}}"); }
        catch (Exception ignored) {}
        boolean ok = version != null && !version.isBlank();
        r.put("online", ok);
        r.put("version", ok ? version : "");
        r.put("ms", ok ? (System.nanoTime() - t) / 1_000_000 : 0L);
        return r;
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
        String ver = docker(10, "version", "-f", "{{.Server.Version}}");
        m.put("dockerVersion", ver == null ? "unreachable" : ver);
        return render("admin/settings.html", m);
    }

    @POST(value = "/admin/maintenance/reload-caddy", name = "admin.maintenance.caddy")
    @CsrfProtect
    private Object reloadCaddy(Request req, Response res)
    {
        if (PortMode.enabled())
            return back(res, "/admin/settings", "error", "Caddy is not used in port mode.");
        String out = docker(30, "exec", "caddy", "caddy", "reload", "--config", "/etc/caddy/Caddyfile");
        return out == null
                ? back(res, "/admin/settings", "error", "Caddy reload failed.")
                : back(res, "/admin/settings", "notice", "Caddy reloaded.");
    }

    @POST(value = "/admin/maintenance/prune-images", name = "admin.maintenance.prune")
    @CsrfProtect
    private Object pruneImages(Request req, Response res)
    {
        String out = docker(120, "image", "prune", "-f");
        if (out == null) return back(res, "/admin/settings", "error", "Image prune failed.");
        String last = out.lines().reduce((a, b) -> b).orElse("Done.");
        return back(res, "/admin/settings", "notice", last);
    }

    // ───────────────────────── Helpers ─────────────────────────

    private Map<String, Object> base(Request req)
    {
        Map<String, Object> m = new HashMap<>();
        String dockerVer = docker(10, "version", "-f", "{{.Server.Version}}");
        boolean dockerOk = dockerVer != null && !dockerVer.isBlank();
        boolean proxyOk;
        String proxyStatus;
        if (PortMode.enabled()) { proxyOk = true; proxyStatus = "port mode"; }
        else {
            String s = docker(10, "inspect", "-f", "{{.State.Status}}", "caddy");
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
        m.put("error", "");     // messages go through flash() now
        m.put("notice", "");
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

    /** Redirects with a flash message ("error" → red, anything else → success). */
    private Object back(Response res, String path, String key, String msg)
    {
        return "error".equals(key)
                ? redirectWithError(msg, path)
                : redirectWithSuccess(msg, path);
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

    private static String docker(int timeoutSec, String... args)
    {
        return Docker.local().run(timeoutSec, args);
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