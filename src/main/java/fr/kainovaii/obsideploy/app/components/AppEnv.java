package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.livecomponents.*;
import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.Prop;
import com.obsidian.core.livecomponents.annotations.State;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.security.AppAccess;
import fr.kainovaii.obsideploy.app.services.AppEnvService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Environment variables of one app. Names are listed, values are write-only. */
@LiveComponentImpl
public class AppEnv extends LiveComponent
{
    @Prop
    private String slug;

    @State private String varName = "";
    @State private String varValue = "";
    @State private String error = "";
    @State private String notice = "";

    private final AppEnvService envService = new AppEnvService();

    @Action
    public void save()
    {
        if (!AppAccess.canAccessSlug(slug)) { error = "App not found"; notice = ""; return; }
        try
        {
            if (!envService.set(slug, varName, varValue))
            {
                error = "App not found";
                notice = "";
                return;
            }
            varName = "";
            varValue = "";
            error = "";
            notice = "Saved. Applied on the next deploy.";
        }
        catch (IllegalArgumentException e)
        {
            error = e.getMessage();
            notice = "";
        }
    }

    @Action
    public void remove(int index)
    {
        if (!AppAccess.canAccessSlug(slug)) { error = "App not found"; notice = ""; return; }
        List<String> names = envService.listNames(slug);
        if (names == null || index < 0 || index >= names.size())
        {
            error = "Variable not found";
            notice = "";
            return;
        }
        envService.remove(slug, names.get(index));
        error = "";
        notice = "Removed. Applied on the next deploy.";
    }

    public List<Map<String, Object>> getVars()
    {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!AppAccess.canAccessSlug(slug)) return out;
        List<String> names = envService.listNames(slug);
        if (names != null)
        {
            for (int i = 0; i < names.size(); i++)
            {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("idx", i);
                m.put("name", names.get(i));
                out.add(m);
            }
        }
        return out;
    }

    public String getSlug() { return slug; }
    public String getVarName() { return varName; }
    public String getVarValue() { return varValue; }
    public String getError() { return error; }
    public String getNotice() { return notice; }

    @Override
    public String template() { return "components/app-env.html"; }
}