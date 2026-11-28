package fr.kainovaii.obsideploy.app.components;

import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.annotations.Prop;
import com.obsidian.core.livecomponents.annotations.State;
import com.obsidian.core.livecomponents.core.LiveComponent;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.security.AppAccess;
import fr.kainovaii.obsideploy.app.services.AppService;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@LiveComponentImpl
public class ContainerFiles extends LiveComponent
{
    private static final long MAX_EDIT_BYTES = 512L * 1024L;

    @Prop
    private String slug;

    @State private String currentDir = "/";
    @State private String selectedFile = "";
    @State private String fileContent = "";
    @State private String error = "";
    @State private String notice = "";

    private final AppService appService = new AppService();

    private String activeContainerId()
    {
        if (slug == null || slug.isBlank())
        {
            return "";
        }
        App app = appService.findBySlug(slug);
        if (app == null || app.getActiveContainerId() == null || !AppAccess.canAccess(app))
        {
            // not found, no container, or not the owner: behaves as "no container" for every action
            return "";
        }
        return app.getActiveContainerId().trim();
    }

    /** Normalizes a container path and rejects ".." traversal segments. */
    private String normalizeContainerPath(String rawPath)
    {
        String p = (rawPath == null || rawPath.isBlank()) ? "/" : rawPath.trim().replace('\\', '/');
        if (!p.startsWith("/"))
        {
            p = "/" + p;
        }
        List<String> parts = new ArrayList<>();
        for (String seg : p.split("/"))
        {
            if (seg.isEmpty() || ".".equals(seg))
            {
                continue;
            }
            if ("..".equals(seg))
            {
                throw new SecurityException("Path traversal ('..') is not allowed");
            }
            parts.add(seg);
        }
        return parts.isEmpty() ? "/" : "/" + String.join("/", parts);
    }

    private String joinContainerPath(String dir, String name)
    {
        String base = normalizeContainerPath(dir);
        if ("/".equals(base))
        {
            return normalizeContainerPath("/" + name);
        }
        return normalizeContainerPath(base + "/" + name);
    }

    @Action
    public void openDir(String targetPath)
    {
        try
        {
            String containerId = requireContainerId();
            String norm = normalizeContainerPath(targetPath);

            String script = "if [ -d \"$1\" ]; then exit 0; else exit 2; fi";
            ExecResult res = execInContainer(containerId, List.of("sh", "-c", script, "sh", norm), null, 10);
            if (res.exitCode() != 0)
            {
                error = "Not a directory: " + norm;
                return;
            }

            currentDir = norm;
            error = "";
            notice = "";
        }
        catch (Exception e)
        {
            error = e.getMessage() != null ? e.getMessage() : "Failed to open directory";
        }
    }

    @Action
    public void goParent()
    {
        if ("/".equals(currentDir))
        {
            return;
        }
        String norm = normalizeContainerPath(currentDir);
        int idx = norm.lastIndexOf('/');
        String parent = (idx <= 0) ? "/" : norm.substring(0, idx);
        openDir(parent);
    }

    @Action
    public void openFile(String filePath)
    {
        try
        {
            String containerId = requireContainerId();
            String norm = normalizeContainerPath(filePath);

            String checkAndRead =
                    "if [ ! -f \"$1\" ]; then echo 'ERR:NOT_FOUND' >&2; exit 2; fi; " +
                            "sz=$(wc -c < \"$1\" 2>/dev/null || echo 0); " +
                            "if [ \"$sz\" -gt " + MAX_EDIT_BYTES + " ]; then echo 'ERR:TOO_LARGE' >&2; exit 3; fi; " +
                            "cat -- \"$1\"";

            ExecResult res = execInContainer(containerId, List.of("sh", "-c", checkAndRead, "sh", norm), null, 15);
            if (res.exitCode() == 3)
            {
                error = "File too large to edit in browser (> 512 KB)";
                return;
            }
            if (res.exitCode() != 0)
            {
                error = "Unable to read file: " + norm + (res.output().isBlank() ? "" : " (" + res.output().trim() + ")");
                return;
            }

            fileContent = res.output();
            selectedFile = norm;
            error = "";
            notice = "";
        }
        catch (Exception e)
        {
            error = e.getMessage() != null ? e.getMessage() : "Failed to read file";
        }
    }

    @Action
    public void saveFile()
    {
        if (selectedFile == null || selectedFile.isBlank())
        {
            error = "No file selected";
            return;
        }
        try
        {
            String containerId = requireContainerId();
            String norm = normalizeContainerPath(selectedFile);
            byte[] payload = (fileContent == null ? "" : fileContent).getBytes(StandardCharsets.UTF_8);

            String writeScript = "cat > \"$1\"";
            ExecResult res = execInContainer(containerId, List.of("sh", "-c", writeScript, "sh", norm), payload, 15);
            if (res.exitCode() != 0)
            {
                error = "Save failed: " + (res.output().isBlank() ? "exit " + res.exitCode() : res.output().trim());
                notice = "";
                return;
            }

            error = "";
            notice = "Saved " + norm + " (ephemeral unless mounted on a volume)";
        }
        catch (Exception e)
        {
            error = e.getMessage() != null ? e.getMessage() : "Save failed";
            notice = "";
        }
    }

    public List<Object> getEntries()
    {
        List<Object> out = new ArrayList<>();
        String containerId = activeContainerId();
        if (containerId.isEmpty())
        {
            return out;
        }

        try
        {
            String dir = normalizeContainerPath(currentDir);
            String listScript =
                    "cd \"$1\" 2>/dev/null || exit 2; " +
                            "for f in .[!.]* ..[!.]* *; do " +
                            "  [ -e \"$f\" ] || continue; " +
                            "  [ \"$f\" = \".\" ] || [ \"$f\" = \"..\" ] && continue; " +
                            "  if [ -d \"$f\" ]; then " +
                            "    printf 'D|%s|0\\n' \"$f\"; " +
                            "  elif [ -f \"$f\" ]; then " +
                            "    sz=$(wc -c < \"$f\" 2>/dev/null || echo 0); " +
                            "    printf 'F|%s|%s\\n' \"$f\" \"$sz\"; " +
                            "  fi; " +
                            "done";

            ExecResult res = execInContainer(containerId, List.of("sh", "-c", listScript, "sh", dir), null, 10);
            if (res.exitCode() != 0)
            {
                return out;
            }

            List<Map<String, Object>> parsed = new ArrayList<>();
            for (String line : res.output().split("\\R"))
            {
                if (line.isEmpty())
                {
                    continue;
                }
                String[] parts = line.split("\\|", 3);
                if (parts.length < 3)
                {
                    continue;
                }
                boolean isDir = "D".equals(parts[0]);
                String name = parts[1];
                long size = 0L;
                try
                {
                    size = Long.parseLong(parts[2].trim());
                }
                catch (NumberFormatException ignored)
                {
                }

                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", name);
                m.put("path", joinContainerPath(dir, name));
                m.put("isDir", isDir);
                m.put("size", size);
                parsed.add(m);
            }

            parsed.sort(Comparator
                    .comparing((Map<String, Object> m) -> !(Boolean) m.get("isDir"))
                    .thenComparing(m -> String.valueOf(m.get("name")).toLowerCase()));

            out.addAll(parsed);
        }
        catch (Exception e)
        {
            error = e.getMessage() != null ? e.getMessage() : "Failed to list directory";
        }
        return out;
    }

    private String requireContainerId()
    {
        String cid = activeContainerId();
        if (cid.isEmpty())
        {
            throw new IllegalStateException("No active container for app: " + slug);
        }
        return cid;
    }

    private ExecResult execInContainer(String containerId, List<String> containerCmd, byte[] stdinBytes, int timeoutSeconds)
            throws Exception
    {
        List<String> fullCmd = new ArrayList<>();
        fullCmd.add("docker");
        fullCmd.add("exec");
        if (stdinBytes != null)
        {
            fullCmd.add("-i");
        }
        fullCmd.add(containerId);
        fullCmd.addAll(containerCmd);

        ProcessBuilder pb = new ProcessBuilder(fullCmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();

        if (stdinBytes != null)
        {
            try (OutputStream os = p.getOutputStream())
            {
                os.write(stdinBytes);
                os.flush();
            }
        }

        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8)))
        {
            String line;
            while ((line = reader.readLine()) != null)
            {
                sb.append(line).append("\n");
            }
        }

        boolean finished = p.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished)
        {
            p.destroyForcibly();
            throw new IllegalStateException("docker exec timed out after " + timeoutSeconds + "s");
        }

        return new ExecResult(p.exitValue(), sb.toString());
    }

    private record ExecResult(int exitCode, String output) {}

    public String getSlug() { return slug; }
    public String getCurrentDir() { return currentDir; }
    public boolean isHasContainer() { return !activeContainerId().isEmpty(); }
    public boolean isCanGoParent() { return !"/".equals(normalizeContainerPath(currentDir)); }
    public String getSelectedFile() { return selectedFile; }
    public String getFileContent() { return fileContent; }
    public String getError() { return error; }
    public String getNotice() { return notice; }

    @Override
    public String template() { return "components/container-files.html"; }
}