package fr.kainovaii.obsideploy.app.deployment;

import com.obsidian.core.database.DB;
import fr.kainovaii.obsideploy.app.deployment.docker.Docker;
import fr.kainovaii.obsideploy.app.deployment.runtime.CliContainerRuntime;
import fr.kainovaii.obsideploy.app.deployment.runtime.ContainerRuntime;
import fr.kainovaii.obsideploy.app.models.App;
import fr.kainovaii.obsideploy.app.models.Node;
import fr.kainovaii.obsideploy.app.repository.NodeRepository;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Maps an app to the machine it lives on. apps.node_id empty/0 = the local daemon.
 * Everything that talks to Docker for a given app goes through here.
 */
public final class NodeResolver
{
    private static final NodeRepository NODES = new NodeRepository();
    private static final ConcurrentHashMap<String, CliContainerRuntime> RUNTIMES = new ConcurrentHashMap<>();

    private NodeResolver() {}

    /** The node of the app, or null for the local daemon. Throws if the node is gone or disabled. */
    public static Node nodeOf(App app)
    {
        long id = nodeId(app);
        if (id <= 0) return null;

        Node node = DB.withConnection(() -> NODES.findById(id));
        if (node == null) throw new IllegalStateException("Node #" + id + " of this app no longer exists");
        if (!node.isEnabled()) throw new IllegalStateException("Node '" + node.getName() + "' is disabled");
        return node;
    }

    public static Docker dockerFor(App app)
    {
        Node n = nodeOf(app);
        return n == null ? Docker.local() : Docker.forHost(n.getSshHost());
    }

    /** Same, but never throws: null when the node is unavailable (for read-only UI code). */
    public static Docker dockerOrNull(App app)
    {
        try { return dockerFor(app); }
        catch (Exception e) { return null; }
    }

    /** Host to build public links with: the node's public host, or null for the local node / unknown. */
    public static String publicHostOf(App app)
    {
        try
        {
            Node n = nodeOf(app);
            return n == null || n.getPublicHost().isBlank() ? null : n.getPublicHost().trim();
        }
        catch (Exception e) { return null; }
    }

    /** Runtime bound to the app's node; the given default (local) when the app has no node. */
    public static ContainerRuntime runtimeOrDefault(App app, ContainerRuntime local)
    {
        Node n = nodeOf(app);
        if (n == null) return local;
        String key = n.getSshHost() + "|" + n.getPublicHost();
        return RUNTIMES.computeIfAbsent(key,
                k -> new CliContainerRuntime(Docker.forHost(n.getSshHost()), n.getPublicHost()));
    }

    private static long nodeId(App app)
    {
        if (app == null) return 0;
        Object v = app.get("node_id");
        return v instanceof Number ? ((Number) v).longValue() : 0;   // the ORM gives 0 for NULL
    }
}
