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
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.entity.*;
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
    static final Identifier IDENTITY_PACKET=new Identifier("ai_partner_bridge","partner_id");
    static volatile UUID clientPartner;
    public static boolean isPartner(Entity e){return current!=null && e==current.bot;}
    public static void changedBlock(ServerWorld world,BlockPos pos){
        if(current!=null)current.actions.invalidate(world,pos);
    }
    public static boolean looksLikePartner(Entity e) {
        return e instanceof PlayerEntity player && (e.getWorld().isClient
            ? player.getUuid().equals(clientPartner)
            : isPartner(e));
    }
    public static boolean held(Entity e) { return e.getVehicle() instanceof PlayerEntity && looksLikePartner(e); }
    public static boolean drawsAggro(PlayerEntity player){
        return isPartner(player) && current.identity!=null && current.identity.guard && current.identity.attract
            && !current.sitting && !player.hasVehicle() && player.isPartOfGame() && !player.isCreative();
    }
    private void sendIdentity(ServerPlayerEntity viewer){
        if(identity==null || viewer instanceof EntityPlayerMPFake)return;
        var buf=PacketByteBufs.create();
        buf.writeUuid(identity.id);
        ServerPlayNetworking.send(viewer,IDENTITY_PACKET,buf);
    }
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
    LivingEntity threat;
    int targetLockedUntil;
    enum Activity { IDLE, MENU, RIDING, REST, TASK, GUIDE, MOVE, FOLLOW, COMBAT }
    Activity activity=Activity.IDLE;
    String movementReason="";
    boolean catchingUp;
    int nextRecovery;
    final Map<UUID,Integer> unreachable=new HashMap<>();
    void enter(Activity next) {
        if(activity==next)return;
        endCombat();walking.reset();
        if(bot!=null)idleMovement();
        activity=next;
    }
    boolean bagOpen() {
        return server!=null && server.getPlayerManager().getPlayerList().stream().anyMatch(viewer ->
            viewer.currentScreenHandler instanceof PartnerBag bag && bag.views(bot));
    }
    void requireAvailable() {
        requireBot();
        if(bagOpen())throw new IllegalArgumentException("请先关闭伙伴行囊，再安排任务。");
    }
    void resetSession() {
        stop();places.reset();walking.dispose();
        bot=null;identity=null;server=null;manualSneak=false;
        nextThreatScan=nextRecovery=0;unreachable.clear();walking.pace="auto";
    }
    boolean drawingBow;
    int priorCombatSlot=-1;
    boolean canShoot(GuardTargets.Hit hit) {
        if (!hit.visible() || hit.inReach() || !hit.acceptsArrows()) return false;
        for(int i=0;i<9;i++) {
            var stack=bot.getInventory().getStack(i);
            if(stack.getItem() instanceof net.minecraft.item.BowItem && !bot.getProjectileType(stack).isEmpty())return true;
        }
        return false;
    }
    void endCombat() {
        if(bot!=null){
            if(drawingBow)bot.clearActiveItem();
            if(priorCombatSlot>=0)bot.getInventory().selectedSlot=priorCombatSlot;
        }
        drawingBow=false;priorCombatSlot=-1;
    }
    boolean shoot(LivingEntity target, GuardTargets.Hit hit) {
        if (!hit.visible() || hit.inReach() || !hit.acceptsArrows()) return false;
        var inv=bot.getInventory();
        for(int slot=0;slot<9;slot++){
            var bow=inv.getStack(slot);
            if(!(bow.getItem() instanceof net.minecraft.item.BowItem) || bot.getProjectileType(bow).isEmpty())continue;
            if(priorCombatSlot<0)priorCombatSlot=inv.selectedSlot;
            inv.selectedSlot=slot;
            double distance = bot.getEyePos().distanceTo(hit.aim());
            pack().stopMovement();pack().lookAt(hit.aim().add(target.getVelocity().multiply(distance/3)).add(0,distance*distance*.005,0));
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
        boolean guard = true, proactive = true, protectNamed = true, attract = true;
        int radius=16;
        NbtCompound locations = new NbtCompound();
        Identity(UUID id) { this.id=id; }
        static Identity read(NbtCompound tag) {
            Identity data = new Identity(tag.getUuid("Id"));
            if (tag.containsUuid("Leader")) data.leader=tag.getUuid("Leader");
            if(tag.contains("Proactive")) data.proactive=tag.getBoolean("Proactive");
            if(tag.contains("ProtectNamed")) data.protectNamed=tag.getBoolean("ProtectNamed");
            if(tag.contains("Attract")) data.attract=tag.getBoolean("Attract");
            data.guard = tag.getBoolean("Guard"); if(tag.contains("Radius"))data.radius=Math.max(4,Math.min(24,tag.getInt("Radius"))); data.locations=tag.getCompound("Places"); return data;
        }
        public NbtCompound writeNbt(NbtCompound tag) {
            tag.putUuid("Id",id); if (leader!=null) tag.putUuid("Leader",leader);
            tag.putBoolean("Proactive",proactive);tag.putBoolean("ProtectNamed",protectNamed);
            tag.putBoolean("Attract",attract);
            tag.putBoolean("Guard",guard);tag.putInt("Radius",radius); tag.put("Places",locations); return tag;
        }
        String name() { return "Codex"; }
    }

    public void onInitialize() {
        current=this;
        PartnerBag.register();
        ServerLifecycleEvents.SERVER_STARTED.register(s -> {
            server=s; identity=s.getOverworld().getPersistentStateManager().get(Identity::read,"ai_partner_player");
            bridge.open(s);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> { bridge.close(); resetSession(); });
        ServerPlayConnectionEvents.JOIN.register((handler,sender,s)->sendIdentity(handler.player));
        ServerPlayConnectionEvents.DISCONNECT.register((handler,s) -> {
            if (handler.player==bot) { stop(); places.reset(); walking.dispose(); bot=null; unreachable.clear(); }
            else if (identity!=null && handler.player.getUuid().equals(identity.leader)) stop();
        });
        ServerTickEvents.END_SERVER_TICK.register(s -> { if (server==s && bot!=null) tick(); });
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((victim,damage,amount) ->
            bot==null || victim!=bot && !(victim instanceof PlayerEntity && damage.getAttacker()==bot));
        UseEntityCallback.EVENT.register((player,world,hand,target,hit) -> {
            if (world.isClient && hand==Hand.MAIN_HAND && looksLikePartner(target) && !player.isSpectator()) return ActionResult.SUCCESS;
            if (target!=bot || !(player instanceof ServerPlayerEntity caller) || hand!=Hand.MAIN_HAND || caller.isSpectator()) return ActionResult.PASS;
            try { bridge.localControl(caller); control(caller,caller.isSneaking() ? (bot.getVehicle()==caller?"drop":"carry") : "menu"); }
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
            if(!cmd.equals("look"))bridge.localControl(caller);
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
    BagStorage extra() { return ((BagStorage.Holder)bot).partnerStorage(); }
    net.minecraft.inventory.Inventory storage(int slot) { return slot < BagStorage.FIRST ? bot.getInventory() : extra(); }
    net.minecraft.item.ItemStack stack(int slot) { return storage(slot).getStack(slot < BagStorage.FIRST ? slot : slot-BagStorage.FIRST); }
    void put(int slot, net.minecraft.item.ItemStack item) { storage(slot).setStack(slot < BagStorage.FIRST ? slot : slot-BagStorage.FIRST,item); }
    // Ordinary storage only. Equipment slots keep the pack's own predicates and callbacks.
    void store(net.minecraft.item.ItemStack item,int preferredPage) {
        int first=Math.max(0,Math.min(2,preferredPage))*36;
        for(int pass=0;pass<2&&!item.isEmpty();pass++)for(int offset=0;offset<108&&!item.isEmpty();offset++) {
            int logical=(first+offset)%108,slot=logical<36?logical:logical+5;
            var present=stack(slot);
            if(pass==0 && !present.isEmpty() && net.minecraft.item.ItemStack.canCombine(present,item)) {
                int moved=Math.min(item.getCount(),present.getMaxCount()-present.getCount());
                if(moved>0){present.increment(moved);item.decrement(moved);storage(slot).markDirty();}
            }else if(pass==1 && present.isEmpty())put(slot,item.split(Math.min(item.getCount(),item.getMaxCount())));
        }
    }
    ServerPlayerEntity leader() { return server==null||identity==null||identity.leader==null ? null:server.getPlayerManager().getPlayer(identity.leader); }
    private void invite(ServerPlayerEntity caller) {
        if (bot!=null) return;
        if (identity==null) {
            identity=new Identity(UUID.randomUUID());
            server.getOverworld().getPersistentStateManager().set("ai_partner_player",identity);
            identity.markDirty();
        }
        if(server.getPlayerManager().getPlayer(identity.id)!=null || server.getPlayerManager().getPlayer(identity.name())!=null)
            throw new IllegalArgumentException("伙伴的身份或玩家名 Codex 已在线。");
        server.getPlayerManager().getPlayerList().forEach(this::sendIdentity);
        var player=EntityPlayerMPFake.respawnFake(server,caller.getServerWorld(),new GameProfile(identity.id,identity.name()));
        server.getPlayerManager().onPlayerConnect(new FakeClientConnection(NetworkSide.SERVERBOUND),player);
        bot=player;
        manualSneak=false;sitting=false;nextRecovery=0;unreachable.clear();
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
                if (action.equals("come") || bot.getWorld()!=player.getWorld() || bot.squaredDistanceTo(player)>32*32) {nextRecovery=0;recall(player);}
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
        if((manualSneak||sitting)&&!bot.hasVehicle())pack().setSneaking(true);
    }
    void stop() {
        endCombat();following=false; sitting=false; destination=null; threat=null; walking.reset(); places.cancel(); actions.cancel();
        activity=Activity.IDLE;catchingUp=false;movementReason="";
        if(bot!=null) {pack().stopAll();pack().setSneaking(false);bot.stopUsingItem();}
    }
    void teleport(ServerWorld w,Vec3d pos) {
        endCombat();walking.reset(); pack().stopMovement();bot.teleport(w,pos.x,pos.y,pos.z,bot.getYaw(),bot.getPitch());bot.setVelocity(Vec3d.ZERO);bot.fallDistance=0;
    }
    void recall(ServerPlayerEntity p) {
        if(server.getTicks()<nextRecovery)return;
        nextRecovery=server.getTicks()+100;
        for(BlockPos at:BlockPos.iterateOutwards(p.getBlockPos(),3,2,3)){
            if(at.equals(p.getBlockPos()) || !p.getWorld().isChunkLoaded(at)) continue;
            Vec3d feet=Vec3d.ofBottomCenter(at);
            if(p.getWorld().getBlockState(at.down()).isSideSolidFullSquare(p.getWorld(),at.down(),Direction.UP)
               && !TerrainRoute.danger(p.getServerWorld(),at.down()) && !TerrainRoute.danger(p.getServerWorld(),at)
               && p.getWorld().getFluidState(at).isEmpty() && p.getWorld().getFluidState(at.up()).isEmpty()
               && p.getWorld().isSpaceEmpty(bot,EntityType.PLAYER.getDimensions().getBoxAt(feet))){
                teleport(p.getServerWorld(),feet);movementReason="已脱困并回到玩家附近。";return;
            }
        }
        idleMovement();movementReason="附近没有安全落脚点，稍后重试。";
    }
    private void tick() {
        if(bot.isRemoved()) {stop();bot=null;return;}
        if(bagOpen()) {
            enter(Activity.MENU);idleMovement();
            if(drawsAggro(bot))guardTick(leader(),true);
            return;
        }
        if(bot.hasVehicle()) {
            if(actions.stationaryFishing()) {enter(Activity.TASK);actions.tick();}
            else {enter(Activity.RIDING);idleMovement();}
            return;
        }
        ServerPlayerEntity p=leader();
        if(sitting && !actions.active()) {enter(Activity.REST);idleMovement();return;}
        // Guard pauses work, restores its borrowed tool, then resumes it when danger clears.
        if(!sitting && actions.canPauseForGuard() && guardTick(p,false))return;
        endCombat();
        if(actions.active()) {enter(Activity.TASK);actions.tick();return;}
        if(places.active()) {enter(Activity.GUIDE);places.tick(p);return;}
        if(sitting) {enter(Activity.REST);idleMovement();return;}
        if(destination!=null) {
            enter(Activity.MOVE);
            if(bot.squaredDistanceTo(destination)<2){destination=null;idleMovement();movementReason="已到达。";}
            else if(!walking.step(this,destination)){destination=null;idleMovement();movementReason="目的地无法到达，已停止移动。";}
            return;
        }
        if(p==null || !p.isAlive() || p.isSpectator()) {enter(Activity.IDLE);idleMovement();return;}
        if(following && (p.getWorld()!=bot.getWorld() || p.squaredDistanceTo(bot)>32*32)) {enter(Activity.FOLLOW);recall(p);return;}
        if(p.getWorld()!=bot.getWorld()) {enter(Activity.IDLE);idleMovement();return;}
        places.scan(p);
        double leaderDistance=bot.squaredDistanceTo(p);
        if(!following)catchingUp=false;
        else if(leaderDistance>144)catchingUp=true;
        else if(leaderDistance<16)catchingUp=false;
        if(catchingUp) {enter(Activity.FOLLOW);walk(p.getPos(),true);return;}
        if(following && leaderDistance>=6.25) {enter(Activity.FOLLOW);walk(p.getPos(),true);}
        else {enter(Activity.IDLE);idleMovement();walking.reset();}
    }
    private boolean validThreat(LivingEntity e,ServerPlayerEntity player) {
        if (e == null || e.isRemoved() || !e.isAlive() || e.getWorld() != bot.getWorld()
                || e.squaredDistanceTo(player) > identity.radius * identity.radius
                || (identity.protectNamed && e.hasCustomName()) || unreachable.containsKey(e.getUuid())
                || GuardTargets.friendly(e, player, bot)) return false;
        boolean hostile = identity.proactive && GuardTargets.monster(e);
        if (!hostile && !GuardTargets.threatens(e, player) && !GuardTargets.threatens(e, bot)) return false;
        if (following) return true;
        var hit = GuardTargets.hit(bot, e);
        return hit.melee() || canShoot(hit);
    }
    private int urgency(LivingEntity e,ServerPlayerEntity player) {
        if(GuardTargets.threatens(e,player))return e.squaredDistanceTo(player)<16?3:2;
        return e.squaredDistanceTo(player)<16?2:GuardTargets.threatens(e,bot)?1:0;
    }
    private double threatScore(LivingEntity e,ServerPlayerEntity player) {
        return e.distanceTo(player)+.35*bot.distanceTo(e)+(bot.canSee(e)?0:4);
    }
    private boolean guardTick(ServerPlayerEntity player,boolean menu) {
        if(!identity.guard || player==null || !player.isAlive() || player.isSpectator() || player.getWorld()!=bot.getWorld())return false;
        int now=server.getTicks();
        if(now>=nextThreatScan || !menu && threat!=null && !validThreat(threat,player)) {
            nextThreatScan=now+8;unreachable.values().removeIf(expiry->expiry<=now);
            var nearby=bot.getServerWorld().getEntitiesByClass(LivingEntity.class,player.getBoundingBox().expand(identity.radius),
                e->e.isAlive() && !(e instanceof PlayerEntity) && e.squaredDistanceTo(player)<=identity.radius*identity.radius);
            // Score once, before redirecting targets. Menus never move the bot or swap items.
            LivingEntity candidate=null;
            int priority=-1;
            double best=Double.POSITIVE_INFINITY;
            if(!menu)for(var e:nearby){
                if(!validThreat(e,player))continue;
                int rank=urgency(e,player);
                if(rank<priority)continue;
                double score=threatScore(e,player);
                if(rank>priority || score<best){candidate=e;priority=rank;best=score;}
            }
            boolean replace=!validThreat(threat,player);
            if(!replace && candidate!=null && candidate!=threat) {
                boolean emergency=priority>urgency(threat,player) && candidate.squaredDistanceTo(player)<16;
                boolean significantlyBetter=now>=targetLockedUntil && bot.squaredDistanceTo(threat)>10
                    && best<threatScore(threat,player)*.55;
                replace=emergency||significantlyBetter;
            }
            if(replace && candidate!=threat){endCombat();walking.reset();threat=candidate;targetLockedUntil=now+40;}
            if(drawsAggro(bot) && bot.squaredDistanceTo(player)<=identity.radius*identity.radius){
                for(var e:nearby)GuardTargets.intercept(e,player,bot,identity.protectNamed);
            }
        }
        if(menu || !validThreat(threat,player))return false;
        actions.pauseForGuard();enter(Activity.COMBAT);
        // Catch up directly to the fight. Do not alternate between the player's feet and the target.
        if(following && bot.squaredDistanceTo(player)>32*32){recall(player);return true;}
        var hit = GuardTargets.hit(bot, threat);
        if(shoot(threat, hit))return true;
        endCombat();
        if(hit.melee()) {
            idleMovement();walking.reset();pack().lookAt(hit.aim());
            if(bot.getAttackCooldownProgress(.5f)>=.9f){bot.attack(hit.entity());bot.swingHand(Hand.MAIN_HAND,true);}
            return true;
        }
        if(!following)return false;
        if(!walking.step(this,hit.entity().getPos())){
            unreachable.put(threat.getUuid(),now+100);threat=null;nextThreatScan=0;
            movementReason="暂时跳过无法接近的敌人。";
            if(bot.squaredDistanceTo(player)>16)recall(player);
        }
        return true;
    }
    void walk(Vec3d goal,boolean recover) {
        if(!walking.step(this,goal) && recover && leader()!=null) recall(leader());
    }
    private void openBag(ServerPlayerEntity caller) {
        endCombat();actions.pauseForBag();enter(Activity.MENU);idleMovement();
        PartnerBag.open(caller,this,0);
    }
}
