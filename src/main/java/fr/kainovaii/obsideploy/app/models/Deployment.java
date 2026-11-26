package fr.kainovaii.obsideploy.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;

@Table("deployments")
public class Deployment extends Model
{
    public Long getId() { return getLong("id"); }
    public String getJobId() { return getString("job_id"); }
    public Long getAppId() { return getLong("app_id"); }
    public String getStatus() { return getString("status"); }
    public String getContainerId() { return getString("container_id"); }
    public String getLogs() { return getString("logs"); }
}