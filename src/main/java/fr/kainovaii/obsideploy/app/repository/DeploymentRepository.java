package fr.kainovaii.obsideploy.app.repository;

import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsideploy.app.models.Deployment;

import java.util.List;

@Repository
public class DeploymentRepository extends BaseRepository<Deployment>
{
    public DeploymentRepository()
    {
        super(Deployment.class);
    }

    public List<Deployment> findAll()
    {
        return super.findAll();
    }

    public Deployment findByJobId(String jobId)
    {
        return findBy("job_id", jobId);
    }

    public Deployment create(String jobId, Long appId)
    {
        Deployment deployment = new Deployment();
        deployment.set("job_id", jobId);
        deployment.set("app_id", appId);
        deployment.set("status", "QUEUED");
        deployment.set("logs", "");
        deployment.save();
        return deployment;
    }

    public void updateStatus(String jobId, String status, String containerId)
    {
        Deployment deployment = findByJobId(jobId);
        if (deployment != null)
        {
            deployment.set("status", status);
            if (containerId != null)
            {
                deployment.set("container_id", containerId);
            }
            deployment.save();
        }
    }

    public void appendLog(String jobId, String line)
    {
        Deployment deployment = findByJobId(jobId);
        if (deployment != null)
        {
            String current = deployment.getLogs();
            String updated = (current == null || current.isEmpty()) ? line : current + "\n" + line;
            deployment.set("logs", updated);
            deployment.save();
        }
    }

    public boolean deleteByJobId(String jobId)
    {
        Deployment deployment = findByJobId(jobId);
        if (deployment == null)
        {
            return false;
        }
        deployment.delete();
        return true;
    }

    public void deleteByAppId(Long appId)
    {
        if (appId == null)
        {
            return;
        }
        List<Deployment> deployments = findAll();
        for (Deployment d : deployments)
        {
            if (appId.equals(d.getAppId()))
            {
                d.delete();
            }
        }
    }
}