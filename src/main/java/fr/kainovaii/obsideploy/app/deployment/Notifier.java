package fr.kainovaii.obsideploy.app.deployment;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Fire-and-forget deployment notifications (Discord / Slack-compatible incoming webhook).
 *
 *   NOTIFY_WEBHOOK_URL  incoming webhook URL (empty = notifications off)
 *   NOTIFY_ON           "failed" (default) or "all" (also notify successful deploys)
 */
public final class Notifier
{
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private Notifier() {}

    public static boolean enabled()
    {
        String url = System.getenv("NOTIFY_WEBHOOK_URL");
        return url != null && url.startsWith("http");
    }

    public static void failed(String app, String jobId, String reason)
    {
        send("❌ **" + app + "** deployment `" + jobId + "` failed" + (reason == null || reason.isBlank() ? "" : ": " + reason));
    }

    public static void succeeded(String app, String jobId)
    {
        if (!"all".equalsIgnoreCase(System.getenv("NOTIFY_ON"))) return;
        send("✅ **" + app + "** deployed (`" + jobId + "`)");
    }

    private static void send(String text)
    {
        if (!enabled()) return;
        String clipped = text.length() > 1500 ? text.substring(0, 1500) + "…" : text;
        // "content" = Discord, "text" = Slack; each ignores the other key.
        String json = "{\"content\":" + quote(clipped) + ",\"text\":" + quote(clipped) + "}";
        try
        {
            HttpRequest req = HttpRequest.newBuilder(URI.create(System.getenv("NOTIFY_WEBHOOK_URL")))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            CLIENT.sendAsync(req, HttpResponse.BodyHandlers.discarding());
        }
        catch (Exception ignored)
        {
        }
    }

    private static String quote(String s)
    {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray())
        {
            switch (c)
            {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
            }
        }
        return b.append('"').toString();
    }
}