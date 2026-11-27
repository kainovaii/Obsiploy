package fr.kainovaii.obsideploy.app.repository;

import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsideploy.app.models.AppEnvVar;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Methods here don't open a connection: call them inside DB.withConnection / DB.withTransaction. */
@Repository
public class AppEnvRepository extends BaseRepository<AppEnvVar>
{
    public AppEnvRepository()
    {
        super(AppEnvVar.class);
    }

    public List<AppEnvVar> findByAppId(Long appId)
    {
        return findAllBy("app_id", appId).stream()
                .sorted((a, b) -> a.getVarName().compareToIgnoreCase(b.getVarName()))
                .toList();
    }

    /** name -> value, in alphabetical order. */
    public Map<String, String> loadAsMap(Long appId)
    {
        Map<String, String> out = new LinkedHashMap<>();
        for (AppEnvVar v : findByAppId(appId))
        {
            out.put(v.getVarName(), v.getVarValue() == null ? "" : v.getVarValue());
        }
        return out;
    }

    public void upsert(Long appId, String name, String value)
    {
        for (AppEnvVar existing : findByAppId(appId))
        {
            if (existing.getVarName().equals(name))
            {
                existing.set("var_value", value);
                existing.save();
                return;
            }
        }
        AppEnvVar created = new AppEnvVar();
        created.set("app_id", appId);
        created.set("var_name", name);
        created.set("var_value", value);
        created.save();
    }

    public boolean deleteByName(Long appId, String name)
    {
        for (AppEnvVar existing : findByAppId(appId))
        {
            if (existing.getVarName().equals(name))
            {
                existing.delete();
                return true;
            }
        }
        return false;
    }

    public void deleteByAppId(Long appId)
    {
        if (appId == null)
        {
            return;
        }
        for (AppEnvVar v : findByAppId(appId))
        {
            v.delete();
        }
    }
}
