package fr.kainovaii.obsideploy.app.services;

import com.obsidian.core.database.DB;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.repository.AppEnvRepository;
import fr.kainovaii.obsideploy.app.repository.AppRepository;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Per-app environment variables, shared by the REST API and the LiveComponent.
 * Values are write-only from the outside: only names are ever listed.
 * Changes apply to the next deployment (a running container keeps its environment).
 */
public class AppEnvService
{
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,127}");
    private static final int MAX_VALUE_LENGTH = 4096;

    private final AppRepository appRepository = new AppRepository();
    private final AppEnvRepository envRepository = new AppEnvRepository();

    /** @return variable names for the app, or null if the app doesn't exist */
    public List<String> listNames(String slug)
    {
        return DB.withConnection(() -> {
            App app = appRepository.findBySlug(slug);
            if (app == null)
            {
                return null;
            }
            return envRepository.findByAppId(app.getId()).stream().map(v -> v.getVarName()).toList();
        });
    }

    /**
     * @return false if the app doesn't exist
     * @throws IllegalArgumentException with a user-facing message on invalid input
     */
    public boolean set(String slug, String name, String value)
    {
        String cleanName = name == null ? "" : name.trim();
        validate(cleanName, value);
        String cleanValue = value == null ? "" : value;

        return DB.withTransaction(() -> {
            App app = appRepository.findBySlug(slug);
            if (app == null)
            {
                return false;
            }
            envRepository.upsert(app.getId(), cleanName, cleanValue);
            return true;
        });
    }

    /** @return false if the app or the variable doesn't exist */
    public boolean remove(String slug, String name)
    {
        return DB.withTransaction(() -> {
            App app = appRepository.findBySlug(slug);
            return app != null && envRepository.deleteByName(app.getId(), name == null ? "" : name.trim());
        });
    }

    public static void validate(String name, String value)
    {
        if (!NAME.matcher(name).matches())
        {
            throw new IllegalArgumentException("Variable name must match [A-Za-z_][A-Za-z0-9_]* (max 128 chars)");
        }
        if (value != null)
        {
            if (value.length() > MAX_VALUE_LENGTH)
            {
                throw new IllegalArgumentException("Value is too long (max " + MAX_VALUE_LENGTH + " chars)");
            }
            if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\0') >= 0)
            {
                throw new IllegalArgumentException("Value can't contain line breaks");
            }
        }
    }
}
