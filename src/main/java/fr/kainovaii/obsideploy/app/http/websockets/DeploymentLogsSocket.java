package fr.kainovaii.obsideploy.app.http.websockets;

import com.google.gson.Gson;
import com.obsidian.core.routing.methods.WebSocket;
import fr.kainovaii.obsideploy.app.deployment.DeploymentEngine;
import fr.kainovaii.obsideploy.app.deployment.DeploymentRuntimeHolder;
import fr.kainovaii.obsideploy.app.models.Deployment;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketConnect;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@org.eclipse.jetty.websocket.api.annotations.WebSocket
@WebSocket("/ws/deployments")
public class DeploymentLogsSocket {
    private static final Gson gson = new Gson();
    private static final Map<Session, String> subscriptions = new ConcurrentHashMap<>();

    @OnWebSocketConnect
    public void onConnect(Session session) {
        subscriptions.put(session, "");
    }

    @OnWebSocketMessage
    public void onMessage(Session session, String message) throws IOException {
        SubscribePayload req = gson.fromJson(message, SubscribePayload.class);
        if (req != null && req.deploymentId != null && !req.deploymentId.isBlank()) {
            String id = req.deploymentId.trim();
            subscriptions.put(session, id);

            DeploymentEngine engine = DeploymentRuntimeHolder.get().deploymentEngine();
            Deployment dep = engine.findByJobId(id);
            String status = dep != null ? dep.getStatus() : null;
            List<String> history = engine.getLogs(id);
            send(session, new LogEvent(id, status, history != null ? history : List.of(), true));
        }
    }

    @OnWebSocketClose
    public void onClose(Session session, int statusCode, String reason) {
        subscriptions.remove(session);
    }

    @OnWebSocketError
    public void onError(Session session, Throwable error) {
        subscriptions.remove(session);
    }

    public static void broadcastLog(String deploymentId, String status, String line) {
        List<String> lines = line != null ? List.of(line) : List.of();
        LogEvent payload = new LogEvent(deploymentId, status, lines, false);
        String json = gson.toJson(payload);

        for (Map.Entry<Session, String> entry : subscriptions.entrySet()) {
            Session s = entry.getKey();
            if (deploymentId.equals(entry.getValue()) && s.isOpen()) {
                try {
                    s.getRemote().sendString(json);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static void send(Session session, Object obj) throws IOException {
        if (session.isOpen()) {
            session.getRemote().sendString(gson.toJson(obj));
        }
    }

    private record SubscribePayload(String action, String deploymentId) {}
    private record LogEvent(String deploymentId, String status, List<String> lines, boolean snapshot) {}
}