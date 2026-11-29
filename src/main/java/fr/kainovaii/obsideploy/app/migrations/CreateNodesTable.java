package fr.kainovaii.obsideploy.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateNodesTable extends Migration
{
    @Override
    public void up()
    {
        createTable("nodes", table -> {
            table.id();
            table.string("name").notNull().unique();
            table.string("ssh_host").notNull();
            table.string("public_host").notNull();
            table.integer("enabled").notNull().defaultValue(1);
            table.timestamps();
        });
    }

    @Override
    public void down()
    {
        dropTable("nodes");
    }
}
