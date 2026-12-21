package local.utopia;
import com.google.gson.JsonObject;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.ScreenshotRecorder;
import org.lwjgl.glfw.GLFW;

public final class PartnerClient implements ClientModInitializer {
    private static net.minecraft.util.Identifier skin;
    public static net.minecraft.util.Identifier skinFor(net.minecraft.client.network.AbstractClientPlayerEntity player) {
        return Partner.looksLikePartner(player)?skin:null;
    }
    private KeyBinding key(String id,InputUtil.Type type,int code){
        return KeyBindingHelper.registerKeyBinding(new KeyBinding("key.ai_partner_bridge."+id,type,code,"key.categories.gameplay"));
    }
    public void onInitializeClient(){
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.registerGlobalReceiver(
            Partner.IDENTITY_PACKET,(client,handler,buf,sender)->Partner.clientPartner=buf.readUuid());
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register(
            (handler,client)->Partner.clientPartner=null);
        net.fabricmc.fabric.api.client.screenhandler.v1.ScreenRegistry.register(PartnerBag.TYPE,PartnerBagScreen::new);
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STARTED.register(c->{
            var path=c.runDirectory.toPath().resolve("config/ai-partner-companion.png");
            if(Files.isRegularFile(path))try(var in=Files.newInputStream(path)){
                var texture=new net.minecraft.client.texture.NativeImageBackedTexture(NativeImage.read(in));
                skin=c.getTextureManager().registerDynamicTexture("ai_partner_companion",texture);
            }catch(Exception ex){org.slf4j.LoggerFactory.getLogger("ai_partner_bridge").warn("Unable to load private skin",ex);}
        });
        local.aipartner.client.CompanionHostLifecycle.initialize();
        var menu=key("menu",InputUtil.Type.KEYSYM,GLFW.GLFW_KEY_G);
        var look=key("focus",InputUtil.Type.KEYSYM,GLFW.GLFW_KEY_H);
        var up=key("seat",InputUtil.Type.MOUSE,GLFW.GLFW_MOUSE_BUTTON_5);
        var down=key("stand",InputUtil.Type.MOUSE,GLFW.GLFW_MOUSE_BUTTON_4);
        ClientTickEvents.END_CLIENT_TICK.register(c->{
            if(c.player==null||c.getNetworkHandler()==null||c.currentScreen!=null)return;
            while(menu.wasPressed())c.getNetworkHandler().sendChatCommand("partner menu");
            while(look.wasPressed())c.getNetworkHandler().sendChatCommand("partner look");
            while(up.wasPressed())c.getNetworkHandler().sendChatCommand(c.player.isSneaking()?"partner carry":"partner sit_at");
            while(down.wasPressed())c.getNetworkHandler().sendChatCommand(c.player.isSneaking()?"partner drop":"partner stand");
        });
        LegacyBridge.capture=id->{
            var c=MinecraftClient.getInstance();
            var future=c.submit(()->{
                if(c.player==null || c.getServer()!=Partner.current.server || !id.equals(c.player.getUuid()) || c.currentScreen!=null || c.getCameraEntity()!=c.player)throw new IllegalArgumentException("没有可读取的本机玩家视角。");
                long time=System.currentTimeMillis();
                try(var raw=ScreenshotRecorder.takeScreenshot(c.getFramebuffer())){
                    int w=Math.min(960,raw.getWidth()),h=Math.max(1,raw.getHeight()*w/raw.getWidth());
                    var dir=c.runDirectory.toPath().resolve("config/ai-partner-frames");Files.createDirectories(dir);
                    var file=dir.resolve("frame-"+time+"-"+UUID.randomUUID()+".png");
                    try(var scaled=new NativeImage(w,h,false)){raw.resizeSubRectTo(0,0,raw.getWidth(),raw.getHeight(),scaled);scaled.writeTo(file);}
                    try(var files=Files.list(dir)){for(var old:files.filter(f->f.getFileName().toString().matches("frame-[0-9]+-[a-f0-9-]+\\.png")).sorted(Comparator.reverseOrder()).skip(16).toList())Files.deleteIfExists(old);}
                    var o=new JsonObject();o.addProperty("path",file.toAbsolutePath().toString());o.addProperty("view","player");o.addProperty("captured_at_ms",time);o.addProperty("width",w);o.addProperty("height",h);return o;
                }catch(java.io.IOException ex){throw new IllegalStateException(ex);}
            });
            try{return future.get(4,TimeUnit.SECONDS);}catch(Exception ex){future.cancel(false);throw new IllegalArgumentException("读取游戏画面超时或失败。");}
        };
    }
}
