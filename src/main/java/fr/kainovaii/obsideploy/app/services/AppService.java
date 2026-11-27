package fr.kainovaii.obsideploy.app.services;

import com.obsidian.core.database.DB;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.repository.AppRepository;

import java.util.List;

/** App creation/lookup shared by the REST API and the LiveComponents. */
public class AppService
{
    private final AppRepository appRepository = new AppRepository();

    public List<App> findAll()
    {
        return DB.withConnection(appRepository::findAll);
    }

    public App findBySlug(String slug)
    {
        return DB.withConnection(() -> appRepository.findBySlug(slug));
    }

    public App findById(long id)
    {
        return findAll().stream()
                .filter(a -> String.valueOf(a.getId()).equals(String.valueOf(id)))
                .findFirst()
                .orElse(null);
    }

    /** @throws IllegalArgumentException with a user-facing message on invalid input */
    public App create(String slug, String name, String repoUrl, String branch,
                      String dockerfilePath, String contextPath, int internalPort, String subdomain)
    {
        slug = blankToNull(slug);
        name = blankToNull(name);
        repoUrl = blankToNull(repoUrl);

        if (slug == null || name == null || repoUrl == null)
        {
            throw new IllegalArgumentException("Fields 'slug', 'name' and 'repo_url' are required");
        }
        if (!slug.matches("[a-z0-9]([a-z0-9-]*[a-z0-9])?"))
        {
            throw new IllegalArgumentException("'slug' must be lowercase letters, digits and dashes");
        }
        if (!isValidRepoUrl(repoUrl))
        {
            throw new IllegalArgumentException("Invalid 'repo_url': use an https://, http://, ssh:// or git@host:path URL");
        }

        String finalSlug = slug;
        String finalName = name;
        String finalRepo = repoUrl;
        String finalBranch = orDefault(branch, "main");
        String finalDockerfile = orDefault(dockerfilePath, "Dockerfile");
        String finalContext = orDefault(contextPath, ".");
        int finalPort = internalPort > 0 && internalPort <= 65535 ? internalPort : 8080;
        String finalSubdomain = orDefault(subdomain, slug + ".localhost");

        if (findBySlug(finalSlug) != null)
        {
            throw new IllegalArgumentException("An app with this slug already exists");
        }

        return DB.withTransaction(() -> appRepository.create(
                finalSlug, finalName, finalRepo, finalBranch, finalDockerfile, finalContext, finalPort, finalSubdomain
        ));
    }

    /**
     * Only plain network remotes are accepted: this blocks local paths, file:// and git's
     * "ext::" transport (which runs arbitrary commands), and anything that looks like an option.
     */
    public static boolean isValidRepoUrl(String url)
    {
        if (url == null || url.startsWith("-") || url.chars().anyMatch(c -> c <= ' ' || c == 127))
        {
            return false;
        }
        return url.matches("(?i)(https?|ssh|git)://[^/]+/.+")
                || url.matches("[A-Za-z0-9._-]+@[A-Za-z0-9.-]+:[^:].*");
    }

    private static String blankToNull(String s)
    {
        if (s == null)
        {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String orDefault(String s, String fallback)
    {
        String t = blankToNull(s);
        return t != null ? t : fallback;
    }
}
