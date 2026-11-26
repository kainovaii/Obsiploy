package fr.kainovaii.obsideploy.app.http;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import spark.Response;

import java.time.Instant;

public final class Json
{
    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(Instant.class, (JsonSerializer<Instant>) (src, type, ctx) ->
                    src == null ? null : new JsonPrimitive(src.toString()))
            .create();

    private Json()
    {
    }

    public static Gson gson()
    {
        return GSON;
    }

    /** Sets status + content type and serializes the body. */
    public static String send(Response res, int status, Object body)
    {
        res.status(status);
        res.type("application/json");
        return GSON.toJson(body);
    }
}
