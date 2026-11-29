package fr.kainovaii.obsideploy.app.repository;

import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsideploy.app.models.Node;

@Repository
public class NodeRepository extends BaseRepository<Node>
{
    public NodeRepository()
    {
        super(Node.class);
    }

    public Node findById(Object id)
    {
        return findBy("id", id);
    }

    public Node findByName(String name)
    {
        return findBy("name", name);
    }

    public Node create(String name, String sshHost, String publicHost)
    {
        Node node = new Node();
        node.set("name", name);
        node.set("ssh_host", sshHost);
        node.set("public_host", publicHost);
        node.set("enabled", 1);
        node.saveIt();
        return node;
    }
}
