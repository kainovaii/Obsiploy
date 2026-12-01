package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.database.DB;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.Prop;
import com.obsidian.core.livecomponents.annotations.State;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.deployment.PortMode;
import fr.kainovaii.obsideploy.app.deployment.npm.NpmClient;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.repository.AppRepository;
import fr.kainovaii.obsideploy.app.security.AppAccess;

import java.util.regex.Pattern;

/**
 * Custom domain of one app (ADMIN only: a domain routes public traffic).
 * With NPM_* configured, the proxy host and SSL certificate are created/updated/deleted in Nginx Proxy Manager;
 * otherwise only the domain is stored (the proxy host is created by hand in NPM).
 */
@LiveComponentImpl
public class AppDomain extends LiveComponent
{
    private static final Pattern DOMAIN =
            Pattern.compile("(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}");

    @Prop
    private String slug;

    @State private String domain = "";
    @State private String error = "";
    @State private String notice = "";

    private final AppRepository appRepository = new AppRepository();

    private App load()
    {
        return DB.withConnection(() -> appRepository.findBySlug(slug));
    }

    private boolean allowed(App a)
    {
        return a != null && AppAccess.isAdmin() && AppAccess.canAccess(a);
    }

    private static int portOf(App a)
    {
        return PortMode.fixedPort(Integer.parseInt(String.valueOf(a.getId())));
    }

    /** An exception message is often null (ConnectException, timeouts...): say what happened anyway. */
    private static String describe(Exception e)
    {
        String m = e.getMessage();
        if (m != null && !m.isBlank()) return m;
        Throwable c = e.getCause();
        String cause = c == null ? "" : " (" + c.getClass().getSimpleName() + (c.getMessage() == null ? "" : ": " + c.getMessage()) + ")";
        return e.getClass().getSimpleName() + cause;
    }

    /** NPM host id stored on the app, or null (the ORM may give 0 for an empty column). */
    private static Long hostIdOf(App a)
    {
        Object v = a.get("npm_host_id");
        if (!(v instanceof Number)) return null;
        long id = ((Number) v).longValue();
        return id > 0 ? id : null;
    }

    private void fail(String msg) { error = msg; notice = ""; }

    @Action
    public void save()
    {
        App a = load();
        if (!allowed(a)) { fail("Not allowed"); return; }

        String d = domain == null ? "" : domain.trim().toLowerCase();
        if (!DOMAIN.matcher(d).matches()) { fail("Invalid domain (example: app.example.com)"); return; }

        boolean taken = DB.withConnection(() -> appRepository.findAll().stream().anyMatch(o ->
                !String.valueOf(o.getId()).equals(String.valueOf(a.getId())) && d.equalsIgnoreCase(o.getString("custom_domain"))));
        if (taken) { fail("This domain is already used by another app"); return; }

        Long hostId = hostIdOf(a);
        long certId = 0L;
        boolean sslEnabled = false;
        try
        {
            // HTTP calls stay outside any DB transaction (SQLite is locked meanwhile otherwise)
            if (NpmClient.configured())
            {
                certId = NpmClient.requestLetsEncryptCertificate(d, null);
                sslEnabled = true;

                if (hostId == null || !NpmClient.updateProxyHost(hostId, d, portOf(a), certId, sslEnabled))
                {
                    hostId = NpmClient.createProxyHost(d, portOf(a), certId, sslEnabled);
                }
            }
        }
        catch (Exception e)
        {
            if (certId > 0L)
            {
                try { NpmClient.deleteCertificate(certId); } catch (Exception ignored) {}
            }
            e.printStackTrace();
            fail("Nginx Proxy Manager: " + describe(e));
            return;
        }

        Long finalHostId = hostId;
        DB.withTransaction(() -> {
            a.set("custom_domain", d);
            a.set("npm_host_id", finalHostId);
            a.saveIt();
            return null;
        });
        domain = "";
        error = "";
        notice = NpmClient.configured()
                ? "Domain saved, proxy host and SSL certificate configured in Nginx Proxy Manager."
                : "Domain saved. Create the proxy host in NPM: " + d + " -> this machine:" + portOf(a);
    }

    @Action
    public void clear()
    {
        App a = load();
        if (!allowed(a)) { fail("Not allowed"); return; }

        Long hostId = hostIdOf(a);
        try
        {
            if (hostId != null && NpmClient.configured()) NpmClient.deleteProxyHost(hostId);
        }
        catch (Exception e)
        {
            e.printStackTrace();
            fail("Nginx Proxy Manager: " + describe(e));
            return;
        }

        DB.withTransaction(() -> {
            a.set("custom_domain", null);
            a.set("npm_host_id", null);
            a.saveIt();
            return null;
        });
        error = "";
        notice = "Domain removed.";
    }

    public String getCurrentDomain()
    {
        App a = load();
        if (a == null || !AppAccess.canAccess(a)) return "";
        String d = a.getString("custom_domain");
        return d == null ? "" : d;
    }

    public boolean isAdmin() { return AppAccess.isAdmin(); }
    public boolean isNpm() { return NpmClient.configured(); }
    public String getSlug() { return slug; }
    public String getDomain() { return domain; }
    public String getError() { return error; }
    public String getNotice() { return notice; }

    @Override
    public String template() { return "components/app-domain.html"; }
}