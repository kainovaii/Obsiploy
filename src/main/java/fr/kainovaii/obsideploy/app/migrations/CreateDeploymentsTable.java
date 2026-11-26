package fr.kainovaii.obsideploy.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateDeploymentsTable extends Migration
{
    @Override
    public void up()
    {
        createTable("deployments", table -> {
            table.id();
            table.string("job_id").notNull().unique();
            table.bigInteger("app_id").notNull();
            table.string("status").notNull().defaultValue("QUEUED");
            table.string("container_id");
            table.text("logs");
            table.timestamps();
        });
    }

    @Override
    public void down()
    {
        dropTable("deployments");
    }
}