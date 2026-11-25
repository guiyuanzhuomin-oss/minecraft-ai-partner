package local.aipartner;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/** Movement watchdog, independent of whether path creation claims success. */
public final class CompanionRecovery {
    private final CompanionEntity c;
    private Vec3 previous;
    private double bestDistance=Double.MAX_VALUE;
    private int stalled,cooldown,recoveries;
    private String reason="";
    public CompanionRecovery(CompanionEntity c) { this.c=c; }
    public int count() { return recoveries; }
    public String reason() { return reason; }
    private void reset() { previous=c.position();stalled=0;bestDistance=Double.MAX_VALUE; }
    public void tick(ServerPlayer owner) {
        if(cooldown>0)cooldown--;
        if(c.tickCount%10!=0)return;
        if(owner==null||owner.level()!=c.level()||!owner.isAlive()||c.isCarried()||c.isPassenger()
            ||c.isResting()||c.travel.isJumping()||owner.containerMenu instanceof CompanionMenu) {reset();return;}
        boolean obstructed=!c.level().noBlockCollision(c,c.getBoundingBox().deflate(.01));
        boolean idle=!c.guide.active()&&!c.work.isActive()&&!c.fishing.isActive()&&!c.interaction.isActive()&&c.getTarget()==null;
        boolean follow=idle&&c.mode()==CompanionEntity.FOLLOW
            &&(c.distanceToSqr(owner)>6.25||Math.abs(c.getY()-owner.getY())>1.5);
        boolean moving=obstructed||follow||idle&&c.mode()==CompanionEntity.MOVE||!c.getNavigation().isDone()
            ||c.work.needsMovement()||c.interaction.needsMovement()||c.combat.needsMovement();
        if(!moving||cooldown>0) {reset();return;}
        Vec3 goal=c.getTarget()!=null?c.getTarget().position():owner.position();
        double distance=c.position().distanceToSqr(goal);
        boolean walking=previous!=null&&Math.pow(c.getX()-previous.x,2)+Math.pow(c.getZ()-previous.z,2)>.04;
        boolean progressing=distance<bestDistance-.1;
        if(previous==null||walking||progressing)stalled=0;else stalled+=10;
        previous=c.position();bestDistance=Math.min(bestDistance,distance);
        if(stalled<40)return;
        reason=obstructed?"身体被方块卡住":"持续尝试移动却没有进展";
        c.cancelActivities("伙伴受困，已自动传送回主人身旁");
        // A failed move order must not send the companion straight back into the trap.
        if(c.mode()==CompanionEntity.MOVE)c.setMode(CompanionEntity.FOLLOW);
        c.combat.stop();CompanionManager.recall(owner,c);
        recoveries++;cooldown=100;reset();
    }
}
