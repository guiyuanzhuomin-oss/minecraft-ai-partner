package local.aipartner.client;

import com.google.gson.JsonParser;
import java.nio.file.*;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import org.slf4j.LoggerFactory;

/** Optional locally installed companion host; its Codex session stays idle until owner chat. */
public final class CompanionHostLifecycle {
    private static Process host;
    private static Path data;
    private CompanionHostLifecycle() {}
    public static void initialize() {
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            Path settings=net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("config/ai-partner-host.json");
            if(!Files.isRegularFile(settings))return;
            try {
                var config=JsonParser.parseString(Files.readString(settings)).getAsJsonObject();
                if(!config.has("enabled")||!config.get("enabled").getAsBoolean())return;
                Path python=Path.of(config.get("python").getAsString());
                Path script=Path.of(config.get("script").getAsString());
                data=Path.of(config.get("data_dir").getAsString());
                if(!Files.isRegularFile(python)||!Files.isRegularFile(script))throw new IllegalStateException("Companion host runtime missing");
                Files.createDirectories(data);
                host=new ProcessBuilder(python.toString(),"-X","utf8",script.toString(),"run","--instance",net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().toString(),
                    "--data-dir",data.toString(),"--parent-pid",Long.toString(ProcessHandle.current().pid()))
                    .directory(script.getParent().toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(data.resolve("launch.log").toFile())).start();
                LoggerFactory.getLogger("ai_partner_bridge").info("Local Terra companion host started");
            } catch(Exception e) {LoggerFactory.getLogger("ai_partner_bridge").warn("Could not start optional companion host",e);}
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            if(host!=null && host.isAlive() && data!=null)try {Files.writeString(data.resolve("stop.flag"),"stop");}
            catch(Exception ignored) {}
        });
    }
}
