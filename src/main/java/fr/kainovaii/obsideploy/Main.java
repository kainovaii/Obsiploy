package fr.kainovaii.obsideploy;


import com.obsidian.core.core.Obsidian;
import fr.kainovaii.obsideploy.app.deployment.DeploymentBootstrap;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import fr.kainovaii.obsideploy.app.repository.DeploymentRepository;

import java.nio.file.Path;

public class Main
{
    public static void main(String[] args)
    {
        DeploymentRuntimeHolder.registerFactory(() -> new DeploymentBootstrap(
                new AppRepository(),
                new DeploymentRepository(),
                Path.of("/var/lib/obsideploy/builds"),
                Path.of("/etc/caddy/routes"),
                "paas-net",
                10L
        ));

        Obsidian.run(Main.class, args);
    }
}
