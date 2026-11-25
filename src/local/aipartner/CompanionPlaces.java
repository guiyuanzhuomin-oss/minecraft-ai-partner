package local.aipartner;

import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

final class CompanionPlaces {
    static JsonObject read(ServerPlayer player, String view, String name) {
        var c = CompanionManager.existing(player);
        var result = new JsonObject();
        switch (view) {
            case "discoveries" -> result.add("discoveries",c.guide.discoveries());
            case "chests" -> result.add("chests",c.chests.list(player.level()));
            case "lookup" -> result.add("chest",c.chests.lookup(player.level(),name));
            default -> throw new IllegalArgumentException("未知的地点查询。");
        }
        return result;
    }

    static String change(ServerPlayer player,String action,String name,String source,String discovery) {
        var c = CompanionManager.existing(player);
        return switch (action) {
            case "name" -> c.chests.label(player,name,source,false);
            case "clear" -> c.chests.label(player,"",source,true);
            case "forget" -> c.chests.forget(name);
            case "guide" -> {
                c.guide.start(player,name,discovery);
                yield "跟我来，你走慢了我会等你。";
            }
            default -> throw new IllegalArgumentException("未知的地点操作。");
        };
    }
    static int announce(ServerPlayer player,String action,String name) {
        try {
            String message = change(player,action,name,"current","");
            player.sendSystemMessage(Component.literal("Codex：" + message));
            return 1;
        } catch (IllegalArgumentException e) {
            player.sendSystemMessage(Component.literal("Codex：" + e.getMessage())); return 0;
        }
    }
    static void register(LiteralArgumentBuilder<CommandSourceStack> root) {
        root.then(Commands.literal("箱子命名").then(Commands.argument("name",StringArgumentType.greedyString())
            .executes(ctx -> announce(ctx.getSource().getPlayerOrException(),"name",StringArgumentType.getString(ctx,"name")))));
        root.then(Commands.literal("清除箱名").executes(ctx -> announce(ctx.getSource().getPlayerOrException(),"clear","")));
        root.then(Commands.literal("带路").executes(ctx -> announce(ctx.getSource().getPlayerOrException(),"guide",""))
            .then(Commands.argument("chest",StringArgumentType.greedyString())
                .executes(ctx -> announce(ctx.getSource().getPlayerOrException(),"guide",StringArgumentType.getString(ctx,"chest")))));
    }
}
