package fr.kainovaii.obsideploy.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;

/** A machine Obsiploy deploys apps on, driven through "docker -H ssh://...". The local daemon is implicit (no row). */
@Table("nodes")
public class Node extends Model
{
    public Object getId() { return getLong("id"); }

    public String getName() { return getString("name"); }

    /** e.g. ssh://deploy@1.2.3.4 */
    public String getSshHost() { String v = getString("ssh_host"); return v == null ? "" : v; }

    /** Host used to build public links to the apps of this node. */
    public String getPublicHost() { String v = getString("public_host"); return v == null ? "" : v; }

    public boolean isEnabled() { Integer v = getInteger("enabled"); return v == null || v != 0; }
}
