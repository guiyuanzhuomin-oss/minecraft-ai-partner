package local.aipartner;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;

/** Execute the installed game's complete command tree, returning bounded feedback. */
public final class CompanionCommands implements CommandSource {
    private final JsonArray messages = new JsonArray();
    private int characters, successes, failures, value;

    public static JsonObject execute(ServerPlayer player, String command, String actor) {
        String text = command.strip();
        if (text.isEmpty() || text.length() > 32767 || text.contains("\n") || text.contains("\r") || text.indexOf('\0') >= 0)
            throw new IllegalArgumentException("请提供一条1～32767字符的Minecraft指令");
        CompanionCommands feedback = new CompanionCommands();
        CommandSourceStack source = player.createCommandSourceStack();
        if (actor.equals("companion")) {
            var companion = CompanionManager.existing(player);
            source = source.withEntity(companion).withPosition(companion.position()).withRotation(companion.getRotationVector());
        } else if (!actor.equals("player")) throw new IllegalArgumentException("执行者须为player或companion");
        source = source.withSource(feedback).withPermission(PermissionSet.ALL_PERMISSIONS)
                .withCallback((success, result) -> {
                    if (success) feedback.successes++; else feedback.failures++;
                    feedback.value = result;
                });
        player.level().getServer().getCommands().performPrefixedCommand(source, text);
        JsonObject result = new JsonObject();
        result.addProperty("ok", feedback.successes > 0);
        result.addProperty("actor", actor);
        result.addProperty("successful_executions", feedback.successes);
        result.addProperty("failed_executions", feedback.failures);
        result.addProperty("result", feedback.value);
        result.add("messages", feedback.messages);
        return result;
    }

    @Override public void sendSystemMessage(Component message) {
        if (messages.size() >= 20 || characters >= 4000) return;
        String text = message.getString();
        text = text.substring(0, Math.min(text.length(), 4000 - characters));
        messages.add(text);
        characters += text.length();
    }
    @Override public boolean acceptsSuccess() { return true; }
    @Override public boolean acceptsFailure() { return true; }
    @Override public boolean shouldInformAdmins() { return false; }
}
