package fr.kainovaii.obsideploy.app.deployment;

public enum DeploymentStatus
{
    QUEUED,
    BUILDING,
    STARTING,
    RUNNING,
    FAILED,
    BROKEN
}
