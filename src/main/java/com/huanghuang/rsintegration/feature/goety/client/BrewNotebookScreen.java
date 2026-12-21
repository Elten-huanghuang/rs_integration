package com.huanghuang.rsintegration.feature.goety.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.feature.goety.brewing.BrewCatalog;
import com.huanghuang.rsintegration.feature.goety.menu.BrewNotebookMenu;
import com.huanghuang.rsintegration.feature.goety.network.BrewNetwork;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.client.ui.HostSkin;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Items;
import java.util.*;

/** A three-page brewing notebook. All actions remain server-authoritative. */
public class BrewNotebookScreen<M extends BrewNotebookMenu> extends AbstractContainerScreen<M> {
    private static final int ROWS = 6, TOP = 89, STEP = 31;
    private final ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
    private final ItemStack pot = new ItemStack(Items.CAULDRON);
    private final Map<ResourceLocation,ItemStack> icons = new HashMap<>();
    private final Map<ResourceLocation,BrewCatalog.Group> byId = new HashMap<>();
    private final Map<BrewCatalog.Group,Integer> picked = new IdentityHashMap<>();
    private final List<ItemStack> materials = new ArrayList<>();
    private final List<Button> tabs = new ArrayList<>();
    private Button only, reset;
    private boolean selectedOnly, hasEffect, skipSlash;
    private int selectedOffset;
    private List<Integer> tiers = List.of();
    private CompoundTag lastState;
    private ItemStack output = ItemStack.EMPTY;
    private Component status;
    private PlanGraphics graphics;
    private int viewWidth, viewHeight;

    private final List<ResourceLocation> selected = new ArrayList<>();
    private List<BrewCatalog.Entry> catalog = List.of();
    private List<BrewCatalog.Group> effects = List.of(), modifiers = List.of();
    private List<BrewCatalog.Group> filtered = List.of();
    private final Map<BrewCatalog.Group, BrewSearchIndex> searchIndex = new HashMap<>();
    private int page, offset, needsOffset, accepted = -1, levelOffset;
    private BrewCatalog.Group focus;
    private EditBox search;
    private Button back, next, brew, water, bottle, clear, remove;
    private final List<Button> levels = new ArrayList<>();
    private float scale = 1;
    private String query = "";
    private int materialPlanRevision = -1;

    public BrewNotebookScreen(M menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = BrewNotebookMenu.WIDTH; imageHeight = BrewNotebookMenu.HEIGHT;
    }
    private Component tr(String key) { return Component.translatable("gui.rs_integration." + key); }
    private Button add(String key, int x, int y, int w, Runnable action) {
        var b = new Button(leftPos + x, topPos + y, w, 18, tr(key), ignored -> action.run(), n -> n.get()) {
            @Override public void renderWidget(GuiGraphics g, int mx, int my, float dt) {
                boolean primary = this == next || this == brew;
                int index = levels.indexOf(this);
                boolean checked = this == only && selectedOnly || tabs.indexOf(this) == page
                        || index >= 0 && focus != null && tier(focus) == tiers.get(index+levelOffset);
                boolean hot = WidgetHighlight.visible(this) && active;
                int bg = !active ? Color.PANEL.value() : primary ? Color.PRIMARY.value()
                        : hot ? Color.HOVER.value() : checked ? Color.SELECTED.value() : Color.BUTTON.value();
                int edge = hot || checked ? Color.ACCENT.value()
                        : primary && active ? Color.PRIMARY_BORDER.value() : Color.BORDER.value();
                boolean classic = !checked && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
                if (classic) PlanSurface.nativeButton(g, getX(), getY(), width, height, hot, active);
                else PlanSurface.button(g,getX(),getY(),width,height,bg,edge);
                var label = font.plainSubstrByWidth(getMessage().getString(), width - 6);
                g.drawString(font,label,getX()+(width-font.width(label))/2,getY()+5,
                        classic ? (active ? 0xFFFFFFFF : 0xFFA0A0A0) : !active ? Color.DISABLED.value() : primary ? PlanUiConfig.primaryText()
                                : checked ? Color.ACCENT.value() : Color.TEXT.value(),classic);
            }
        };
        return addRenderableWidget(b);
    }
    @Override protected void init() {
        double gui = minecraft.getWindow().getGuiScale();
        scale = (float)Math.min(Math.min(width / 590.0, height / 324.0), (1.74 + .4 * (gui - 1)) / gui);
        super.init();
        // JEI reads Screen.width/height in native GUI units, not our notebook's logical units.
        viewWidth = (int)Math.floor(width/scale);
        viewHeight = (int)Math.floor(height/scale);
        leftPos=(viewWidth-imageWidth)/2;
        topPos=(viewHeight-imageHeight)/2;
        tabs.clear();
        for(int i=0;i<3;i++) {
            int step = i;
            Button tab = add("notebook.page."+i,132+i*83,37,80,()->changePage(step));
            String label = tab.getMessage().getString();
            tab.setMessage(Component.literal((i+1)+"   "+label.substring(label.lastIndexOf('·')+1).trim()));
            tabs.add(tab);
        }
        search = new EditBox(font, leftPos+138, topPos+67, 170, 12, tr("notebook.search"));
        search.setBordered(false);
        search.setMaxLength(64); search.setValue(query);
        search.setResponder(s -> { query = s; offset = 0; filter(); });
        addRenderableWidget(search);
        only = add("notebook.only",318,62,60,()->{selectedOnly=!selectedOnly;offset=0;filter();});
        reset = add("notebook.clear",517,37,52,()->{selected.clear();refreshSelection();changePage(0);send("preview");});
        back = add("notebook.back",10,289,68,()->changePage(page-1));
        next = add("notebook.next",475,289,95,()->changePage(page+1));
        levels.clear(); Arrays.fill(shownLevels,-1);
        for (int i=0;i<4;i++) {
            final int index=i;
            levels.add(add("plus",291+i%2*44,134+i/2*23,42,()->{
                if (focus != null && levelOffset+index < tiers.size()) selectLevel(tiers.get(levelOffset+index));
            }));
        }
        remove = add("remove_modifier",291,184,86,()->{
            if (focus != null) { selected.removeIf(id -> belongs(id,focus)); send("preview"); }
        });
        water = add("add_water",39,126,73,()->send("water"));
        bottle = add("bottle",36,192,50,()->send("bottle"));
        clear = add("clear_failed",11,251,101,()->send("clear"));
        brew = add("brew",475,289,95,()->send("brew"));
        update();
        filter();
    }
    private void changePage(int p) {
        if (p<0 || p>2 || p>0 && !hasEffect()) return;
        page=p; offset=0; needsOffset=0; focus=null; levelOffset=0;
        tiers=List.of(); selectedOnly=false; query=""; search.setValue(""); search.setFocused(false); filter();
    }
    private boolean belongs(ResourceLocation id, BrewCatalog.Group group) { return byId.get(id)==group; }
    private boolean chosen(BrewCatalog.Group group) { return picked.containsKey(group); }
    private boolean hasEffect() { return hasEffect; }
    private int tier(BrewCatalog.Group group) { return picked.getOrDefault(group,-1); }
    private void refreshSelection() {
        picked.clear(); hasEffect=false;
        for (var id:selected) {
            var group=byId.get(id);
            if(group==null) continue;
            if(group.kind()==BrewCatalog.EFFECT) hasEffect=true;
            for(var e:group.entries()) if(e.item().equals(id)) {picked.put(group,e.level());break;}
        }
        selectedOffset=Math.min(selectedOffset, Math.max(0,selected.size()-3));
        if(selectedOnly)filter();
    }
    private void selectLevel(int tier) {
        var option=focus.entries().stream().filter(e -> e.level()==tier).findFirst().orElseThrow();
        var shapes=Set.of("splash","lingering","gas");
        selected.removeIf(id -> belongs(id,focus) || shapes.contains(focus.key()) && catalog.stream()
                .anyMatch(e -> e.item().equals(id) && shapes.contains(e.group())));
        selected.add(option.item()); send("preview");
    }
    private void send(String action) {
        refreshSelection();
        menu.clientRevision++;
        materialPlanRevision = action.equals("brew") ? menu.clientRevision : -1;
        BrewNetwork.CHANNEL.sendToServer(new BrewNetwork.Edit(menu.containerId,menu.clientRevision,-1,List.copyOf(selected),action));
    }
    public boolean consumeMaterialPlan(int revision) {
        if (materialPlanRevision != revision) return false;
        materialPlanRevision = -1;
        return true;
    }
    private void filter() {
        filtered=(page==0?effects:modifiers).stream()
                .filter(group -> !selectedOnly || chosen(group)).filter(group -> searchIndex.get(group).matches(query)).toList();
    }
    private void indexSearch() {
        searchIndex.clear(); byId.clear(); icons.clear();
        for (var groups : List.of(effects, modifiers)) for (var group : groups) {
            var labels = new ArrayList<String>();
            labels.add(group.name().getString());
            for (var entry : group.entries()) {
                labels.add(entry.name().getString());
                labels.add(entry.item().toString());
                byId.put(entry.item(),group);
                var icon=entry.stack(); icons.put(entry.item(),icon);
                labels.add(icon.getHoverName().getString());
            }
            searchIndex.put(group, new BrewSearchIndex(labels));
        }
    }
    private void update() {
        if (catalog != menu.clientCatalog) {
            catalog=menu.clientCatalog; effects=BrewCatalog.Group.groups(catalog,BrewCatalog.EFFECT);
            modifiers=BrewCatalog.Group.groups(catalog,BrewCatalog.MODIFIER); focus=null; tiers=List.of(); indexSearch(); refreshSelection(); filter();
        }
        var s=menu.clientState; int rev=s.getInt("revision");
        if (rev==menu.clientRevision && accepted!=rev && s.contains("selected")) {
            selected.clear();
            for (var id:s.getList("selected",Tag.TAG_STRING)) selected.add(ResourceLocation.parse(id.getAsString()));
            accepted=rev; refreshSelection();
        }
        if (lastState!=s) {
            lastState=s;
            output=ItemStack.of(s.getCompound("output"));
            status=s.contains("message") ? Component.Serializer.fromJson(s.getString("message")) : null;
            materials.clear();
            var needs=s.getList("needs",Tag.TAG_COMPOUND);
            for(int i=0;i<needs.size();i++) materials.add(ItemStack.of(needs.getCompound(i)));
        }
        boolean ready=rev==menu.clientRevision && !s.getBoolean("ordersBusy");
        if (!hasEffect() && page>0) changePage(0);
        search.visible=page<2; search.setEditable(ready);
        search.setTextColor(Color.TEXT.value());
        search.setTextColorUneditable(Color.DISABLED.value());
        back.active=page>0 && ready;
        only.visible=page<2; only.active=ready;
        reset.active=!selected.isEmpty() && ready;
        for(int i=0;i<3;i++) tabs.get(i).active=ready && (i==0 || hasEffect());
        brew.visible=page==2;
        next.visible=page<2; next.active=ready && hasEffect();
        clear.active=ready && s.getString("mode").equals("FAILED");
        water.active=ready && s.getString("mode").equals("IDLE") && s.getInt("water")<3;
        bottle.active=ready && (s.getString("mode").equals("IDLE") || s.getString("mode").equals("COMPLETED"))
                && s.getInt("water")>0;
        brew.active=page==2 && ready && s.getBoolean("valid") && s.getString("mode").equals("IDLE");
        levelOffset=Math.min(levelOffset, Math.max(0,tiers.size()-4));
        for(int i=0;i<levels.size();i++) {
            var b=levels.get(i); b.visible=page==1 && focus!=null && i+levelOffset<tiers.size(); b.active=ready;
            if(b.visible) { int t=tiers.get(i+levelOffset); if(t!=shownLevels[i]) {shownLevels[i]=t;b.setMessage(Component.literal(Integer.toString(t+1)));} }
        }
        remove.visible=page==1 && focus!=null; remove.active=ready && focus!=null && chosen(focus);

        offset=Math.min(offset,Math.max(0,(filtered.size()+columns()-1)/columns()-ROWS));
        needsOffset=Math.min(needsOffset,Math.max(0,materials.size()-ROWS));
    }
    private final int[] shownLevels = new int[4];
    private int columns() {return page==0 ? 2 : 1;}
    private int listIndex(int x,int y) {
        int stride=page==0 ? 124 : 154;
        if(y<TOP || y>=TOP+ROWS*STEP || (y-TOP)%STEP>=28 || x<132 || x>=132+stride*columns()
                || (x-132)%stride>=stride-3) return -1;
        int i=(offset+(y-TOP)/STEP)*columns()+(x-132)/stride;
        return i<filtered.size()?i:-1;
    }
    private void text(GuiGraphics g, Component t, int x,int y,int color) { text(g,t.getString(),x,y,color); }
    private void text(GuiGraphics g, String t, int x,int y,int color) { g.drawString(font,t,leftPos+x,topPos+y,color,false); }
    private void box(GuiGraphics g,int x,int y,int w,int h,int fill,int border) {
        PlanSurface.button(g,leftPos+x,topPos+y,w,h,fill,border);
    }
    private void rect(GuiGraphics g,int x,int y,int w,int h,int color) { g.fill(leftPos+x,topPos+y,leftPos+x+w,topPos+y+h,color); }
    private void item(GuiGraphics g,ItemStack stack,int x,int y){g.renderItem(stack,leftPos+x,topPos+y);}
    private void label(GuiGraphics g,Component label,int x,int y,int w,int color){
        text(g,font.plainSubstrByWidth(label.getString(),w),x,y,color);
    }
    @Override protected void renderBg(GuiGraphics g,float dt,int mx,int my) {
        update();
        var s=menu.clientState;
        int x=mx-leftPos,y=my-topPos;
        PlanSurface.frame(g,leftPos,topPos,imageWidth,imageHeight,Color.PANEL.value(),Color.BORDER.value());
        rect(g,122,29,266,253,Color.BACKGROUND.value());
        rect(g,1,28,578,1,Color.BORDER.value()); rect(g,1,282,578,1,Color.BORDER.value());
        rect(g,122,29,1,253,Color.BORDER.value()); rect(g,387,29,1,253,Color.BORDER.value());
        item(g,book,10,6);
        String notebook=tr("notebook.page.0").getString();
        int divider=notebook.indexOf('·');
        String headline=divider<0 ? "" : notebook.substring(0,divider).trim();
        PlanSurface.strong(g,font,headline,leftPos+32,topPos+10,Color.TEXT.value());
        label(g,title,headline.isEmpty()?32:41+font.width(headline),10,210,Color.MUTED.value());
        boolean online=s.getBoolean("online");
        String network=tr(online?"network_online":"network_offline").getString();
        text(g,network,568-font.width(network),10,online?Color.READY.value():Color.MUTED.value());
        text(g,tr("notebook.tools"),11,42,Color.TEXT.value());
        box(g,11,58,101,45,Color.SELECTED.value(),Color.ACTIVE_BORDER.value());
        item(g,pot,53,64);
        String mode=font.plainSubstrByWidth(tr("mode."+s.getString("mode")).getString(),95);
        text(g,mode,61-font.width(mode)/2,87,Color.ACCENT.value());
        text(g,tr("notebook.water"),11,111,Color.MUTED.value());
        text(g,s.getInt("water")+" / 3",88,111,Color.TEXT.value());
        for(int i=0;i<3;i++) rect(g,11+i*34,149,32,3,i<s.getInt("water")?Color.REFERENCE.value():Color.BORDER.value());
        label(g,tr("notebook.bottling"),11,174,102,Color.TEXT.value());
        label(g,tr(s.getBoolean("heated")?"hot":"cold"),11,227,102,s.getBoolean("heated")?Color.READY.value():Color.MUTED.value());
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        for (var slot : menu.slots) {
            if (classic) HostSkin.slot(g, leftPos + slot.x - 1, topPos + slot.y - 1);
            else box(g,slot.x-1,slot.y-1,18,18,Color.BACKGROUND.value(),Color.BORDER.value());
        }
        label(g,Component.translatable("gui.rs_integration.notebook.selected",picked.size()),399,42,114,Color.TEXT.value());
        for(int i=0;i<3 && i+selectedOffset<selected.size();i++){
            var id=selected.get(i+selectedOffset);
            var group=byId.get(id);
            if(group==null)continue;
            int row=61+i*22;
            box(g,399,row,170,20,Color.SELECTED.value(),Color.BORDER.value());
            item(g,icons.get(id),402,row+2);
            label(g,group.name(),423,row+6,111,Color.TEXT.value());
            if(group.kind()==BrewCatalog.MODIFIER)text(g,"+"+(tier(group)+1),536,row+6,Color.ACCENT.value());
            text(g,"×",557,row+6,Color.MUTED.value());
        }
        if(selected.isEmpty())g.drawWordWrap(font,tr("effects_help"),leftPos+400,topPos+68,162,Color.MUTED.value());
        scroll(g,573,61,64,selected.size(),selectedOffset,3);
        rect(g,399,131,170,1,Color.BORDER.value());
        label(g,Component.translatable("gui.rs_integration.auto_capacity",s.getInt("capacity"),s.getInt("used")),399,139,144,Color.ACCENT.value());
        text(g,tr("souls").getString()+"  "+s.getInt("souls"),399,155,Color.MUTED.value());
        if(!output.isEmpty())item(g,output,548,144);
        text(g,playerInventoryTitle,399,181,Color.TEXT.value());
        if(page<2) {
            box(g,132,62,182,18,Color.BACKGROUND.value(),search.isFocused()?Color.ACCENT.value():Color.BORDER.value());
            if(search.getValue().isEmpty() && !search.isFocused())
                label(g,tr("notebook.search"),138,67,170,Color.MUTED.value());
            int stride=page==0?124:154;
            int hover=listIndex(x,y);
            for(int i=0;i<ROWS*columns() && offset*columns()+i<filtered.size();i++){
                int index=offset*columns()+i;
                var group=filtered.get(index);
                int col=132+i%columns()*stride,row=TOP+i/columns()*STEP;
                boolean on=chosen(group);
                box(g,col,row,stride-3,28,on || group==focus?Color.SELECTED.value():Color.SURFACE.value(),index==hover||on||group==focus?Color.ACCENT.value():Color.BORDER.value());
                var stack=icons.get(group.entries().get(0).item());
                item(g,stack,col+5,row+6);
                label(g,group.name(),col+26,row+4,stride-46,Color.TEXT.value());
                if(page==0)label(g,stack.getHoverName(),col+26,row+16,stride-46,Color.MUTED.value());
                else text(g,tr("level").getString()+" "+(on?tier(group)+1:"—"),col+26,row+16,Color.MUTED.value());
                text(g,on?"✓":"+",col+stride-16,row+10,on?Color.READY.value():Color.ACCENT.value());
            }
            if(filtered.isEmpty())label(g,tr("notebook.empty"),138,96,135,Color.MUTED.value());
            scroll(g,page==0?381:285,TOP,183,(filtered.size()+columns()-1)/columns(),offset,ROWS);
            if(page==1) {
                if(focus==null)g.drawWordWrap(font,tr("notebook.pick_modifier"),leftPos+293,topPos+101,82,Color.MUTED.value());
                else {
                    label(g,focus.name(),293,97,82,Color.ACCENT.value());
                    label(g,tr("select_level"),293,114,83,Color.MUTED.value());
                    scroll(g,380,134,41,tiers.size(),levelOffset,4);
                }
            }
        } else {
            label(g,tr("notebook.ingredients"),132,68,140,Color.MUTED.value());
            String stockLabel=tr("notebook.stocks").getString();
            text(g,stockLabel,370-font.width(stockLabel),68,Color.MUTED.value());
            var needs=s.getList("needs",Tag.TAG_COMPOUND);
            for(int i=0;i<ROWS && needsOffset+i<materials.size();i++){
                var n=needs.getCompound(needsOffset+i);
                var stack=materials.get(needsOffset+i);
                int row=TOP+i*STEP;
                box(g,132,row,245,28,Color.SURFACE.value(),Color.BORDER.value());
                item(g,stack,137,row+6);
                String count=n.getLong("available")+"/"+n.getInt("needed");
                label(g,stack.getHoverName(),158,row+10,Math.max(0,207-font.width(count)),Color.TEXT.value());
                text(g,count,370-font.width(count),row+10,n.getLong("available")>=n.getInt("needed")?Color.READY.value():Color.ERROR.value());
            }
            scroll(g,381,TOP,183,materials.size(),needsOffset,ROWS);
        }
        if(status!=null)label(g,status,89,294,378,Color.MUTED.value());
    }
    private void scroll(GuiGraphics g,int x,int y,int h,int count,int first,int visible){
        if(count<=visible)return;
        int thumb=Math.max(6,h*visible/count);
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            int top = topPos + y;
            UiDraw.scrollRail(g, leftPos + x, top, 2, h, top + (h - thumb) * first / (count - visible),
                    thumb, Color.BORDER.value(), Color.ACCENT.value());
            return;
        }
        rect(g,x,y,2,h,Color.BORDER.value());
        rect(g,x,y+(h-thumb)*first/(count-visible),2,thumb,Color.ACCENT.value());
    }
    @Override protected void renderLabels(GuiGraphics g,int x,int y) { }
    @Override public boolean mouseClicked(double x,double y,int button) {
        x/=scale; y/=scale; int px=(int)x-leftPos,py=(int)y-topPos;
        if(button==1 && page<2 && px>=132 && px<314 && py>=62 && py<80){search.setValue("");return true;}
        if(button==0 && !menu.clientState.getBoolean("ordersBusy")){
            if(px>=399 && px<569 && py>=61 && py<127 && (py-61)%22<20){
                int i=selectedOffset+(py-61)/22;
                if(i<selected.size() && menu.clientState.getInt("revision")==menu.clientRevision){
                    selected.remove(i);send("preview");return true;
                }
            }
            int i=listIndex(px,py);
            if(page<2 && i>=0){
                focus=filtered.get(i);levelOffset=0;tiers=focus.levels();
                if(page==0){
                    if(chosen(focus))selected.removeIf(id->belongs(id,focus));
                    else selected.add(focus.entries().get(0).item());
                    send("preview");
                }
                return true;
            }
        }
        return super.mouseClicked(x,y,button);
    }
    @Override public boolean mouseScrolled(double x,double y,double d){
        int px=(int)(x/scale)-leftPos,py=(int)(y/scale)-topPos,delta=d>0?-1:1;
        if(px>=394 && px<576 && py>=55 && py<130){
            selectedOffset=Math.max(0,Math.min(selected.size()-3,selectedOffset+delta));return true;
        }
        if(px>=129 && px<=384 && py>=85 && py<276){
            if(page==2) needsOffset=Math.max(0,needsOffset+delta);
            else if(page==1 && px>=289)levelOffset=Math.max(0,levelOffset+delta);
            else offset=Math.max(0,offset+delta);
            return true;
        }
        return super.mouseScrolled(x/scale,y/scale,d);
    }
    @Override public boolean keyPressed(int key,int scan,int mods){
        skipSlash=false;
        if(search.visible && search.isFocused() && key!=256){
            if(search.keyPressed(key,scan,mods))return true;
            if(minecraft.options.keyInventory.matches(key,scan))return true;
        } else if(search.visible && key==47){setFocused(search);search.setFocused(true);skipSlash=true;return true;}
        return super.keyPressed(key,scan,mods);
    }
    @Override public boolean charTyped(char c,int mods){
        if(skipSlash){skipSlash=false;if(c=='/')return true;}
        return super.charTyped(c,mods);
    }
    @Override public void render(GuiGraphics g,int mx,int my,float dt){
        renderBackground(g);
        if(graphics==null || !graphics.matches(g,scale,viewWidth,viewHeight))graphics=new PlanGraphics(g,scale,viewWidth,viewHeight);
        int px=graphics.hover(mx,true),py=graphics.hover(my,false);
        graphics.draw(g,gg->super.render(gg,px,py,dt));
        renderTooltip(g,mx,my);
        int x=px-leftPos,y=py-topPos;
        if(x>=548 && x<564 && y>=144 && y<160 && !output.isEmpty())g.renderTooltip(font,output,mx,my);
        else if(y>=287 && y<310 && x>=83 && x<474 && status!=null)g.renderComponentTooltip(font,List.of(status),mx,my);
        else if(page<2){
            int i=listIndex(x,y);
            if(i<0)return;
            var group=filtered.get(i);
            var tips=new ArrayList<Component>();tips.add(group.name());tips.add(tr("alternatives_help"));
            group.entries().stream().limit(6).forEach(e->tips.add(Component.translatable("gui.rs_integration.material_stock",
                icons.get(e.item()).getHoverName(),menu.clientState.getCompound("stocks").getLong(e.item().toString()),1)));
            g.renderComponentTooltip(font,tips,mx,my);
        }else if(x>=132 && x<377 && y>=TOP && y<TOP+ROWS*STEP){
            int i=needsOffset+(y-TOP)/STEP;
            if(i<materials.size())g.renderTooltip(font,materials.get(i),mx,my);
        }
    }
    @Override public boolean mouseReleased(double x,double y,int b) { return super.mouseReleased(x/scale,y/scale,b); }
    @Override public boolean mouseDragged(double x,double y,int b,double dx,double dy) { return super.mouseDragged(x/scale,y/scale,b,dx/scale,dy/scale); }
    @Override public void mouseMoved(double x,double y) { super.mouseMoved(x/scale,y/scale); }
    @Override public int getGuiLeft(){return Math.round(leftPos*scale);}
    @Override public int getGuiTop(){return Math.round(topPos*scale);}
    @Override public int getXSize(){return Math.round(imageWidth*scale);}
    @Override public int getYSize(){return Math.round(imageHeight*scale);}
}
