package fr.kainovaii.obsideploy.app.deployment;

/**
 * Sink for deployment events (status change or log line).
 * status is null for a pure log line, line is null for a pure status change.
 */
@FunctionalInterface
public interface DeploymentEvents
{
    void publish(String jobId, String status, String line);

    static DeploymentEvents noop()
    {
        return (jobId, status, line) -> {};
    }
}
