package local.utopia;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.text.Text;

public final class PartnerBagScreen extends HandledScreen<PartnerBag> {
    private final ButtonWidget[] controls = new ButtonWidget[11];
    private static final String[] GEAR = {"头盔","胸甲","护腿","靴子","副手"};

    public PartnerBagScreen(PartnerBag menu, PlayerInventory inventory, Text title) {
        super(menu,inventory,title);
        backgroundWidth=310;
        backgroundHeight=232;
    }
    @Override protected void init() {
        super.init();
        for(int i=0;i<controls.length;i++){
            int col=i==3||i==5||i==7?1:0;
            int row=switch(i){case 0,1 -> i; case 2,3 -> 2; case 4,5 -> 3; case 6,7 -> 4; default -> i-3;};
            controls[i]=button(i,180+col*62,23+row*23,i>=2&&i<=7?60:122,20,"");
        }
        for(int i=0;i<9;i++) button(20+i,8+18*i,130,16,12,Integer.toString(i+1));
        refresh();
    }
    private ButtonWidget button(int id,int left,int top,int width,int height,String label) {
        return addDrawableChild(ButtonWidget.builder(Text.literal(label), b->client.interactionManager.clickButton(handler.syncId,id))
            .dimensions(x+left,y+top,width,height).build());
    }
    private void refresh() {
        String[] labels={"护卫"+on(0),"护卫范围 "+handler.setting(1)+" 格","跟着我","留在这里",
            handler.setting(3)==1?"站起来":"坐下来","挥手",handler.setting(4)==1?"放下来":"抱起来","回到身边",
            "主动清怪"+on(5),"避开命名生物"+on(6),"手动潜行"+on(7)};
        for(int i=0;i<labels.length;i++) controls[i].setMessage(Text.literal(labels[i]));
    }
    private String on(int setting){return handler.setting(setting)==1?" · 开":" · 关";}
    @Override protected void handledScreenTick(){ super.handledScreenTick();refresh(); }
    @Override public void render(DrawContext g,int mx,int my,float delta){
        renderBackground(g);super.render(g,mx,my,delta);drawMouseoverTooltip(g,mx,my);
    }
    @Override protected void drawBackground(DrawContext g,float delta,int mx,int my){
        g.fill(x-1,y-1,x+backgroundWidth+1,y+backgroundHeight+1,0xff37483f);
        g.fill(x,y,x+backgroundWidth,y+backgroundHeight,0xffeee8d8);
        g.fill(x+175,y+17,x+306,y+225,0xffdcdacb);
        for(var slot:handler.slots){
            int left=x+slot.x,top=y+slot.y;
            g.fill(left-1,top-1,left+17,top+17,0xff858d80);
            g.fill(left,top,left+16,top+16,0xffc5c7b7);
        }
        g.drawBorder(x+7+handler.setting(2)*18,y+111,18,18,0xff426851);
    }
    @Override protected void drawForeground(DrawContext g,int mx,int my){
        label(g,"伙伴行囊",8,4);
        for(int i=0;i<5;i++)label(g,GEAR[i],8+i*34,15);
        label(g,"背包",8,40);label(g,"快捷栏",8,102);
        label(g,"我的物品栏",8,143);label(g,"伙伴控制",180,5);
    }
    private void label(DrawContext g,String s,int x,int y){g.drawText(textRenderer,s,x,y,0xff26382f,false);}
}
