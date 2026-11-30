package fr.kainovaii.obsideploy.app.http.controllers;

import com.obsidian.core.di.annotations.Inject;
import com.obsidian.core.http.controller.BaseController;
import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.http.middleware.annotations.Before;
import com.obsidian.core.routing.methods.GET;
import fr.kainovaii.obsideploy.app.deployment.PortMode;
import fr.kainovaii.obsideploy.app.http.middlewares.AppOwnerMiddleware;
import com.obsidian.core.security.user.RequireLogin;
import fr.kainovaii.obsideploy.app.repository.UserRepository;
import spark.Request;
import spark.Response;

import java.util.Map;

@Controller
@RequireLogin
public class DashboardController extends BaseController
{
    @Inject
    UserRepository userRepository;

    @GET(value = "/", name = "dashboard.home")
    private Object home(Request req, Response res)
    {
        res.redirect("/apps");
        return true;
    }

    @GET(value = "/apps", name = "dashboard.apps")
    private Object appsIndex(Request req, Response res) {
        PortMode.rememberHost(req);
        return render("home.html", Map.of());
    }

    @Before(AppOwnerMiddleware.class)
    @GET(value = "/apps/:slug/container", name = "apps.container.show")
    private Object appContainerShow(Request req, Response res) {
        return render("container.html", Map.of("slug", req.params(":slug")));
    }

    @Before(AppOwnerMiddleware.class)
    @GET(value = "/apps/:slug/edit", name = "apps.container.edit")
    private Object appContainerEdit(Request req, Response res) {
        return render("container-edit.html", Map.of("slug", req.params(":slug")));
    }

    @Before(AppOwnerMiddleware.class)
    @GET(value = "/apps/:slug/files", name = "apps.container.files")
    private Object appContainerFiles(Request req, Response res) {
        return render("container-files.html", Map.of("slug", req.params(":slug")));
    }

    @Before(AppOwnerMiddleware.class)
    @GET(value = "/deployments", name = "deployments.index")
    private Object deploymentsIndex(Request req, Response res) {
        return render("deployments/deployments.html", Map.of());
    }

    @Before(AppOwnerMiddleware.class)
    @GET(value = "/deployments/:id", name = "deployments.show")
    private Object deploymentShow(Request req, Response res) {
        return render("deployments/show.html", Map.of("deploymentId", req.params(":id")));
    }
}