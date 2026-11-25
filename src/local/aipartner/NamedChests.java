package local.aipartner;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import local.aipartner.mixin.ChestNameAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/** The actual chest owns its title. The companion's saved address book only records where to find it. */
public final class NamedChests {
    private record Address(String dimension, BlockPos first, BlockPos second) {
        List<BlockPos> halves() { return first.equals(second) ? List.of(first) : List.of(first, second); }
        boolean overlaps(Address other) {
            return dimension.equals(other.dimension) && halves().stream().anyMatch(other.halves()::contains);
        }
    }
    private final Map<String, Address> addresses = new LinkedHashMap<>();

    private static Address address(ServerLevel level, BlockPos pos) {
        var state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof ChestBlock) || !(level.getBlockEntity(pos) instanceof ChestBlockEntity))
            throw new IllegalArgumentException("请对准普通箱子或陷阱箱。");
        BlockPos other = pos;
        if (state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            other = pos.relative(ChestBlock.getConnectedDirection(state));
            if (!level.hasChunkAt(other) || !(level.getBlockEntity(other) instanceof ChestBlockEntity)
                    || !level.getBlockState(other).is(state.getBlock())
                    || level.getBlockState(other).getValue(ChestBlock.TYPE) == ChestType.SINGLE
                    || !other.relative(ChestBlock.getConnectedDirection(level.getBlockState(other))).equals(pos))
                throw new IllegalArgumentException("大箱子的另一半还未就绪。");
        }
        return new Address(level.dimension().identifier().toString(), pos, other);
    }

    private static BlockPos target(ServerPlayer player, String source) {
        JsonObject hit = switch(source) {
            case "current" -> FocusContext.current(player);
            case "pinned" -> FocusContext.state(player).getAsJsonObject("pinned");
            default -> throw new IllegalArgumentException("请选择当前准星或 H 标记。");
        };
        if (hit == null || !"block".equals(hit.get("kind").getAsString())
                || !player.level().dimension().identifier().toString().equals(hit.get("dimension").getAsString()))
            throw new IllegalArgumentException("没有当前维度的箱子目标，请对准箱子或按 H 标记。");
        var pos = new BlockPos(hit.get("x").getAsInt(), hit.get("y").getAsInt(), hit.get("z").getAsInt());
        if (!player.level().hasChunkAt(pos) || !player.mayInteract(player.level(),pos) || player.isSpectator()
                || !player.isWithinBlockInteractionRange(pos, 2)
                || !net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(player.level().getBlockState(pos).getBlock()).toString().equals(hit.get("id").getAsString()))
            throw new IllegalArgumentException("请靠近原先标记的箱子并重新确认目标。");
        return pos;
    }

    private static String clean(String input) {
        String name = input.strip();
        if (name.isEmpty() || name.codePointCount(0,name.length()) > 32 || name.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("箱名需要 1 至 32 个可显示字符。");
        return name;
    }

    public String label(ServerPlayer player, String input, String source, boolean clear) {
        ServerLevel level = player.level();
        Address chosen = address(level, target(player,source));
        if (!chosen.halves().stream().allMatch(pos -> player.mayInteract(level,pos)))
            throw new IllegalArgumentException("无法修改这个箱子。");
        String name = clear ? "" : clean(input);
        Address previous = addresses.get(name);
        if (!clear && previous != null && !previous.overlaps(chosen))
            throw new IllegalArgumentException("已有另一个箱子叫这个名字。可先改名，或忘记已拆除的旧箱。");
        boolean replacing = addresses.values().stream().anyMatch(chosen::overlaps);
        if (!clear && addresses.size() >= 128 && !replacing) throw new IllegalArgumentException("箱名簿已满（128 个）。");
        Component title = clear ? null : Component.literal(name);
        for (BlockPos half : chosen.halves()) {
            var chest = (ChestBlockEntity)level.getBlockEntity(half);
            ((ChestNameAccess)chest).partnerSetChestName(title);
            chest.setChanged();
            var state = level.getBlockState(half);
            level.sendBlockUpdated(half,state,state,3);
        }
        addresses.entrySet().removeIf(entry -> chosen.overlaps(entry.getValue()));
        if (!clear) addresses.put(name,chosen);
        return clear ? "已清除箱名。" : "记住了，这个箱子叫「" + name + "」。";
    }

    public String forget(String input) {
        if (addresses.remove(clean(input)) == null) throw new IllegalArgumentException("没有记过这个箱名。");
        return "已从箱名簿移除这个地址。";
    }

    private static JsonObject entry(ServerLevel level, String name, Address address) {
        boolean sameDimension = address.dimension.equals(level.dimension().identifier().toString());
        String status = sameDimension ? "missing" : "other_dimension";
        BlockPos pos = address.first;
        if (sameDimension) for (BlockPos half : address.halves()) {
            if (!level.hasChunkAt(half)) { status = "unloaded"; continue; }
            if (level.getBlockEntity(half) instanceof ChestBlockEntity chest
                    && chest.getCustomName() != null && name.equals(chest.getCustomName().getString())) {
                pos = half; status = "present"; break;
            }
        }
        JsonObject result = new JsonObject();
        result.addProperty("name",name); result.addProperty("dimension",address.dimension); result.addProperty("status",status);
        result.addProperty("x",pos.getX()); result.addProperty("y",pos.getY()); result.addProperty("z",pos.getZ());
        return result;
    }

    public JsonObject lookup(ServerLevel level, String input) {
        String name = clean(input);
        Address address = addresses.get(name);
        if (address == null) throw new IllegalArgumentException("没记过名叫「" + name + "」的箱子。");
        return entry(level,name,address);
    }
    public JsonArray list(ServerLevel level) {
        JsonArray result = new JsonArray();
        addresses.forEach((name, address) -> result.add(entry(level,name,address)));
        return result;
    }
    public void save(ValueOutput output) {
        var list = output.childrenList("NamedChests");
        addresses.forEach((name,address) -> {
            var row = list.addChild(); row.putString("Name",name); row.putString("Dimension",address.dimension);
            row.putLong("First",address.first.asLong()); row.putLong("Second",address.second.asLong());
        });
    }
    public void load(ValueInput input) {
        addresses.clear();
        for (var row : input.childrenListOrEmpty("NamedChests")) {
            String name = row.getStringOr("Name",""), dimension = row.getStringOr("Dimension","");
            if (name.isBlank() || dimension.isBlank()) continue;
            long first = row.getLongOr("First",0);
            addresses.put(name,new Address(dimension,BlockPos.of(first),BlockPos.of(row.getLongOr("Second",first))));
            if (addresses.size() >= 128) break;
        }
    }
}
