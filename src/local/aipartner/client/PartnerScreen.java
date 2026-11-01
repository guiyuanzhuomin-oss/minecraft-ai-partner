package local.aipartner.client;

import local.aipartner.CompanionMenu;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/** Server-backed item slots with companion controls beside them. */
public final class PartnerScreen extends AbstractContainerScreen<CompanionMenu> {
    private Button guard, radius, rest, carry, proactive, named;
    public PartnerScreen(CompanionMenu menu,Inventory inventory,Component title) { super(menu,inventory,title,340,232); }
    @Override protected void init() {
        super.init(); int x=leftPos+184,y=topPos+26;
        guard=add("",0,x,y,144); radius=add("",1,x,y+24,144);
        add("跟着我",2,x,y+54,69); add("留在这里",3,x+75,y+54,69);
        rest=add("",4,x,y+78,69); add("挥挥手",5,x+75,y+78,69);
        carry=add("",6,x,y+102,69); add("回到身边",7,x+75,y+102,69);
        proactive=add("",8,x,y+126,144); named=add("",9,x,y+150,144);
        for(int i=0;i<9;i++) {
            final int index=i;
            addRenderableWidget(Button.builder(Component.literal(Integer.toString(i+1)),b->send(20+index))
                .bounds(leftPos+8+i*18,topPos+132,16,12).build());
        }
        addRenderableWidget(Button.builder(Component.literal("收好行囊"),b->onClose()).bounds(x,topPos+202,144,20).build());
        refresh();
    }
    private Button add(String title,int id,int x,int y,int width) {
        return addRenderableWidget(Button.builder(Component.literal(title),b->send(id)).bounds(x,y,width,20).build());
    }
    private void send(int id) { if(minecraft.gameMode!=null) minecraft.gameMode.handleInventoryButtonClick(menu.containerId,id); }
    private void refresh() {
        guard.setMessage(Component.literal("伙伴护卫："+(menu.setting(0)==1?"开启":"关闭")));
        proactive.setMessage(Component.literal("主动清怪："+(menu.setting(5)==1?"开启":"关闭")));
        named.setMessage(Component.literal("避开命名生物："+(menu.setting(6)==1?"是":"否")));
        radius.setMessage(Component.literal("守护范围："+menu.setting(1)+" 格"));
        rest.setMessage(Component.literal(menu.setting(3)==1?"站起来":"坐下来"));
        carry.setMessage(Component.literal(menu.setting(4)==1?"放下来":"抱起来"));
    }
    @Override protected void containerTick() { super.containerTick(); refresh(); }
    @Override public void extractBackground(GuiGraphicsExtractor g,int mouseX,int mouseY,float partial) {
        g.fill(leftPos-2,topPos-2,leftPos+342,topPos+234,0xFF26382F);
        g.fill(leftPos,topPos,leftPos+340,topPos+232,0xFFEEE8D8);
        g.fill(leftPos+178,topPos+18,leftPos+334,topPos+226,0xFFDCDACB);
        for(var slot:menu.slots) {
            int x=leftPos+slot.x,y=topPos+slot.y;
            g.fill(x-1,y-1,x+17,y+17,0xFF8A8E80); g.fill(x,y,x+16,y+16,0xFFC5C7B7);
        }
        int selected=leftPos+7+menu.setting(2)*18;
        g.outline(selected,topPos+111,18,18,0xFF426851);
    }
    @Override protected void extractLabels(GuiGraphicsExtractor g,int mouseX,int mouseY) {
        g.text(font,"Codex · 伙伴行囊",8,5,0xFF26382F,false);
        String[] labels={"头盔","胸甲","护腿","靴子","副手"};
        for(int i=0;i<5;i++) g.text(font,labels[i],8+i*34,15,0xFF435346,false);
        g.text(font,"背包",8,42,0xFF435346,false);
        g.text(font,"快捷栏 · 按下方数字切换手持",8,104,0xFF435346,false);
        g.text(font,"随时陪你出发",190,10,0xFF435346,false);
    }
}
