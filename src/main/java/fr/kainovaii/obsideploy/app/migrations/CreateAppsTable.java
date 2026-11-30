package fr.kainovaii.obsideploy.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateAppsTable extends Migration
{
    @Override
    public void up()
    {
        createTable("apps", table -> {
            table.id();
            table.string("slug").notNull().unique();
            table.string("name").notNull();
            table.string("repo_url").notNull();
            table.string("branch").notNull().defaultValue("'main'");
            table.string("dockerfile_path").notNull().defaultValue("'Dockerfile'");
            table.string("context_path").notNull().defaultValue("'.'");
            table.integer("internal_port").notNull().defaultValue(8080);
            table.string("subdomain").notNull().unique();
            table.string("active_container_id");
            table.bigInteger("owner_id");
            table.string("webhook_secret");
            table.bigInteger("node_id");
            table.string("custom_domain");
            table.bigInteger("npm_host_id");
            table.timestamps();
        });
    }

    @Override
    public void down()
    {
        dropTable("apps");
    }
}