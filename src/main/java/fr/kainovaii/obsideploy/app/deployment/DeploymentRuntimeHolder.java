package fr.kainovaii.obsideploy.app.deployment;

import java.util.function.Supplier;

public final class DeploymentRuntimeHolder
{
    private static volatile DeploymentBootstrap instance;
    private static volatile Supplier<DeploymentBootstrap> factory;

    private DeploymentRuntimeHolder()
    {
    }

    public static void registerFactory(Supplier<DeploymentBootstrap> bootstrapFactory)
    {
        factory = bootstrapFactory;
    }

    public static void init(DeploymentBootstrap bootstrap)
    {
        instance = bootstrap;
        bootstrap.start();
    }

    public static DeploymentBootstrap get()
    {
        DeploymentBootstrap current = instance;
        if (current != null)
        {
            return current;
        }

        Supplier<DeploymentBootstrap> currentFactory = factory;
        if (currentFactory != null)
        {
            synchronized (DeploymentRuntimeHolder.class)
            {
                if (instance == null)
                {
                    DeploymentBootstrap created = currentFactory.get();
                    instance = created;
                    created.start();
                }
                return instance;
            }
        }

        throw new IllegalStateException("DeploymentBootstrap has not been initialized yet");
    }
}
