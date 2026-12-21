package local.utopia;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.anti_ad.mc.ipn.api.*;

@IPNGuiHints({@IPNGuiHint(button=IPNButton.SORT,hide=true),@IPNGuiHint(button=IPNButton.SORT_COLUMNS,hide=true),
    @IPNGuiHint(button=IPNButton.SORT_ROWS,hide=true),@IPNGuiHint(button=IPNButton.MOVE_TO_CONTAINER,hide=true),
    @IPNGuiHint(button=IPNButton.MOVE_TO_PLAYER,hide=true),@IPNGuiHint(button=IPNButton.CONTINUOUS_CRAFTING,hide=true),
    @IPNGuiHint(button=IPNButton.PROFILE_SELECTOR,hide=true)})
public final class PartnerBagScreen extends HandledScreen<PartnerBag> {
    private static final Identifier HUD = new Identifier("textures/gui/icons.png");
    private static final Identifier[] GEAR_ICONS = {
        PlayerScreenHandler.EMPTY_HELMET_SLOT_TEXTURE, PlayerScreenHandler.EMPTY_CHESTPLATE_SLOT_TEXTURE,
        PlayerScreenHandler.EMPTY_LEGGINGS_SLOT_TEXTURE, PlayerScreenHandler.EMPTY_BOOTS_SLOT_TEXTURE,
        PlayerScreenHandler.EMPTY_OFFHAND_ARMOR_SLOT
    };
    private static final int INK=0xff404040;
    private final BagButton[] controls=new BagButton[12];
    private static boolean previewing;
    public static boolean previewing(){return previewing;}
    private final boolean hasIpn=net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("inventoryprofilesnext");
    private String capacity="", accessories="";
    private Identifier[] accessoryIcons;
    private Double oldScale;
    private boolean restoring;
    private static final String[] GEAR={"头盔","胸甲","护腿","靴子","副手"};
    public PartnerBagScreen(PartnerBag menu,PlayerInventory inventory,Text title){
        super(menu,inventory,title);backgroundWidth=PartnerBag.WIDTH;backgroundHeight=menu.height();
    }
    @Override protected void init(){
        if(restoring)return;
        // Fit the whole inventory on small windows; restore the user's scale when closing.
        if(width<backgroundWidth+8 || height<backgroundHeight+8){
            int fit=Math.max(1,Math.min(client.getWindow().getFramebufferWidth()/(backgroundWidth+8),client.getWindow().getFramebufferHeight()/(backgroundHeight+8)));
            if(client.getWindow().getScaleFactor()>fit){
                if(oldScale==null)oldScale=client.getWindow().getScaleFactor();
                // Do not recurse through onResolutionChanged: UI mods can override the option.
                client.getWindow().setScaleFactor(fit);
                width=client.getWindow().getScaledWidth();height=client.getWindow().getScaledHeight();
            }
        }
        super.init();
        var icons=PackEquipment.playerIcons(client.player);
        accessoryIcons=handler.layout.labels().stream()
            .map(label->icons.get(PackEquipment.typeKey(label.address()))).toArray(Identifier[]::new);
        // Keep server button IDs stable. Group guard settings above direct actions.
        int[] guard={0,1,11,8,9};
        for(int row=0;row<guard.length;row++){
            int id=guard[row];
            controls[id]=button(id,320,130+row*22,146,20,"");
        }
        controls[11].setTooltip(Tooltip.of(Text.literal("护卫时吸引附近盯上你的生物，整理行囊时也生效")));
        for(int i=0;i<6;i++)controls[2+i]=button(2+i,320+i%2*74,270+i/2*22,72,20,"");
        controls[10]=button(10,320,336,146,20,"");
        for(int i=0;i<9;i++){
            var key=button(20+i,128+18*i,258,16,12,Integer.toString(i+1));
            key.setTooltip(Tooltip.of(Text.literal("切换到伙伴的第 "+(i+1)+" 格快捷栏")));
        }
        String[] labels={"整理","存入","取出"};
        String[] hints={"整理伙伴的 108 格储物空间","从我的背包存入行囊","从行囊取到我的背包"};
        for(int i=0;i<3;i++) {
            final int action=i;
            var sort=addDrawableChild(ButtonWidget.builder(Text.literal(labels[i]),b->sortAction(action))
                .dimensions(x+128+i*54,y+22,52,16).build());
            sort.setTooltip(Tooltip.of(Text.literal(hints[i]+(hasIpn?"（沿用 IPN 设置）":""))));
        }
        refresh();
    }
    void sortAction(int action){
        if(!handler.getCursorStack().isEmpty())return;
        if(!hasIpn){
            client.interactionManager.clickButton(handler.syncId,50+action);return;
        }
        try {
            // Uses the installed pack's implementation, including user rules and locked slots.
            var type=Class.forName("org.anti_ad.mc.ipnext.inventory.GeneralInventoryActions");var api=type.getField("INSTANCE").get(null);
            if(action==0)type.getMethod("doSort",net.minecraft.screen.ScreenHandler.class,boolean.class).invoke(api,handler,false);
            else type.getMethod("doMoveMatch",boolean.class,boolean.class).invoke(api,action==2,true);
        }catch(ReflectiveOperationException | LinkageError ex){
            client.player.sendMessage(Text.literal("IPN 整理接口调用失败，请查看日志。"));
            org.slf4j.LoggerFactory.getLogger("ai_partner_bridge").warn("IPN bag action failed",ex);
        }
    }
    @Override public void removed(){
        restoring=true;
        if(oldScale!=null){client.getWindow().setScaleFactor(oldScale);oldScale=null;}
        super.removed();
    }
    private BagButton button(int id,int left,int top,int width,int height,String label){
        return addDrawableChild(new BagButton(x+left,y+top,width,height,label,id,
            b->client.interactionManager.clickButton(handler.syncId,id)));
    }
    private final class BagButton extends ButtonWidget {
        private final int id;
        private int lastValue=Integer.MIN_VALUE;
        BagButton(int left,int top,int width,int height,String label,int id,PressAction press) {
            super(left,top,width,height,Text.literal(label),press,DEFAULT_NARRATION_SUPPLIER);
            this.id=id;
        }
        void update(String label,int value,boolean toggle) {
            if(lastValue==value)return;
            lastValue=value;
            setMessage(Text.literal(label+(toggle?(value==1?" · 开":" · 关"):"")));
        }
        @Override public void drawMessage(DrawContext g,TextRenderer font,int color) {
            if(id>=20 && id-20==handler.setting(2)){
                g.drawBorder(getX(),getY(),getWidth(),getHeight(),0xffffdc68);
                color=0xffffff88;
            } else if(id==0||id==8||id==9||id==10||id==11){
                int left=getX()+8,top=getY()+7;
                g.fill(left-1,top-1,left+7,top+7,0xff303030);
                g.fill(left,top,left+6,top+6,lastValue==1?0xff80ea73:0xff9a9a9a);
            }
            super.drawMessage(g,font,color);
        }
    }
    private String occupied(int first,int end) {
        int used=0;
        for(int i=first;i<end;i++)if(handler.getSlot(i).hasStack())used++;
        return used+" / "+(end-first);
    }
    private void refresh(){
        capacity=occupied(PartnerBag.STORAGE_START,PartnerBag.STORAGE_END);
        accessories=occupied(PartnerBag.ACCESSORY_START,handler.viewerStart);
        controls[0].update("护卫",handler.setting(0),true);
        controls[1].update("护卫范围 "+handler.setting(1)+" 格",handler.setting(1),false);
        controls[2].update("跟着我",0,false);
        controls[3].update("留在这里",0,false);
        controls[4].update(handler.setting(3)==1?"站起来":"坐下来",handler.setting(3),false);
        controls[5].update("挥手",0,false);
        controls[6].update(handler.setting(4)==1?"放下来":"抱起来",handler.setting(4),false);
        controls[7].update("回到身边",0,false);
        controls[8].update("主动清怪",handler.setting(5),true);
        controls[9].update("避开命名生物",handler.setting(6),true);
        controls[10].update("手动潜行",handler.setting(7),true);
        controls[11].update("吸引仇恨",handler.setting(11),true);
    }
    @Override protected void handledScreenTick(){super.handledScreenTick();refresh();}
    @Override public void render(DrawContext g,int mx,int my,float delta){renderBackground(g);super.render(g,mx,my,delta);drawMouseoverTooltip(g,mx,my);}
    // Vanilla panel tones. Draw only the occupied islands, leaving the world visible in the gaps.
    private static void panel(DrawContext g,int l,int t,int r,int b){
        g.fill(l+2,t,r-2,b,0xff000000);
        g.fill(l,t+2,r,b-2,0xff000000);
        g.fill(l+1,t+1,r-1,b-1,0xff000000);
        g.fill(l+1,t+2,r-1,b-2,0xff555555);
        g.fill(l+2,t+1,r-2,b-1,0xff555555);
        g.fill(l+2,t+1,r-2,t+3,0xffffffff);
        g.fill(l+1,t+2,l+3,b-2,0xffffffff);
        g.fill(l+3,t+3,r-3,b-3,0xffc6c6c6);
    }
    private static void inset(DrawContext g,int l,int t,int w,int h,int color){
        g.fill(l-1,t-1,l+w,t+h,0xff373737);
        g.fill(l,t,l+w+1,t+h+1,0xffffffff);
        g.fill(l,t,l+w,t+h,color);
    }
    private void frame(DrawContext g){
        panel(g,4,3,114,160);
        int rows=Math.max(1,(handler.layout.labels().size()+4)/5);
        panel(g,4,163,114,186+rows*18);
        panel(g,120,3,296,364);
        panel(g,312,3,474,103);
        panel(g,312,108,474,246);
        panel(g,312,250,474,364);
        inset(g,34,53,72,100,0xff000000);
        for(var slot:handler.slots){
            if(slot.id==0)inset(g,slot.x-4,slot.y-4,24,24,0xff8b8b8b);
            else inset(g,slot.x,slot.y,16,16,0xff8b8b8b);
        }
        var selected=handler.getSlot(PartnerBag.STORAGE_END-9+handler.setting(2));
        g.drawBorder(selected.x-1,selected.y-1,18,18,0xffffdc68);
        // Workbench arrow
        g.fill(397,67,413,71,0xff8b8b8b);
        for(int i=0;i<7;i++)g.fill(413+i,62+i,414+i,76-i,0xff8b8b8b);
    }
    private void preview(DrawContext g,int mx,int my){
        if(client.world==null)return;
        for(var player:client.world.getPlayers()){
            if(!Partner.looksLikePartner(player))continue;
            // Figura clips the mouse-based inventory overload to a fixed 32 x 43 rectangle.
            // The rotation overload lets the bag own the viewport, even with large modded hats.
            float turn=(float)Math.atan((x+70-mx)/105f);
            float tilt=(float)Math.atan((y+82-my)/120f);
            var camera=new org.joml.Quaternionf().rotationX(tilt*.22f);
            var pose=new org.joml.Quaternionf().rotationZ((float)Math.PI).mul(camera);
            float body=player.bodyYaw,yaw=player.getYaw(),pitch=player.getPitch();
            float head=player.headYaw,oldHead=player.prevHeadYaw;
            g.enableScissor(x+34,y+53,x+106,y+153);
            previewing=true;
            try {
                player.bodyYaw=180+turn*16;
                player.setYaw(180+turn*25);
                player.prevHeadYaw=player.headYaw=player.getYaw();
                player.setPitch(-tilt*12);
                InventoryScreen.drawEntity(g,x+70,y+145,33,pose,camera,player);
            } finally {
                player.bodyYaw=body;player.setYaw(yaw);player.setPitch(pitch);
                player.headYaw=head;player.prevHeadYaw=oldHead;
                previewing=false;g.disableScissor();
            }
            return;
        }
        // Remote access works even when the partner's entity is outside render distance.
        g.drawCenteredTextWithShadow(textRenderer,"伙伴在远处",x+70,y+99,0xffdddddd);
    }
    @Override protected void drawBackground(DrawContext g,float delta,int mx,int my){
        g.getMatrices().push();
        g.getMatrices().translate(x,y,0);
        // Submit the solid frame and all slot bevels as a batch.
        g.draw(()->frame(g));
        var atlas=client.getSpriteAtlas(PlayerScreenHandler.BLOCK_ATLAS_TEXTURE);
        for(int i=0;i<GEAR_ICONS.length;i++){
            var slot=handler.getSlot(PartnerBag.GEAR_START+i);
            if(!slot.hasStack())g.drawSprite(slot.x,slot.y,0,16,16,atlas.apply(GEAR_ICONS[i]));
        }
        for(int i=0;i<accessoryIcons.length;i++){
            var slot=handler.getSlot(PartnerBag.ACCESSORY_START+i);
            if(!slot.hasStack() && accessoryIcons[i]!=null)
                g.drawTexture(accessoryIcons[i],slot.x,slot.y,0,0,16,16,16,16);
        }
        g.drawTexture(HUD,12,31,16,0,9,9);
        g.drawTexture(HUD,12,31,52,0,9,9);
        g.drawTexture(HUD,62,31,16,27,9,9);
        g.drawTexture(HUD,62,31,52,27,9,9);
        g.getMatrices().pop();
        preview(g,mx,my);
    }
    @Override protected void drawForeground(DrawContext g,int mx,int my){
        label(g,"Codex",12,12);right(g,"无敌",106,12);
        label(g,"生命 "+handler.setting(8),24,32);label(g,"饱食 "+handler.setting(10),74,32);
        label(g,"饰品与时装",12,169);right(g,accessories,106,169);
        if(handler.layout.labels().isEmpty())label(g,"无额外装备槽",12,185);
        label(g,"伙伴行囊",128,10);right(g,capacity,288,10);
        label(g,"我的物品栏",128,272);
        label(g,"工作台",320,12);label(g,"护卫设置",320,116);label(g,"伙伴动作",320,257);
    }
    @Override protected void drawMouseoverTooltip(DrawContext g,int mx,int my){
        if(focusedSlot!=null && !focusedSlot.hasStack() && handler.getCursorStack().isEmpty()){
            int gear=focusedSlot.id-PartnerBag.GEAR_START;
            if(gear>=0 && gear<GEAR.length){g.drawTooltip(textRenderer,Text.literal(GEAR[gear]),mx,my);return;}
        }
        int index=focusedSlot==null?-1:focusedSlot.id-PartnerBag.ACCESSORY_START;
        if(index>=0&&index<handler.layout.labels().size()&&handler.getCursorStack().isEmpty()){
            var label=handler.layout.labels().get(index);var lines=new java.util.ArrayList<Text>();
            if(focusedSlot.hasStack())lines.addAll(getTooltipFromItem(focusedSlot.getStack()));
            lines.add(label.name());if(!label.address().isEmpty())lines.add(Text.literal(label.address()).formatted(net.minecraft.util.Formatting.GRAY));
            g.drawTooltip(textRenderer,lines,focusedSlot.getStack().getTooltipData(),mx,my);
        }else super.drawMouseoverTooltip(g,mx,my);
    }
    private void label(DrawContext g,String text,int left,int top){g.drawText(textRenderer,text,left,top,INK,false);}
    private void right(DrawContext g,String text,int end,int top){label(g,text,end-textRenderer.getWidth(text),top);}
}
