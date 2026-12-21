package local.partnerlights;

import local.utopia.Partner;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.*;
import net.minecraft.util.math.*;

public final class PartnerLights implements ClientModInitializer {
    private record Source(BlockPos pos,int level) {}
    // Chunk meshing threads only read this immutable snapshot.
    private static volatile Source active;
    private ClientWorld trackedWorld;
    private int ticks;

    @Override public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(this::update);
    }

    private static int luminance(ItemStack item) {
        if(item.getItem() instanceof BlockItem block)return block.getBlock().getDefaultState().getLuminance();
        if(item.isOf(Items.LAVA_BUCKET))return 15;
        return 0;
    }

    private void update(MinecraftClient client) {
        if(trackedWorld!=client.world){active=null;trackedWorld=client.world;ticks=0;}
        if(trackedWorld==null || ticks++%3!=0)return;
        Source next=null;
        for(var entity:trackedWorld.getPlayers()){
            if(!Partner.looksLikePartner(entity) || entity.isSpectator())continue;
            int level=Math.max(luminance(entity.getMainHandStack()),luminance(entity.getOffHandStack()));
            if(level>0)next=new Source(BlockPos.ofFloored(entity.getEyePos()),Math.min(15,level));
            break;
        }
        Source old=active;
        if(java.util.Objects.equals(old,next))return;
        active=next;
        if (old != null) invalidate(client, old, null);
        if (next != null) invalidate(client, next, old);
    }

    // The mesh queries this for many vertices. Only squared distances below 15² can be lit.
    private static final int[] FALL_OFF = new int[15 * 15];
    static {
        for (int i = 0; i < FALL_OFF.length; i++) FALL_OFF[i] = (int)Math.sqrt(i);
    }

    private static void invalidate(MinecraftClient client, Source source, Source already) {
        BlockPos pos = source.pos();
        int radius = source.level() + 1; // Adjacent mesh vertices can sample across a section boundary.
        for (int x = (pos.getX() - radius) >> 4; x <= (pos.getX() + radius) >> 4; x++) {
            for (int y = (pos.getY() - radius) >> 4; y <= (pos.getY() + radius) >> 4; y++) {
                for (int z = (pos.getZ() - radius) >> 4; z <= (pos.getZ() + radius) >> 4; z++) {
                    if (affects(source, x, y, z) && (already == null || !affects(already, x, y, z))) {
                        client.worldRenderer.scheduleBlockRender(x, y, z);
                    }
                }
            }
        }
    }

    private static boolean affects(Source source, int x, int y, int z) {
        BlockPos pos = source.pos();
        int dx = sectionGap(pos.getX(), x), dy = sectionGap(pos.getY(), y), dz = sectionGap(pos.getZ(), z);
        return dx * dx + dy * dy + dz * dz < source.level() * source.level();
    }

    private static int sectionGap(int coordinate, int section) {
        int start = section << 4;
        return Math.max(0, Math.max(start - 1 - coordinate, coordinate - (start + 16)));
    }

    public static int sample(BlockPos p) {
        var source=active;
        if(source==null)return 0;
        int dx=p.getX()-source.pos().getX(),dy=p.getY()-source.pos().getY(),dz=p.getZ()-source.pos().getZ();
        int level = source.level();
        if (Math.abs(dx) >= level || Math.abs(dy) >= level || Math.abs(dz) >= level) return 0;
        int squared=dx*dx+dy*dy+dz*dz;
        return squared >= level * level ? 0 : level - FALL_OFF[squared];
    }
}
