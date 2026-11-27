package fr.kainovaii.obsideploy.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;

@Table("app_env_vars")
public class AppEnvVar extends Model
{
    public Long getId() { return getLong("id"); }
    public Long getAppId() { return getLong("app_id"); }
    public String getVarName() { return getString("var_name"); }
    public String getVarValue() { return getString("var_value"); }
}
