package fr.kainovaii.obsideploy.app.http.controllers;

import com.obsidian.core.database.DB;
import com.obsidian.core.http.controller.BaseController;
import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.http.middleware.annotations.Before;
import com.obsidian.core.routing.methods.DELETE;
import com.obsidian.core.routing.methods.GET;
import fr.kainovaii.obsideploy.app.http.middlewares.AppOwnerMiddleware;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.routing.methods.PUT;
import com.obsidian.core.security.role.HasRole;
import com.obsidian.core.security.user.RequireLogin;
import fr.kainovaii.obsideploy.app.deployment.DeploymentEngine;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.deployment.monitor.ContainerMetricsSnapshot;
import fr.kainovaii.obsideploy.app.http.Json;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Deployment;
import fr.kainovaii.obsideploy.app.models.User;
import fr.kainovaii.obsideploy.app.services.AppService;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import fr.kainovaii.obsideploy.app.services.AppEnvService;
import spark.Request;
import spark.Response;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/** Everything under /api/apps/** */
@Controller
@RequireLogin
public class AppController extends BaseController
{
    private final AppRepository appRepository = new AppRepository();
    private final AppEnvService envService = new AppEnvService();

    private DeploymentEngine engine()
    {
        return DeploymentRuntimeHolder.get().deploymentEngine();
    }

    @GET(value = "/api/apps", name = "apps.index")
    private Object index(Request req, Response res)
    {
        List<Map<String, Object>> apps = DB.withConnection(() ->
                appRepository.findAll().stream().map(this::toPayload).toList()
        );
        return Json.send(res, 200, Map.of("apps", apps));
    }

    @POST(value = "/api/apps", name = "apps.store")
    private Object store(Request req, Response res)
    {
        Map<String, Object> body = parseBody(req.body());

        String slug = str(body, "slug");
        String name = str(body, "name");
        String repoUrl = str(body, "repo_url", "repoUrl");

        if (slug == null || name == null || repoUrl == null)
        {
            return Json.send(res, 400, Map.of("error", "Fields 'slug', 'name', and 'repo_url' are required"));
        }
        if (!slug.matches("[a-z0-9]([a-z0-9-]*[a-z0-9])?"))
        {
            return Json.send(res, 400, Map.of("error", "'slug' must be lowercase letters, digits and dashes"));
        }
        if (!AppService.isValidRepoUrl(repoUrl))
        {
            return Json.send(res, 400, Map.of("error", "Invalid 'repo_url': use an https://, http://, ssh:// or git@host:path URL"));
        }

        String branch = orDefault(str(body, "branch"), "main");
        String dockerfile = orDefault(str(body, "dockerfile_path", "dockerfilePath"), "Dockerfile");
        String context = orDefault(str(body, "context_path", "contextPath"), ".");
        int port = intOrDefault(first(body, "internal_port", "internalPort"), 8080);
        String subdomain = orDefault(str(body, "subdomain"), slug + ".localhost");

        if (DB.withConnection(() -> appRepository.findBySlug(slug)) != null)
        {
            return Json.send(res, 409, Map.of("error", "An app with this slug already exists"));
        }

        // Per-user app limit (ADMIN or max_apps = 0 → unlimited)
        User me = getLoggedUser();
        Long myId = me == null ? null : ((Number) me.getId()).longValue();
        if (me != null && !"ADMIN".equals(me.getRole()))
        {
            int max = me.getInteger("max_apps") == null ? 3 : me.getInteger("max_apps");
            long owned = DB.withConnection(() -> appRepository.findAll().stream()
                    .filter(a -> a.get("owner_id") != null && ((Number) a.get("owner_id")).longValue() == myId)
                    .count());
            if (max > 0 && owned >= max)
            {
                return Json.send(res, 403, Map.of("error", "App limit reached (" + max + "). Ask an admin to raise it."));
            }
        }

        App created = DB.withTransaction(() -> {
            App app = appRepository.create(slug, name, repoUrl, branch, dockerfile, context, port, subdomain);
            if (myId != null) { app.set("owner_id", myId); app.saveIt(); }
            return app;
        });

        return Json.send(res, 201, toPayload(created));
    }

    @Before(AppOwnerMiddleware.class)
    @DELETE(value = "/api/apps/:slug", name = "apps.delete.api")
    private Object delete(Request req, Response res)
    {
        String slug = req.params(":slug");
        if (!engine().deleteApp(slug))
        {
            return Json.send(res, 404, Map.of("error", "App not found"));
        }
        return Json.send(res, 200, Map.of("slug", slug, "deleted", true));
    }

    @Before(AppOwnerMiddleware.class)
    @POST(value = "/api/apps/:slug/deploy", name = "apps.deploy")
    private Object deploy(Request req, Response res)
    {
        String slug = req.params(":slug");
        try
        {
            Deployment dep = engine().enqueueDeployment(slug);
            String id = dep.getJobId() != null ? dep.getJobId() : String.valueOf(dep.getId());

            return Json.send(res, 202, Map.of(
                    "id", id,
                    "deploymentId", id,
                    "slug", slug,
                    "status", dep.getStatus() != null ? dep.getStatus() : "QUEUED"
            ));
        }
        catch (IllegalArgumentException e)
        {
            return Json.send(res, 404, Map.of("error", e.getMessage()));
        }
        catch (Exception e)
        {
            return Json.send(res, 500, Map.of("error", message(e, "Deploy failed")));
        }
    }

    @Before(AppOwnerMiddleware.class)
    @GET(value = "/api/apps/:slug/container/logs", name = "apps.container.logs.api")
    private Object containerLogs(Request req, Response res)
    {
        String slug = req.params(":slug");

        int tail = intOrDefault(req.queryParams("tail"), 200);
        if (tail <= 0 || tail > 2000)
        {
            tail = 200;
        }

        try
        {
            List<String> lines = engine().containerLogs(slug, tail);
            return Json.send(res, 200, Map.of("slug", slug, "lines", lines));
        }
        catch (NoSuchElementException e)
        {
            return Json.send(res, 404, Map.of("error", e.getMessage()));
        }
        catch (Exception e)
        {
            return Json.send(res, 500, Map.of("error", message(e, "Failed to read container logs")));
        }
    }

    @Before(AppOwnerMiddleware.class)
    @GET(value = "/api/apps/:slug/metrics", name = "apps.metrics.api")
    private Object metrics(Request req, Response res)
    {
        ContainerMetricsSnapshot snapshot = DeploymentRuntimeHolder.get().monitorCollector().latestForApp(req.params(":slug"));
        if (snapshot == null)
        {
            return Json.send(res, 404, Map.of("error", "Metrics not available"));
        }
        return Json.send(res, 200, snapshot);
    }

    /** Names only: values are never returned. */
    @Before(AppOwnerMiddleware.class)
    @GET(value = "/api/apps/:slug/env", name = "apps.env.index")
    private Object envIndex(Request req, Response res)
    {
        String slug = req.params(":slug");
        List<String> names = envService.listNames(slug);
        if (names == null)
        {
            return Json.send(res, 404, Map.of("error", "App not found"));
        }
        return Json.send(res, 200, Map.of("slug", slug, "keys", names));
    }

    /** Body: {"value": "..."}. Takes effect on the next deploy. */
    @Before(AppOwnerMiddleware.class)
    @PUT(value = "/api/apps/:slug/env/:name", name = "apps.env.set")
    private Object envSet(Request req, Response res)
    {
        String slug = req.params(":slug");
        String name = req.params(":name");
        Object value = parseBody(req.body()).get("value");
        try
        {
            if (!envService.set(slug, name, value == null ? "" : String.valueOf(value)))
            {
                return Json.send(res, 404, Map.of("error", "App not found"));
            }
            return Json.send(res, 200, Map.of("slug", slug, "key", name, "saved", true, "appliesOn", "next deploy"));
        }
        catch (IllegalArgumentException e)
        {
            return Json.send(res, 400, Map.of("error", e.getMessage()));
        }
    }

    @Before(AppOwnerMiddleware.class)
    @DELETE(value = "/api/apps/:slug/env/:name", name = "apps.env.delete")
    private Object envDelete(Request req, Response res)
    {
        String slug = req.params(":slug");
        String name = req.params(":name");
        if (!envService.remove(slug, name))
        {
            return Json.send(res, 404, Map.of("error", "Variable not found"));
        }
        return Json.send(res, 200, Map.of("slug", slug, "key", name, "deleted", true, "appliesOn", "next deploy"));
    }

    private Map<String, Object> toPayload(App app)
    {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", app.getId());
        map.put("slug", app.getSlug());
        map.put("name", app.getName());
        map.put("repo_url", app.getRepoUrl());
        map.put("branch", app.getBranch());
        map.put("dockerfile_path", app.getDockerfilePath());
        map.put("context_path", app.getContextPath());
        map.put("internal_port", app.getInternalPort());
        map.put("subdomain", app.getSubdomain());
        map.put("active_container_id", app.getActiveContainerId());
        return map;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseBody(String raw)
    {
        if (raw == null || raw.isBlank())
        {
            return Map.of();
        }
        try
        {
            Map<String, Object> parsed = Json.gson().fromJson(raw, Map.class);
            return parsed != null ? parsed : Map.of();
        }
        catch (Exception e)
        {
            return Map.of();
        }
    }

    private Object first(Map<String, Object> body, String... keys)
    {
        for (String key : keys)
        {
            if (body.get(key) != null)
            {
                return body.get(key);
            }
        }
        return null;
    }

    private String str(Map<String, Object> body, String... keys)
    {
        Object val = first(body, keys);
        if (val == null)
        {
            return null;
        }
        String s = String.valueOf(val).trim();
        return s.isEmpty() ? null : s;
    }

    private String orDefault(String val, String fallback)
    {
        return val != null ? val : fallback;
    }

    private int intOrDefault(Object val, int fallback)
    {
        if (val instanceof Number n)
        {
            return n.intValue();
        }
        if (val != null)
        {
            try
            {
                return Integer.parseInt(String.valueOf(val).trim());
            }
            catch (NumberFormatException ignored)
            {
            }
        }
        return fallback;
    }

    private String message(Exception e, String fallback)
    {
        return e.getMessage() != null ? e.getMessage() : fallback;
    }
}