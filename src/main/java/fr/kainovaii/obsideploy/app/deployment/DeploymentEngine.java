package fr.kainovaii.obsideploy.app.deployment;

import com.obsidian.core.database.DB;
import fr.kainovaii.obsideploy.app.deployment.routing.RouteController;
import fr.kainovaii.obsideploy.app.deployment.runtime.ContainerRuntime;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Deployment;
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
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

public class DeploymentEngine
{
    private final AppRepository appRepository;
    private final DeploymentRepository deploymentRepository;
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

    // ───────────────────────── Queries ─────────────────────────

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

    /** @throws NoSuchElementException if the app doesn't exist or has no active container */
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

        return runtime.containerLogs(containerId.trim(), tail);
    }

    // ───────────────────────── Commands ─────────────────────────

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
            runtime.stopAndRemove(containerId.trim());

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
            runtime.stopAndRemove(containerId.trim());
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
                runtime.stopAndRemove(activeContainer.trim());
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

    // ───────────────────────── Pipeline ─────────────────────────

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
        }
        finally
        {
            lock.unlock();
        }
    }

    private void executeDeployment(String appSlug, String jobId)
    {
        AppSpec spec = DB.withConnection(() -> AppSpec.fromModel(appRepository.findBySlug(appSlug), Map.of()));

        if (spec == null)
        {
            log(jobId, "ERROR: App not found: " + appSlug);
            setStatus(jobId, DeploymentStatus.FAILED, null);
            return;
        }

        String imageTag = spec.id() + ":" + jobId;
        String containerName = "paas-" + spec.id() + "-" + jobId;
        Path buildDir = workDir.resolve(spec.id()).resolve(jobId);
        String newContainerId = null;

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

            newContainerId = runtime.runContainer(
                    containerName, imageTag, dockerNetwork, spec.internalPort(), spec.envVars(), labels
            );

            if (!runtime.isHealthy(newContainerId, spec.internalPort()))
            {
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

            if (oldContainerId != null && !oldContainerId.isBlank() && !oldContainerId.equals(newContainerId))
            {
                runtime.stopAndRemove(oldContainerId);
            }
        }
        catch (Exception ex)
        {
            log(jobId, "FAILED: " + ex.getMessage());
            if (newContainerId != null)
            {
                runtime.stopAndRemove(newContainerId);
            }
            setStatus(jobId, DeploymentStatus.FAILED, newContainerId);
        }
        finally
        {
            deleteQuietly(buildDir);
        }
    }

    // ───────────────────────── Helpers ─────────────────────────

    private void setStatus(String jobId, DeploymentStatus status, String containerId)
    {
        DB.withTransaction(() -> {
            deploymentRepository.updateStatus(jobId, status.name(), containerId);
            return null;
        });
        publish(jobId, status.name(), null);
    }

    private void log(String jobId, String line)
    {
        DB.withTransaction(() -> {
            deploymentRepository.appendLog(jobId, line);
            return null;
        });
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