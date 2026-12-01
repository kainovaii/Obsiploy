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
 * With NPM_* configured, the proxy host and a Let's Encrypt certificate are
 * created/updated/deleted in Nginx Proxy Manager;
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

        java.util.Set<String> names = parse(domain);
        if (names.isEmpty()) { fail("Enter at least one domain (example: example.com www.example.com)"); return; }
        if (names.size() > 5) { fail("5 domains maximum"); return; }
        for (String n : names)
            if (!DOMAIN.matcher(n).matches()) { fail("Invalid domain: " + n); return; }
        String d = String.join(",", names);

        boolean taken = DB.withConnection(() -> appRepository.findAll().stream().anyMatch(o ->
                !String.valueOf(o.getId()).equals(String.valueOf(a.getId()))
                        && !java.util.Collections.disjoint(names, parse(o.getString("custom_domain")))));
        if (taken) { fail("One of these domains is already used by another app"); return; }

        Long hostId = hostIdOf(a);
        Long certId = null;
        String oldDomain = a.getString("custom_domain");
        boolean domainChanged = !names.equals(parse(oldDomain));
        String sslNote = null;

        try
        {
            // HTTP calls stay outside any DB transaction (SQLite is locked meanwhile otherwise)
            if (NpmClient.configured())
            {
                // the certificate attached to the current host is read from NPM (nothing is stored here)
                if (hostId != null)
                {
                    long attached = NpmClient.proxyHostCertificateId(hostId);
                    certId = attached > 0 ? attached : null;
                }

                // 1. certificate first (as before): kept when the domain did not change, else requested.
                //    A failure only means "no SSL": the proxy host is still created in HTTP.
                boolean reuse = certId != null && !domainChanged;
                long cert = reuse ? certId : 0L;
                if (!reuse && NpmClient.sslAvailable())
                {
                    try
                    {
                        cert = NpmClient.requestLetsEncryptCertificate(d);
                    }
                    catch (Exception e)
                    {
                        e.printStackTrace();
                        sslNote = describe(e);
                    }
                }

                // 2. the proxy host (create or update), with the certificate when there is one
                try
                {
                    if (hostId == null || !NpmClient.updateProxyHost(hostId, d, portOf(a), cert, cert > 0))
                    {
                        hostId = NpmClient.createProxyHost(d, portOf(a), cert, cert > 0);
                    }
                }
                catch (Exception e)
                {
                    if (!reuse && cert > 0L)
                    {
                        try { NpmClient.deleteCertificate(cert); } catch (Exception ignored) {}
                    }
                    throw e;
                }

                // 3. the previous certificate is not used anymore once the host points to the new one
                if (certId != null && !reuse)
                {
                    try { NpmClient.deleteCertificate(certId); } catch (Exception ignored) {}
                }
                certId = cert > 0 ? cert : null;
            }
        }
        catch (Exception e)
        {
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
        if (!NpmClient.configured())
            notice = "Domain saved. Create the proxy host in NPM: " + d.replace(",", ", ") + " -> this machine:" + portOf(a);
        else if (certId != null)
            notice = "Domain saved: proxy host and SSL certificate ready in Nginx Proxy Manager.";
        else if (sslNote != null)
            notice = "Domain saved in HTTP only. SSL certificate failed: " + sslNote;
        else
            notice = "Domain saved, proxy host ready in Nginx Proxy Manager (HTTP only: automatic SSL is disabled, NPM_LETSENCRYPT=false).";
    }

    @Action
    public void clear()
    {
        App a = load();
        if (!allowed(a)) { fail("Not allowed"); return; }

        Long hostId = hostIdOf(a);
        Long certId = null;
        String warning = "";
        try
        {
            if (NpmClient.configured())
            {
                if (hostId != null)
                {
                    long attached = NpmClient.proxyHostCertificateId(hostId);   // read before the host disappears
                    certId = attached > 0 ? attached : null;
                    NpmClient.deleteProxyHost(hostId);
                }
                // the certificate can only be removed once no host uses it
                if (certId != null)
                {
                    try { NpmClient.deleteCertificate(certId); }
                    catch (Exception e) { warning = " The SSL certificate could not be deleted in NPM (" + describe(e) + ")."; }
                }
            }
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
        notice = "Domain removed." + warning;
    }

    public String getCurrentDomain()
    {
        App a = load();
        if (a == null || !AppAccess.canAccess(a)) return "";
        return String.join(", ", parse(a.getString("custom_domain")));
    }

    /** Splits on spaces, commas, semicolons; lowercase, deduplicated, order kept (first = primary). */
    static java.util.Set<String> parse(String raw)
    {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (raw == null) return out;
        for (String n : raw.toLowerCase().split("[,\\s;]+"))
            if (!n.isBlank()) out.add(n.trim());
        return out;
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