package local.utopia;

import carpet.fakes.ServerPlayerInterface;
import carpet.helpers.EntityPlayerActionPack;
import carpet.patches.EntityPlayerMPFake;
import carpet.patches.FakeClientConnection;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.util.*;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.*;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.*;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.vehicle.BoatEntity;
import net.minecraft.network.packet.s2c.play.EntityPassengersSetS2CPacket;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.NetworkSide;
import net.minecraft.screen.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.*;
import net.minecraft.util.math.*;
import net.minecraft.world.GameMode;
import net.minecraft.world.PersistentState;

public final class Partner implements ModInitializer {
    static Partner current;
    public static boolean isPartner(Entity e){return current!=null && e==current.bot;}
    public static boolean looksLikePartner(Entity e) {
        return e instanceof PlayerEntity player && (e.getWorld().isClient
            ? ("Codex_"+player.getUuidAsString().substring(0,8)).equals(player.getGameProfile().getName())
            : isPartner(e));
    }
    public static boolean held(Entity e) { return e.getVehicle() instanceof PlayerEntity && looksLikePartner(e); }
    MinecraftServer server;
    EntityPlayerMPFake bot;
    Identity identity;
    final Walking walking = new Walking();
    final Places places = new Places(this);
    final PlayerActions actions = new PlayerActions(this);
    final LegacyBridge bridge = new LegacyBridge(this);
    boolean following, sitting, manualSneak;
    Vec3d destination;
    int nextThreatScan;
    HostileEntity threat;
    boolean drawingBow;
    int priorCombatSlot=-1;
    void endCombat() {
        if(bot!=null){
            if(drawingBow)bot.clearActiveItem();
            if(priorCombatSlot>=0)bot.getInventory().selectedSlot=priorCombatSlot;
        }
        drawingBow=false;priorCombatSlot=-1;
    }
    boolean shoot(HostileEntity target) {
        if(!bot.canSee(target) || bot.squaredDistanceTo(target)<10)return false;
        var inv=bot.getInventory();
        for(int slot=0;slot<9;slot++){
            var bow=inv.getStack(slot);
            if(!(bow.getItem() instanceof net.minecraft.item.BowItem) || bot.getProjectileType(bow).isEmpty())continue;
            if(priorCombatSlot<0)priorCombatSlot=inv.selectedSlot;
            inv.selectedSlot=slot;
            double distance=bot.distanceTo(target);
            pack().stopMovement();pack().lookAt(target.getEyePos().add(target.getVelocity().multiply(distance/3)).add(0,distance*distance*.005,0));
            if(!drawingBow || !bot.isUsingItem()){
                drawingBow=bot.interactionManager.interactItem(bot,bot.getServerWorld(),bow,Hand.MAIN_HAND).isAccepted();
            }else if(bot.getItemUseTime()>=20){bot.stopUsingItem();drawingBow=false;}
            return true;
        }
        return false;
    }

    static final class Identity extends PersistentState {
        final UUID id;
        UUID leader;
        boolean guard = true, proactive = true, protectNamed = true;
        int radius=16;
        NbtCompound locations = new NbtCompound();
        Identity(UUID id) { this.id=id; }
        static Identity read(NbtCompound tag) {
            Identity data = new Identity(tag.getUuid("Id"));
            if (tag.containsUuid("Leader")) data.leader=tag.getUuid("Leader");
            if(tag.contains("Proactive")) data.proactive=tag.getBoolean("Proactive");
            if(tag.contains("ProtectNamed")) data.protectNamed=tag.getBoolean("ProtectNamed");
            data.guard = tag.getBoolean("Guard"); if(tag.contains("Radius"))data.radius=Math.max(4,Math.min(24,tag.getInt("Radius"))); data.locations=tag.getCompound("Places"); return data;
        }
        public NbtCompound writeNbt(NbtCompound tag) {
            tag.putUuid("Id",id); if (leader!=null) tag.putUuid("Leader",leader);
            tag.putBoolean("Proactive",proactive);tag.putBoolean("ProtectNamed",protectNamed);
            tag.putBoolean("Guard",guard);tag.putInt("Radius",radius); tag.put("Places",locations); return tag;
        }
        String name() { return "Codex_" + id.toString().substring(0,8); }
    }

    public void onInitialize() {
        current=this;
        PartnerBag.register();
        ServerLifecycleEvents.SERVER_STARTED.register(s -> {
            server=s; identity=s.getOverworld().getPersistentStateManager().get(Identity::read,"ai_partner_player");
            bridge.open(s);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> { bridge.close(); walking.reset(); places.reset(); actions.cancel(); bot=null; server=null; identity=null; });
        ServerPlayConnectionEvents.DISCONNECT.register((handler,s) -> {
            if (handler.player==bot) { walking.reset(); places.reset(); actions.cancel(); bot=null; following=false; }
            else if (identity!=null && handler.player.getUuid().equals(identity.leader)) stop();
        });
        ServerTickEvents.END_SERVER_TICK.register(s -> { if (server==s && bot!=null) tick(); });
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((victim,damage,amount) ->
            bot==null || victim!=bot && !(victim instanceof PlayerEntity && damage.getAttacker()==bot));
        UseEntityCallback.EVENT.register((player,world,hand,target,hit) -> {
            if (world.isClient && hand==Hand.MAIN_HAND && looksLikePartner(target) && !player.isSpectator()) return ActionResult.SUCCESS;
            if (target!=bot || !(player instanceof ServerPlayerEntity caller) || hand!=Hand.MAIN_HAND || caller.isSpectator()) return ActionResult.PASS;
            try { control(caller,caller.isSneaking() ? (bot.getVehicle()==caller?"drop":"carry") : "menu"); }
            catch (IllegalArgumentException ex) { caller.sendMessage(Text.literal(ex.getMessage())); }
            return ActionResult.SUCCESS;
        });
        ServerMessageEvents.CHAT_MESSAGE.register((msg,player,params) -> {
            if (server==null || player instanceof EntityPlayerMPFake) return;
            String content=msg.getContent().getString(), shortText=content.strip().replaceFirst("(?i)^@(伙伴|codex)\\s*[:：,，]?\\s*","").replaceFirst("[。！!]+$","");
            String local=switch(shortText) {
                case "跟我","跟着我","跟我走","follow me" -> "follow";
                case "潜行","蹲下" -> "sneak"; case "取消潜行" -> "unsneak"; case "站起来","下船" -> "stand";
                case "回来" -> "come"; case "停下","停止" -> "stay"; case "带我去" -> "guide";
                case "别攻击","别打了" -> "guard_off"; default -> "";
            };
            if (!local.isEmpty()) {
                try { control(player,local); }
                catch (IllegalArgumentException ex) { player.sendMessage(Text.literal(ex.getMessage())); local="handled"; }
            }
            bridge.record(player,content,local);
        });
        CommandRegistrationCallback.EVENT.register((dispatcher,access,env) -> {
            for (String alias:List.of("伙伴","partner")) {
                var root=CommandManager.literal(alias).executes(ctx -> {
                    ctx.getSource().sendFeedback(() -> Text.literal("/伙伴 follow 来和我同行；stay 停下；menu 打开共享背包。"),false);return 1;
                });
                for(String cmd:List.of("follow","跟我","come","stay","menu","carry","drop","sit","stand","wave","guard_on","guard_off","cancel","look","sit_at","sneak","unsneak","带路","清除箱名"))
                    root.then(CommandManager.literal(cmd).executes(ctx -> run(ctx.getSource().getPlayerOrThrow(),cmd,"")));
                for(String cmd:List.of("箱子命名","带路"))
                    root.then(CommandManager.literal(cmd).then(CommandManager.argument("name",StringArgumentType.greedyString())
                        .executes(ctx -> run(ctx.getSource().getPlayerOrThrow(),cmd,StringArgumentType.getString(ctx,"name")))));
                dispatcher.register(root);
            }
        });
    }
    int run(ServerPlayerEntity caller,String cmd,String name) {
        try {
            String feedback=switch(cmd) {
                case "箱子命名","清除箱名" -> places.name(caller,name,false);
                case "带路" -> places.start(caller,name,"");
                case "look" -> places.pin(caller);
                default -> control(caller,cmd.equals("跟我")?"follow":cmd);
            };
            caller.sendMessage(Text.literal("Codex："+feedback));return 1;
        } catch(IllegalArgumentException ex) { caller.sendMessage(Text.literal(ex.getMessage()));return 0; }
    }
    void requireBot() {
        if(bot==null || bot.isRemoved()) throw new IllegalArgumentException("先输入 /伙伴 follow 邀请伙伴加入。");
    }
    EntityPlayerActionPack pack() { return ((ServerPlayerInterface)bot).getActionPack(); }
    ServerPlayerEntity leader() { return identity==null||identity.leader==null ? null:server.getPlayerManager().getPlayer(identity.leader); }
    private void invite(ServerPlayerEntity caller) {
        if (bot!=null) return;
        if (identity==null) {
            identity=new Identity(UUID.randomUUID());
            server.getOverworld().getPersistentStateManager().set("ai_partner_player",identity);
            identity.markDirty();
        }
        if(server.getPlayerManager().getPlayer(identity.id)!=null || server.getPlayerManager().getPlayer(identity.name())!=null)
            throw new IllegalArgumentException("伙伴的游戏身份已在线。");
        var player=EntityPlayerMPFake.respawnFake(server,caller.getServerWorld(),new GameProfile(identity.id,identity.name()));
        server.getPlayerManager().onPlayerConnect(new FakeClientConnection(NetworkSide.SERVERBOUND),player);
        bot=player;
        manualSneak=false;sitting=false;
        bot.getDataTracker().set(local.utopia.mixin.PlayerModelPartsAccess.partnerModelParts(), (byte) 0x7f);
        bot.changeGameMode(GameMode.SURVIVAL); bot.setInvulnerable(true);
        recall(caller);
    }
    void lead(ServerPlayerEntity player) {
        identity.leader=player.getUuid(); identity.markDirty(); following=true;
    }
    String control(ServerPlayerEntity player,String action) {
        if(player instanceof EntityPlayerMPFake || player.isSpectator()) throw new IllegalArgumentException("请由正在游玩的玩家操作。");
        if(action.equals("follow")||action.equals("come")) invite(player);
        requireBot();
        switch(action) {
            case "follow","come" -> {
                if(held(bot) && bot.getVehicle()!=player) throw new IllegalArgumentException("请先让抱着我的玩家放下我。");
                stop(); dismount(); lead(player);
                if (action.equals("come") || bot.getWorld()!=player.getWorld() || bot.squaredDistanceTo(player)>32*32) recall(player);
                return "我跟着"+player.getGameProfile().getName()+"。";
            }
            case "stay","cancel" -> { stop(); return "停下了。"; }
            case "menu" -> { openBag(player);return "行囊已打开。"; }
            case "guard_on","guard_off" -> { identity.guard=action.equals("guard_on");identity.markDirty();threat=null;endCombat();return identity.guard?"开始护卫。":"停止护卫。"; }
            case "wave" -> { bot.swingHand(Hand.MAIN_HAND,true);return "你好。"; }
            case "carry" -> {
                if(bot.getWorld()!=player.getWorld() || bot.squaredDistanceTo(player)>16 || bot.hasVehicle() || player.hasVehicle() || player.hasPassengers()) throw new IllegalArgumentException("请靠近空闲的伙伴再抱起。");
                stop(); if(!bot.startRiding(player,true))throw new IllegalArgumentException("这个位置无法抱起伙伴。");
                player.updatePassengerPosition(bot);
                player.networkHandler.sendPacket(new EntityPassengersSetS2CPacket(player));
                return "抱起来了。";
            }
            case "drop" -> {
                if(bot.getVehicle()!=player) throw new IllegalArgumentException("当前没有抱着伙伴。");
                Vec3d landing=places.aimedFeet(player); dismount();teleport(player.getServerWorld(),landing);return "放下了。";
            }
            case "sit","sit_at" -> {
                if(held(bot)) throw new IllegalArgumentException("请先放下伙伴。");
                if(bot.getVehicle() instanceof BoatEntity) return "已经坐在船里了。";
                var boat=places.aimedBoat(player);
                if(action.equals("sit_at") || boat!=null) {
                    if(bot.getWorld()!=player.getWorld() || bot.squaredDistanceTo(player)>256)
                        throw new IllegalArgumentException("请让伙伴靠近座位。");
                }
                if(boat!=null) {
                    if (!visibleBoat(boat)) throw new IllegalArgumentException("伙伴与船之间有遮挡。");
                    stop();bot.setSneaking(false);
                    if(!bot.startRiding(boat)) throw new IllegalArgumentException("这艘船暂时无法乘坐。");
                    sitting=true; return "上船了。";
                }
                Vec3d feet=action.equals("sit_at")?places.aimedFeet(player):bot.getPos();
                stop();teleport(player.getServerWorld(),feet);sitting=true;pack().setSneaking(true);return "我在这里休息。";
            }
            case "stand" -> {
                if(held(bot)) throw new IllegalArgumentException("请用放下操作。");
                if(bot.getVehicle() instanceof BoatEntity) dismount();
                manualSneak=false;stop();return "站好了。";
            }
            case "sneak","unsneak" -> {
                if(bot.hasVehicle()||sitting) throw new IllegalArgumentException("站起后可以切换潜行。");
                manualSneak=action.equals("sneak");pack().setSneaking(manualSneak);
                return manualSneak?"已开启潜行。":"已恢复自动潜行。";
            }
            case "guide" -> { String reply=places.start(player,"","");player.sendMessage(Text.literal("Codex："+reply));return reply; }
            default -> throw new IllegalArgumentException("未知的伙伴操作。");
        }
    }
    private boolean visibleBoat(BoatEntity boat) {
        return bot.getWorld().raycast(new net.minecraft.world.RaycastContext(bot.getEyePos(), boat.getBoundingBox().getCenter(),
            net.minecraft.world.RaycastContext.ShapeType.COLLIDER, net.minecraft.world.RaycastContext.FluidHandling.NONE,bot)).getType()
            == net.minecraft.util.hit.HitResult.Type.MISS;
    }
    private void dismount() {
        Entity vehicle=bot.getVehicle();
        if(vehicle==null)return;
        bot.stopRiding();
        if(vehicle instanceof ServerPlayerEntity carrier)
            carrier.networkHandler.sendPacket(new EntityPassengersSetS2CPacket(carrier));
    }
    void setRadius(int radius) {
        identity.radius=radius;identity.markDirty();threat=null;nextThreatScan=0;
    }
    void guardOptions(boolean proactive,boolean protectNamed) {
        identity.proactive=proactive;identity.protectNamed=protectNamed;identity.markDirty();
        threat=null;nextThreatScan=0;endCombat();
    }
    void idleMovement() {
        pack().stopMovement();
        if(manualSneak&&!bot.hasVehicle())pack().setSneaking(true);
    }
    void stop() {
        endCombat();following=false; sitting=false; destination=null; threat=null; walking.reset(); places.cancel(); actions.cancel();
        if(bot!=null) {pack().stopAll();pack().setSneaking(false);bot.stopUsingItem();}
    }
    void teleport(ServerWorld w,Vec3d pos) {
        walking.reset(); pack().stopMovement();bot.teleport(w,pos.x,pos.y,pos.z,bot.getYaw(),bot.getPitch());bot.fallDistance=0;
    }
    void recall(ServerPlayerEntity p) {
        for(BlockPos at:BlockPos.iterateOutwards(p.getBlockPos(),3,2,3)){
            if(at.equals(p.getBlockPos()) || !p.getWorld().isChunkLoaded(at)) continue;
            Vec3d feet=Vec3d.ofBottomCenter(at);
            if(p.getWorld().getBlockState(at.down()).isSideSolidFullSquare(p.getWorld(),at.down(),Direction.UP)
               && p.getWorld().isSpaceEmpty(bot,bot.getBoundingBox().offset(feet.subtract(bot.getPos())))){
                teleport(p.getServerWorld(),feet);return;
            }
        }
        teleport(p.getServerWorld(),p.getPos());
    }
    private void tick() {
        if(bot.isRemoved()) {bot=null;return;}
        if(bot.hasVehicle())return;
        if(server.getPlayerManager().getPlayerList().stream().anyMatch(viewer ->
            viewer.currentScreenHandler instanceof PartnerBag bag && bag.views(bot))) {
            endCombat();idleMovement();return;
        }
        ServerPlayerEntity p=leader();
        if(following && p!=null && (p.getWorld()!=bot.getWorld() || p.squaredDistanceTo(bot)>32*32)) {recall(p);return;}
        if(identity.guard && p!=null && p.getWorld()==bot.getWorld() && p.isAlive() && !p.isSpectator() && !sitting) {
            if(server.getTicks()>=nextThreatScan) {
                nextThreatScan=server.getTicks()+8;
                threat=bot.getServerWorld().getEntitiesByClass(HostileEntity.class,p.getBoundingBox().expand(identity.radius),
                    e->e.isAlive() && (!identity.protectNamed || !e.hasCustomName()) && e.squaredDistanceTo(p)<=identity.radius*identity.radius
                        && (identity.proactive || e.getTarget()==p || e.getTarget()==bot || p.getAttacker()==e))
                    .stream().min(Comparator.comparingDouble(p::squaredDistanceTo)).orElse(null);
            }
            if(threat!=null && threat.isAlive() && threat.getWorld()==bot.getWorld() && threat.squaredDistanceTo(p)<=identity.radius*identity.radius) {
                if(actions.active())actions.cancel();
                if(shoot(threat))return;
                endCombat();
                if(bot.canSee(threat) && bot.squaredDistanceTo(threat)<10) {
                    pack().stopMovement();pack().lookAt(threat.getEyePos());if(bot.getAttackCooldownProgress(.5f)>=.9f){bot.attack(threat);bot.swingHand(Hand.MAIN_HAND,true);}return;
                }
                if(threat.squaredDistanceTo(p)<64 && bot.squaredDistanceTo(p)<100){walk(threat.getPos(),false);return;}
            }
        }
        endCombat();
        if(actions.tick() || places.tick(p)) return;
        if(sitting) { pack().setSneaking(true);return; }
        if(destination!=null) {if(bot.squaredDistanceTo(destination)<2){destination=null;idleMovement();}else walk(destination,false);return;}
        if(!following||p==null||!p.isAlive()) {idleMovement();return;}
        if(bot.squaredDistanceTo(p)<6.25){idleMovement();walking.reset();}else walk(p.getPos(),true);
        places.scan(p);
    }
    void walk(Vec3d goal,boolean recover) {
        if(!walking.step(this,goal) && recover && leader()!=null) recall(leader());
    }
    private void openBag(ServerPlayerEntity caller) {
        actions.cancel();
        caller.openHandledScreen(new SimpleNamedScreenHandlerFactory(
            (id,inventory,viewer)->new PartnerBag(id,inventory,this),Text.literal("伙伴行囊")));
    }
}
