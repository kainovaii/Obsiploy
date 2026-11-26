package fr.kainovaii.obsideploy.app.deployment;

import fr.kainovaii.obsideploy.app.models.App;

import java.util.Map;

public record AppSpec(
        String id,
        String name,
        String repoUrl,
        String branch,
        String dockerfilePath,
        String contextPath,
        int internalPort,
        String subdomain,
        Map<String, String> envVars
) {
    public static AppSpec fromModel(App app, Map<String, String> envVars)
    {
        if (app == null)
        {
            return null;
        }
        String slug = app.getSlug();
        String name = app.getName() != null && !app.getName().isBlank() ? app.getName() : slug;
        String branch = app.getBranch() != null && !app.getBranch().isBlank() ? app.getBranch() : "main";
        String dockerfile = app.getDockerfilePath() != null && !app.getDockerfilePath().isBlank()
                ? app.getDockerfilePath()
                : "Dockerfile";
        String context = app.getContextPath() != null && !app.getContextPath().isBlank()
                ? app.getContextPath()
                : ".";
        int port = app.getInternalPort() != null ? app.getInternalPort() : 8080;
        String subdomain = app.getSubdomain() != null && !app.getSubdomain().isBlank()
                ? app.getSubdomain()
                : slug + ".localhost";
        Map<String, String> safeEnv = envVars != null ? envVars : Map.of();

        return new AppSpec(
                slug,
                name,
                app.getRepoUrl(),
                branch,
                dockerfile,
                context,
                port,
                subdomain,
                safeEnv
        );
    }
}