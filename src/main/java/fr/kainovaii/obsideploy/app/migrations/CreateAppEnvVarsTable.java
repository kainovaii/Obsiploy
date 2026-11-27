package fr.kainovaii.obsideploy.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateAppEnvVarsTable extends Migration
{
    @Override
    public void up()
    {
        createTable("app_env_vars", table -> {
            table.id();
            table.bigInteger("app_id").notNull();
            table.string("var_name").notNull();
            table.text("var_value").notNull();
            table.timestamps();
            table.uniqueIndex("app_id", "var_name");
        });
    }

    @Override
    public void down()
    {
        dropTable("app_env_vars");
    }
}
