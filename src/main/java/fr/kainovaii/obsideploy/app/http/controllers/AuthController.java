package fr.kainovaii.obsideploy.app.http.controllers;

import fr.kainovaii.obsideploy.app.models.User;
import fr.kainovaii.obsideploy.app.repository.UserRepository;
import com.obsidian.core.di.annotations.Inject;
import com.obsidian.core.http.controller.BaseController;
import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.auth.Auth;
import com.obsidian.core.security.auth.LoginLockedException;
import com.obsidian.core.security.csrf.annotations.CsrfProtect;
import com.obsidian.core.security.user.RequireLogin;
import com.obsidian.core.validation.RequestValidator;
import com.obsidian.core.validation.ValidationResult;
import spark.Request;
import spark.Response;

import java.util.List;
import java.util.Map;

import static spark.Spark.halt;

@Controller
public class AuthController extends BaseController
{
    @Inject
    UserRepository userRepository;

    /** Serialises the "first account" check + creation so two concurrent requests can't both pass it. */
    private static final Object REGISTER_LOCK = new Object();

    private boolean hasUsers()
    {
        return !userRepository.findAll().isEmpty();
    }

    /**
     * Shows the login form.
     */
    @GET("/login")
    public String loginForm(Request req, Response res)
    {
        if (!hasUsers()) { res.redirect("/register"); halt(); }

        return render("auth/login.html", null);
    }

    /**
     * Handles login form submission.
     * On success, redirects to the originally requested URL
     * On failure, redirects back with an error flash message.
     * Throws LoginLockedException after 5 failed attempts.
     */
    @POST("/login")
    @CsrfProtect
    public String login(Request req, Response res)
    {
        try {
            if (Auth.login(req.queryParams("username"), req.queryParams("password"))) {
                res.redirect(Auth.getRedirectAfterLogin("/"));
                halt();
            }
            return redirectWithError( "Invalid username or password.", "/login").toString();
        } catch (LoginLockedException e) {
            return redirectWithError(e.getMessage(), "/login").toString();
        }
    }

    /**
     * Shows the registration form.
     */
    @GET("/register")
    public String registerForm(Request req, Response res)
    {
        if (hasUsers()) { res.redirect("/login"); halt(); }

        return render("auth/register.html", null);
    }

    /**
     * Handles registration form submission.
     * Validates input, hashes the password, saves the user, then logs them in.
     * On failure, redirects back with validation errors.
     */
    @POST("/register")
    @CsrfProtect
    public String register(Request req, Response res) {

        // Registration is only a bootstrap for the first admin account.
        // Without this check anyone could POST here and get a logged-in session.
        if (hasUsers()) { res.redirect("/login"); halt(); }

        String username = req.queryParams("username");
        String password = req.queryParams("password");

        ValidationResult result = RequestValidator.validateSafe(req, Map.of(
                "username", "required|min:3|max:32",
                "password", "required|min:8|confirmed"
        ));

        if (result.fails()) {
            return render("auth/register.html", Map.of(
                    "errors", result.getErrors().getErrors(),
                    "old",    Map.of("username", username)
            ));
        }

        if (userRepository.findByUsername(username) != null) {
            return render("auth/register.html", Map.of(
                    "errors", List.of("This username is already taken."),
                    "old",    Map.of("username", username)
            ));
        }

        synchronized (REGISTER_LOCK)
        {
            if (hasUsers()) { res.redirect("/login"); halt(); }
            // First account = bootstrap admin, otherwise /admin would be unreachable.
            User first = userRepository.create(username, Auth.hashPassword(password));
            first.set("role", "ADMIN");
            first.saveIt();
        }

        Auth.login(username, password);
        res.redirect("/");
        halt();
        return null;
    }

    /**
     * Logs out the current user and redirects to the login page.
     */
    @GET("/logout")
    @RequireLogin
    public String logout(Request req, Response res) {
        Auth.logout();
        res.redirect("/login");
        halt();
        return null;
    }
}