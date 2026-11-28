package fr.kainovaii.obsideploy.app.http.controllers;

import com.obsidian.core.database.DB;
import com.obsidian.core.http.controller.BaseController;
import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.POST;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.http.Json;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Deployment;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import spark.Request;
import spark.Response;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * Git push webhook (GitHub / Gitea / Forgejo): POST /webhooks/:slug/:secret
 * Public on purpose (no login, no CSRF): the per-app secret in the URL is the authentication.
 */
@Controller
public class WebhookController extends BaseController
{
    private final AppRepository appRepository = new AppRepository();

    @POST(value = "/webhooks/:slug/:secret", name = "webhooks.push")
    private Object push(Request req, Response res)
    {
        String slug = req.params(":slug");
        String given = req.params(":secret");

        App app = DB.withConnection(() -> appRepository.findBySlug(slug));
        String secret = app == null ? null : app.getString("webhook_secret");

        // Same answer for unknown app / disabled webhook / wrong secret.
        if (secret == null || secret.isBlank() || !MessageDigest.isEqual(
                secret.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8)))
        {
            return Json.send(res, 404, Map.of("error", "Not found"));
        }

        String event = firstNonNull(req.headers("X-GitHub-Event"), req.headers("X-Gitea-Event"), req.headers("X-Gogs-Event"));
        if ("ping".equals(event))
        {
            return Json.send(res, 200, Map.of("status", "pong"));
        }
        if (event != null && !"push".equals(event))
        {
            return Json.send(res, 200, Map.of("status", "ignored", "reason", "event " + event));
        }

        // Only deploy pushes to the app's branch (when the payload tells us which one).
        String ref = extractRef(req.body());
        String expected = "refs/heads/" + app.getBranch();
        if (ref != null && !ref.equals(expected))
        {
            return Json.send(res, 200, Map.of("status", "ignored", "reason", "branch " + ref));
        }

        try
        {
            Deployment dep = DeploymentRuntimeHolder.get().deploymentEngine().enqueueDeployment(slug);
            return Json.send(res, 202, Map.of("status", "queued", "deploymentId", String.valueOf(dep.getJobId())));
        }
        catch (Exception e)
        {
            return Json.send(res, 500, Map.of("error", e.getMessage() != null ? e.getMessage() : "Deploy failed"));
        }
    }

    @SuppressWarnings("unchecked")
    private String extractRef(String body)
    {
        if (body == null || body.isBlank()) return null;
        try
        {
            Map<String, Object> parsed = Json.gson().fromJson(body, Map.class);
            Object ref = parsed == null ? null : parsed.get("ref");
            return ref == null ? null : String.valueOf(ref);
        }
        catch (Exception e)
        {
            return null;
        }
    }

    private static String firstNonNull(String... v)
    {
        for (String s : v) if (s != null) return s;
        return null;
    }
}