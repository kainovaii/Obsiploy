package fr.kainovaii.obsideploy.app.http.controllers;

import com.obsidian.core.http.controller.BaseController;
import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.http.middleware.annotations.Before;
import com.obsidian.core.routing.methods.DELETE;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.role.HasRole;
import com.obsidian.core.security.user.RequireLogin;
import fr.kainovaii.obsideploy.app.deployment.DeploymentEngine;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.http.Json;
import fr.kainovaii.obsideploy.app.http.middlewares.AppOwnerMiddleware;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Deployment;
import fr.kainovaii.obsideploy.app.security.AppAccess;
import spark.Request;
import spark.Response;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Controller
@RequireLogin
public class DeploymentController extends BaseController
{
    private DeploymentEngine engine()
    {
        return DeploymentRuntimeHolder.get().deploymentEngine();
    }

    @GET(value = "/api/deployments", name = "deployments.index.api")
    private Object index(Request req, Response res)
    {
        Map<String, App> apps = AppAccess.appsById();
        List<Map<String, Object>> items = engine().findAll().stream()
                .filter(d -> AppAccess.canAccess(apps, d))   // USER: only deployments of their own apps
                .map(this::toPayload).toList();
        return Json.send(res, 200, Map.of("deployments", items));
    }

    @Before(AppOwnerMiddleware.class)
    @GET(value = "/api/deployments/:id", name = "deployments.show.api")
    private Object show(Request req, Response res)
    {
        String id = req.params(":id");
        Deployment dep = engine().findByJobId(id);
        if (dep == null)
        {
            return Json.send(res, 404, Map.of("error", "Deployment not found"));
        }
        return Json.send(res, 200, toPayload(dep));
    }

    @Before(AppOwnerMiddleware.class)
    @GET(value = "/api/deployments/:id/logs", name = "deployments.logs.api")
    private Object logs(Request req, Response res)
    {
        String id = req.params(":id");
        return Json.send(res, 200, Map.of("deploymentId", id, "lines", engine().getLogs(id)));
    }

    @Before(AppOwnerMiddleware.class)
    @POST(value = "/api/deployments/:id/break", name = "deployments.break.api")
    private Object breakDeployment(Request req, Response res)
    {
        String id = req.params(":id");
        if (!engine().breakDeployment(id))
        {
            return Json.send(res, 404, Map.of("error", "Deployment not found"));
        }
        return Json.send(res, 200, Map.of("id", id, "broken", true, "status", "BROKEN"));
    }

    @Before(AppOwnerMiddleware.class)
    @DELETE(value = "/api/deployments/:id", name = "deployments.delete.api")
    private Object delete(Request req, Response res)
    {
        String id = req.params(":id");
        if (!engine().deleteDeployment(id))
        {
            return Json.send(res, 404, Map.of("error", "Deployment not found"));
        }
        return Json.send(res, 200, Map.of("id", id, "deleted", true));
    }

    private Map<String, Object> toPayload(Deployment dep)
    {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", dep.getJobId() != null ? dep.getJobId() : String.valueOf(dep.getId()));
        m.put("appId", dep.getAppId());
        m.put("status", dep.getStatus());
        m.put("containerId", dep.getContainerId() != null ? dep.getContainerId() : "");
        return m;
    }
}