package fr.kainovaii.obsideploy.app.deployment.routing;

public interface RouteController
{
    void bindRoute(String appSlug, String subdomain, String containerName, int internalPort) throws Exception;

    void removeRoute(String appSlug) throws Exception;
}
