package fr.kainovaii.obsideploy.app.repository;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsideploy.app.models.App;

import java.util.List;

@Repository
public class AppRepository extends BaseRepository<App>
{
    public AppRepository()
    {
        super(App.class);
    }

    public App findById(Object id)
    {
        return findBy("id", id);
    }

    public App findBySlug(String slug)
    {
        return findBy("slug", slug);
    }

    public List<App> findAll()
    {
        return Model.all(App.class);
    }

    public App create(
            String slug,
            String name,
            String repoUrl,
            String branch,
            String dockerfilePath,
            String contextPath,
            int internalPort,
            String subdomain
    ) {
        App app = new App();
        app.set("slug", slug);
        app.set("name", name);
        app.set("repo_url", repoUrl);
        app.set("branch", branch);
        app.set("dockerfile_path", dockerfilePath);
        app.set("context_path", contextPath);
        app.set("internal_port", internalPort);
        app.set("subdomain", subdomain);
        app.save();
        return app;
    }

    public void updateConfig(
            Long appId,
            String name,
            String branch,
            String dockerfilePath,
            String contextPath,
            int internalPort,
            String subdomain
    ) {
        App app = findById(appId);
        if (app != null)
        {
            app.set("name", name);
            app.set("branch", branch);
            app.set("dockerfile_path", dockerfilePath);
            app.set("context_path", contextPath);
            app.set("internal_port", internalPort);
            app.set("subdomain", subdomain);
            app.save();
        }
    }

    public void updateActiveContainerId(Long appId, String containerId)
    {
        App app = findById(appId);
        if (app != null)
        {
            app.set("active_container_id", containerId);
            app.save();
        }
    }
}
