package fr.kainovaii.obsideploy.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;

@Table("apps")
public class App extends Model
{
    public Long getId() { return getLong("id"); }
    public String getSlug() { return getString("slug"); }
    public String getName() { return getString("name"); }
    public String getRepoUrl() { return getString("repo_url"); }
    public String getBranch() { return getString("branch"); }
    public String getDockerfilePath() { return getString("dockerfile_path"); }
    public String getContextPath() { return getString("context_path"); }
    public Integer getInternalPort() { return getInteger("internal_port"); }
    public String getSubdomain() { return getString("subdomain"); }
    public String getActiveContainerId() { return getString("active_container_id"); }
}