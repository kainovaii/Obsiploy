package fr.kainovaii.obsideploy.app.deployment;

import com.obsidian.core.database.DB;
import fr.kainovaii.obsideploy.app.deployment.docker.Docker;
import fr.kainovaii.obsideploy.app.deployment.routing.RouteController;
import fr.kainovaii.obsideploy.app.deployment.runtime.CliContainerRuntime;
import fr.kainovaii.obsideploy.app.deployment.runtime.ContainerRuntime;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Deployment;
import fr.kainovaii.obsideploy.app.repository.AppEnvRepository;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import fr.kainovaii.obsideploy.app.repository.DeploymentRepository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

public class DeploymentEngine
{
    private final AppRepository appRepository;
    private final DeploymentRepository deploymentRepository;
    private final AppEnvRepository appEnvRepository = new AppEnvRepository();
    private final ContainerRuntime runtime;
    private final RouteController routeController;
    private final Path workDir;
    private final String dockerNetwork;
    private final DeploymentEvents events;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final ConcurrentHashMap<String, ReentrantLock> appLocks = new ConcurrentHashMap<>();

    public DeploymentEngine(
            AppRepository appRepository,
            DeploymentRepository deploymentRepository,
            ContainerRuntime runtime,
            RouteController routeController,
            Path workDir,
            String dockerNetwork,
            DeploymentEvents events
    ) {
        this.appRepository = appRepository;
        this.deploymentRepository = deploymentRepository;
        this.runtime = runtime;
        this.routeController = routeController;
        this.workDir = workDir;
        this.dockerNetwork = dockerNetwork;
        this.events = events != null ? events : DeploymentEvents.noop();
    }

    /** Runtime of the machine the app lives on (the local one unless the app has a node). */
    private ContainerRuntime rt(App app)
    {
        return NodeResolver.runtimeOrDefault(app, runtime);
    }

    public Deployment findByJobId(String jobId)
    {
        return DB.withConnection(() -> deploymentRepository.findByJobId(jobId));
    }

    public List<Deployment> findAll()
    {
        return DB.withConnection(deploymentRepository::findAll);
    }

    public List<String> getLogs(String jobId)
    {
        return DB.withConnection(() -> {
            Deployment d = deploymentRepository.findByJobId(jobId);
            if (d == null || d.getLogs() == null || d.getLogs().isEmpty())
            {
                return List.of();
            }
            return List.of(d.getLogs().split("\\R"));
        });
    }

    public List<String> containerLogs(String appSlug, int tail) throws Exception
    {
        App app = DB.withConnection(() -> appRepository.findBySlug(appSlug));
        if (app == null)
        {
            throw new NoSuchElementException("App not found");
        }

        String containerId = app.getActiveContainerId();
        if (containerId == null || containerId.isBlank())
        {
            throw new NoSuchElementException("No active container for app: " + appSlug);
        }

        return rt(app).containerLogs(containerId.trim(), tail);
    }

    public void restartAppContainer(String appSlug) throws Exception
    {
        App app = DB.withConnection(() -> appRepository.findBySlug(appSlug));
        if (app == null)
        {
            throw new NoSuchElementException("App not found: " + appSlug);
        }
        String containerId = app.getActiveContainerId();
        if (containerId == null || containerId.isBlank())
        {
            throw new IllegalStateException("No active container for app: " + appSlug);
        }

        ReentrantLock lock = appLocks.computeIfAbsent(appSlug, k -> new ReentrantLock());
        lock.lock();
        try
        {
            if (rt(app) instanceof CliContainerRuntime cli)
            {
                cli.restartContainer(containerId.trim());
            }
            else
            {
                throw new UnsupportedOperationException("Restart not supported by runtime");
            }
        }
        finally
        {
            lock.unlock();
        }
    }

    public void updateAppAndRecreateContainer(
            String appSlug,
            String name,
            String branch,
            String dockerfilePath,
            String contextPath,
            int internalPort,
            String subdomain,
            boolean recreateActiveContainer
    ) throws Exception {
        if (internalPort < 1 || internalPort > 65535)
        {
            throw new IllegalArgumentException("Invalid port: " + internalPort);
        }

        ReentrantLock lock = appLocks.computeIfAbsent(appSlug, k -> new ReentrantLock());
        lock.lock();
        try
        {
            App updated = DB.withTransaction(() -> {
                App app = appRepository.findBySlug(appSlug);
                if (app == null)
                {
                    throw new NoSuchElementException("App not found: " + appSlug);
                }
                String cleanName = (name == null || name.isBlank()) ? app.getName() : name.trim();
                String cleanBranch = (branch == null || branch.isBlank()) ? "main" : branch.trim();
                String cleanDockerfile = (dockerfilePath == null || dockerfilePath.isBlank()) ? "Dockerfile" : dockerfilePath.trim();
                String cleanContext = (contextPath == null || contextPath.isBlank()) ? "." : contextPath.trim();
                String cleanSubdomain = (subdomain == null || subdomain.isBlank()) ? appSlug + ".localhost" : subdomain.trim();

                appRepository.updateConfig(
                        app.getId(), cleanName, cleanBranch, cleanDockerfile, cleanContext, internalPort, cleanSubdomain
                );
                return appRepository.findBySlug(appSlug);
            });

            final ContainerRuntime runtime = rt(updated);
            String oldContainerId = updated.getActiveContainerId();
            if (!recreateActiveContainer || oldContainerId == null || oldContainerId.isBlank())
            {
                return;
            }

            if (!(runtime instanceof CliContainerRuntime cli))
            {
                throw new UnsupportedOperationException("Recreate not supported by runtime");
            }

            String imageTag = cli.resolveContainerImage(oldContainerId.trim());
            if (imageTag.isEmpty())
            {
                throw new IllegalStateException("Unable to inspect image of container " + oldContainerId);
            }

            Map<String, String> env = DB.withConnection(() -> appEnvRepository.loadAsMap(updated.getId()));
            String jobId = UUID.randomUUID().toString().substring(0, 8);
            String containerName = "paas-" + updated.getSlug() + "-" + jobId;
            Map<String, String> labels = Map.of(
                    "paas.managed", "true",
                    "paas.app", updated.getSlug(),
                    "paas.deployment", jobId
            );

            // Port mode: fixed host port per app. The old container must release it first;
            // it is only stopped (not removed) so it can be started again if the new one fails.
            int hostPort = hostPortFor(updated);
            String previousId = oldContainerId.trim();
            boolean previousStopped = false;
            String createdId = null;

            try
            {
                if (hostPort > 0)
                {
                    runtime.stopContainer(previousId);
                    previousStopped = true;
                }

                createdId = runtime.runContainer(
                        containerName, imageTag, dockerNetwork, internalPort, hostPort, env, labels
                );

                if (!runtime.isHealthy(createdId, internalPort))
                {
                    String tail = "";
                    try { tail = "\n" + String.join("\n", runtime.containerLogs(createdId, 15)); }
                    catch (Exception ignored) {}
                    throw new IllegalStateException("Healthcheck failed on new container " + createdId + tail);
                }

                if (!PortMode.enabled())
                {
                    routeController.bindRoute(updated.getSlug(), updated.getSubdomain(), containerName, internalPort);
                }

                String newContainerId = createdId;
                DB.withTransaction(() -> {
                    App current = appRepository.findBySlug(appSlug);
                    if (current != null)
                    {
                        appRepository.updateActiveContainerId(current.getId(), newContainerId);
                    }
                    return null;
                });

                runtime.stopAndRemove(previousId);
            }
            catch (Exception ex)
            {
                if (createdId != null)
                {
                    runtime.stopAndRemove(createdId);
                }
                if (previousStopped)
                {
                    try
                    {
                        runtime.startContainer(previousId);
                    }
                    catch (Exception ignored)
                    {
                    }
                }
                throw ex;
            }
        }
        finally
        {
            lock.unlock();
        }
    }

    /** Fixed host port for an app in port mode (PORT_BASE + app id), 0 otherwise. */
    private int hostPortFor(App app)
    {
        return PortMode.enabled() ? PortMode.fixedPort(Integer.parseInt(String.valueOf(app.getId()))) : 0;
    }

    public Deployment enqueueDeployment(String appSlug)
    {
        String jobId = UUID.randomUUID().toString().substring(0, 8);

        Deployment deployment = DB.withTransaction(() -> {
            App app = appRepository.findBySlug(appSlug);
            if (app == null)
            {
                throw new IllegalArgumentException("App not found for slug: " + appSlug);
            }
            return deploymentRepository.create(jobId, app.getId());
        });

        executor.submit(() -> runSafely(appSlug, jobId));
        return deployment;
    }

    /**
     * Redeploys the image of an older deployment (no clone, no build).
     * Returns the new deployment record; the work runs in the background like a normal deploy.
     */
    public Deployment enqueueRollback(String sourceJobId)
    {
        Deployment source = findByJobId(sourceJobId);
        if (source == null)
        {
            throw new IllegalArgumentException("Deployment not found");
        }
        App app = DB.withConnection(() -> appRepository.findById(source.getAppId()));
        if (app == null)
        {
            throw new IllegalArgumentException("App not found");
        }

        String slug = app.getSlug();
        String imageTag = slug + ":" + sourceJobId;
        if (!imageExists(app, imageTag))
        {
            throw new IllegalStateException("Image " + imageTag + " is no longer available (cleaned up)");
        }

        String jobId = UUID.randomUUID().toString().substring(0, 8);
        Deployment created = DB.withTransaction(() -> deploymentRepository.create(jobId, app.getId()));
        executor.submit(() -> runRollbackSafely(slug, jobId, sourceJobId, imageTag));
        return created;
    }

    private boolean imageExists(App app, String imageTag)
    {
        try
        {
            Process p = new ProcessBuilder(NodeResolver.dockerFor(app).cmd("image", "inspect", imageTag))
                    .redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor(15, TimeUnit.SECONDS) && p.exitValue() == 0;
        }
        catch (Exception e)
        {
            return false;
        }
    }

    private void runRollbackSafely(String appSlug, String jobId, String sourceJobId, String imageTag)
    {
        ReentrantLock lock = appLocks.computeIfAbsent(appSlug, k -> new ReentrantLock());
        lock.lock();
        try
        {
            executeRollback(appSlug, jobId, sourceJobId, imageTag);
        }
        catch (Throwable t)
        {
            log(jobId, "FAILED: unexpected error: " + t);
            setStatus(jobId, DeploymentStatus.FAILED, null);
            Notifier.failed(appSlug, jobId, String.valueOf(t));
        }
        finally
        {
            lock.unlock();
        }
    }

    private void executeRollback(String appSlug, String jobId, String sourceJobId, String imageTag)
    {
        App app = DB.withConnection(() -> appRepository.findBySlug(appSlug));
        if (app == null)
        {
            log(jobId, "ERROR: App not found: " + appSlug);
            setStatus(jobId, DeploymentStatus.FAILED, null);
            return;
        }

        final ContainerRuntime runtime = rt(app);
        Map<String, String> env = DB.withConnection(() -> appEnvRepository.loadAsMap(app.getId()));
        int internalPort = app.getInternalPort();
        String containerName = "paas-" + appSlug + "-" + jobId;
        Map<String, String> labels = Map.of(
                "paas.managed", "true",
                "paas.app", appSlug,
                "paas.deployment", jobId
        );

        String previousId = app.getActiveContainerId() == null ? null : app.getActiveContainerId().trim();
        boolean previousStopped = false;
        String newId = null;

        try
        {
            setStatus(jobId, DeploymentStatus.STARTING, null);
            log(jobId, "Rolling back to deployment " + sourceJobId + " (image " + imageTag + ")");

            int hostPort = hostPortFor(app);
            if (hostPort > 0 && previousId != null && !previousId.isBlank())
            {
                log(jobId, "Stopping current container to free port " + hostPort);
                runtime.stopContainer(previousId);
                previousStopped = true;
            }

            newId = runtime.runContainer(containerName, imageTag, dockerNetwork, internalPort, hostPort, env, labels);

            if (!runtime.isHealthy(newId, internalPort))
            {
                try
                {
                    List<String> tail = runtime.containerLogs(newId, 40);
                    log(jobId, "─── Last container logs before removal ───");
                    for (String l : tail) log(jobId, l);
                }
                catch (Exception ignored)
                {
                }
                throw new IllegalStateException("Healthcheck failed for container " + newId);
            }

            if (!PortMode.enabled())
            {
                routeController.bindRoute(app.getSlug(), app.getSubdomain(), containerName, internalPort);
            }

            String finalId = newId;
            DB.withTransaction(() -> {
                App current = appRepository.findBySlug(appSlug);
                if (current != null)
                {
                    appRepository.updateActiveContainerId(current.getId(), finalId);
                }
                deploymentRepository.updateStatus(jobId, DeploymentStatus.RUNNING.name(), finalId);
                return null;
            });
            events.publish(jobId, DeploymentStatus.RUNNING.name(), null);
            log(jobId, "Rollback complete");

            if (previousId != null && !previousId.isBlank() && !previousId.equals(newId))
            {
                runtime.stopAndRemove(previousId);
            }
            Notifier.succeeded(appSlug, jobId);
        }
        catch (Exception ex)
        {
            log(jobId, "FAILED: " + ex.getMessage());
            if (newId != null)
            {
                runtime.stopAndRemove(newId);
            }
            if (previousStopped && previousId != null)
            {
                try
                {
                    runtime.startContainer(previousId);
                    log(jobId, "Rollback aborted: previous container started again");
                }
                catch (Exception restoreEx)
                {
                    log(jobId, "Could not restart previous container: " + restoreEx.getMessage());
                }
            }
            setStatus(jobId, DeploymentStatus.FAILED, newId);
            Notifier.failed(appSlug, jobId, ex.getMessage());
        }
    }

    public boolean breakDeployment(String jobId)
    {
        Deployment dep = findByJobId(jobId);
        if (dep == null)
        {
            return false;
        }

        String containerId = dep.getContainerId();
        if (containerId != null && !containerId.isBlank())
        {
            App depApp = DB.withConnection(() -> appRepository.findById(dep.getAppId()));
            rt(depApp).stopAndRemove(containerId.trim());

            DB.withTransaction(() -> {
                App app = appRepository.findById(dep.getAppId());
                if (app != null && containerId.equals(app.getActiveContainerId()))
                {
                    appRepository.updateActiveContainerId(app.getId(), null);
                }
                return null;
            });
        }

        log(jobId, "BROKEN: Deployment/container stopped manually.");
        setStatus(jobId, DeploymentStatus.BROKEN, containerId);
        return true;
    }

    public boolean deleteDeployment(String jobId)
    {
        Deployment dep = findByJobId(jobId);
        if (dep == null)
        {
            return false;
        }

        String containerId = dep.getContainerId();
        if (containerId != null && !containerId.isBlank())
        {
            App depApp = DB.withConnection(() -> appRepository.findById(dep.getAppId()));
            rt(depApp).stopAndRemove(containerId.trim());
        }

        DB.withTransaction(() -> {
            deploymentRepository.deleteByJobId(jobId);
            return null;
        });
        return true;
    }

    public boolean deleteApp(String appSlug)
    {
        App app = DB.withConnection(() -> appRepository.findBySlug(appSlug));
        if (app == null)
        {
            return false;
        }

        ReentrantLock lock = appLocks.computeIfAbsent(appSlug, k -> new ReentrantLock());
        lock.lock();
        try
        {
            String activeContainer = app.getActiveContainerId();
            if (activeContainer != null && !activeContainer.isBlank())
            {
                try { rt(app).stopAndRemove(activeContainer.trim()); }
                catch (IllegalStateException nodeGone) { /* node removed or disabled: nothing reachable to stop */ }
            }

            try
            {
                routeController.removeRoute(appSlug);
            }
            catch (Exception ignored)
            {
            }

            DB.withTransaction(() -> {
                deploymentRepository.deleteByAppId(app.getId());
                appEnvRepository.deleteByAppId(app.getId());
                app.delete();
                return null;
            });
        }
        finally
        {
            lock.unlock();
        }
        return true;
    }

    private void runSafely(String appSlug, String jobId)
    {
        ReentrantLock lock = appLocks.computeIfAbsent(appSlug, k -> new ReentrantLock());
        lock.lock();
        try
        {
            executeDeployment(appSlug, jobId);
        }
        catch (Throwable t)
        {
            log(jobId, "FAILED: unexpected error: " + t);
            setStatus(jobId, DeploymentStatus.FAILED, null);
            Notifier.failed(appSlug, jobId, String.valueOf(t));
        }
        finally
        {
            lock.unlock();
        }
    }

    private void executeDeployment(String appSlug, String jobId)
    {
        AppSpec spec = DB.withConnection(() -> {
            App app = appRepository.findBySlug(appSlug);
            Map<String, String> env = app != null ? appEnvRepository.loadAsMap(app.getId()) : Map.of();
            return AppSpec.fromModel(app, env);
        });

        if (spec == null)
        {
            log(jobId, "ERROR: App not found: " + appSlug);
            setStatus(jobId, DeploymentStatus.FAILED, null);
            return;
        }

        final App deployApp = DB.withConnection(() -> appRepository.findBySlug(appSlug));
        final ContainerRuntime runtime = rt(deployApp);
        final Docker nodeDocker = NodeResolver.dockerFor(deployApp);

        String imageTag = spec.id() + ":" + jobId;
        String containerName = "paas-" + spec.id() + "-" + jobId;
        Path buildDir = workDir.resolve(spec.id()).resolve(jobId);
        String newContainerId = null;
        String previousContainerId = null;
        boolean previousStopped = false;

        try
        {
            setStatus(jobId, DeploymentStatus.BUILDING, null);
            Files.createDirectories(buildDir);

            runtime.cloneRepo(spec.repoUrl(), spec.branch(), buildDir, line -> log(jobId, line));

            Path contextDir = buildDir.resolve(spec.contextPath()).normalize();
            Path dockerfile = buildDir.resolve(spec.dockerfilePath()).normalize();
            if (!contextDir.startsWith(buildDir) || !dockerfile.startsWith(buildDir))
            {
                throw new IllegalArgumentException("context_path / dockerfile_path must stay inside the repository");
            }
            runtime.buildImage(imageTag, contextDir, dockerfile, line -> log(jobId, line));

            setStatus(jobId, DeploymentStatus.STARTING, null);

            Map<String, String> labels = Map.of(
                    "paas.managed", "true",
                    "paas.app", spec.id(),
                    "paas.deployment", jobId
            );

            // Port mode: fixed host port per app. The previous container must release it first,
            // it is only stopped (not removed) so it can be started again if the new one fails.
            int hostPort = 0;
            if (PortMode.enabled())
            {
                App current = DB.withConnection(() -> appRepository.findBySlug(appSlug));
                hostPort = hostPortFor(current);
                previousContainerId = current.getActiveContainerId() == null ? null : current.getActiveContainerId().trim();
                if (previousContainerId != null && !previousContainerId.isBlank())
                {
                    log(jobId, "Stopping previous container to free port " + hostPort);
                    runtime.stopContainer(previousContainerId);
                    previousStopped = true;
                }
            }

            newContainerId = runtime.runContainer(
                    containerName, imageTag, dockerNetwork, spec.internalPort(), hostPort, spec.envVars(), labels
            );

            if (!runtime.isHealthy(newContainerId, spec.internalPort()))
            {
                // The container is removed on failure: grab its output first.
                try
                {
                    List<String> tail = runtime.containerLogs(newContainerId, 40);
                    log(jobId, "─── Last container logs before removal ───");
                    for (String l : tail) log(jobId, l);
                    if (tail.isEmpty()) log(jobId, "(container produced no output)");
                }
                catch (Exception e)
                {
                    log(jobId, "Could not read container logs: " + e.getMessage());
                }
                throw new IllegalStateException("Healthcheck failed for container " + newContainerId);
            }

            if (!PortMode.enabled())
            {
                routeController.bindRoute(spec.id(), spec.subdomain(), containerName, spec.internalPort());
            }

            String finalContainerId = newContainerId;
            String oldContainerId = DB.withTransaction(() -> {
                App app = appRepository.findBySlug(appSlug);
                String previous = app != null ? app.getActiveContainerId() : null;
                if (app != null)
                {
                    appRepository.updateActiveContainerId(app.getId(), finalContainerId);
                }
                deploymentRepository.updateStatus(jobId, DeploymentStatus.RUNNING.name(), finalContainerId);
                return previous;
            });
            events.publish(jobId, DeploymentStatus.RUNNING.name(), null);
            Notifier.succeeded(spec.id(), jobId);

            if (oldContainerId != null && !oldContainerId.isBlank() && !oldContainerId.equals(newContainerId))
            {
                runtime.stopAndRemove(oldContainerId);
            }

            ImageCleaner.prune(nodeDocker, spec.id());
        }
        catch (Exception ex)
        {
            log(jobId, "FAILED: " + ex.getMessage());
            if (newContainerId != null)
            {
                runtime.stopAndRemove(newContainerId);
            }
            if (previousStopped && previousContainerId != null)
            {
                try
                {
                    runtime.startContainer(previousContainerId);
                    log(jobId, "Rollback: previous container started again");
                }
                catch (Exception restoreEx)
                {
                    log(jobId, "Rollback failed: " + restoreEx.getMessage());
                }
            }
            setStatus(jobId, DeploymentStatus.FAILED, newContainerId);
            Notifier.failed(spec.id(), jobId, ex.getMessage());
        }
        finally
        {
            deleteQuietly(buildDir);
        }
    }

    private void setStatus(String jobId, DeploymentStatus status, String containerId)
    {
        DB.withTransaction(() -> {
            deploymentRepository.updateStatus(jobId, status.name(), containerId);
            return null;
        });
        publish(jobId, status.name(), null);
    }

    // Build output is hundreds of lines: one write transaction per line kept SQLite locked
    // and made every other request fail with SQLITE_BUSY. Lines are now buffered and written
    // in one transaction (every second, or every 40 lines). Live logs (SSE) are not delayed.
    private final ConcurrentHashMap<String, List<String>> logBuffers = new ConcurrentHashMap<>();
    private final java.util.concurrent.ScheduledExecutorService logFlusher =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "deployment-log-flusher");
                t.setDaemon(true);
                return t;
            });
    private volatile boolean logFlusherStarted = false;

    private void startLogFlusher()
    {
        if (logFlusherStarted) return;
        synchronized (logFlusher)
        {
            if (logFlusherStarted) return;
            logFlusherStarted = true;
            logFlusher.scheduleWithFixedDelay(() -> {
                try { for (String id : logBuffers.keySet()) flushLogs(id); }
                catch (Exception ignored) {}
            }, 1, 1, TimeUnit.SECONDS);
        }
    }

    // One flush at a time: drain + write must be atomic as a pair, otherwise two threads
    // (build thread at 40 lines, flusher every second) could write their batches out of order.
    // The buffer lock is only held to copy/clear, so the build output is never blocked by the DB.
    private final Object flushLock = new Object();

    private void flushLogs(String jobId)
    {
        List<String> buffer = logBuffers.get(jobId);
        if (buffer == null) return;

        synchronized (flushLock)
        {
            List<String> lines;
            synchronized (buffer)
            {
                if (buffer.isEmpty()) return;
                lines = new java.util.ArrayList<>(buffer);
                buffer.clear();
            }
            try
            {
                DB.withTransaction(() -> {
                    for (String l : lines) deploymentRepository.appendLog(jobId, l);
                    return null;
                });
            }
            catch (Exception e)
            {
                // put them back at the front: order is preserved, retried on the next round
                synchronized (buffer) { buffer.addAll(0, lines); }
            }
        }
    }

    private void log(String jobId, String line)
    {
        startLogFlusher();
        List<String> buffer = logBuffers.computeIfAbsent(jobId, k -> new java.util.ArrayList<>());
        boolean full;
        synchronized (buffer)
        {
            buffer.add(line);
            full = buffer.size() >= 40;
        }
        if (full) flushLogs(jobId);
        publish(jobId, null, line);
    }

    private void publish(String jobId, String status, String line)
    {
        try
        {
            events.publish(jobId, status, line);
        }
        catch (Exception ignored)
        {
        }
    }

    private void deleteQuietly(Path dir)
    {
        if (!Files.exists(dir))
        {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir))
        {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try
                {
                    Files.deleteIfExists(p);
                }
                catch (IOException ignored)
                {
                }
            });
        }
        catch (IOException ignored)
        {
        }
    }
}