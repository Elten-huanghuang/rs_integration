package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.CustomPalette;
import com.huanghuang.rsintegration.config.CraftingUiColors;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

import java.awt.Color;
import java.util.Locale;

/** 编辑文字颜色或透明度时，编辑控件仍需保持可读。 */
public final class CustomPaletteEditor {
    private final UiScroll list = new UiScroll();
    private final CustomPalette palette = new CustomPalette();
    private final CraftingUiTheme.Scope scope;
    private final int[] ids = new int[palette.size()];
    private final float[] hsv = new float[3];
    private int left, right, top, bottom, split, rows, rowH, squareH, count, group, selected;
    private int drag, mx, my;
    private boolean done, focus, replace, failed;
    private String hex, activeLabel;
    private CraftingUiTheme preset;
    private String presetName;
    private int confirm;

    public CustomPaletteEditor() {
        this(CraftingUiTheme.Scope.TREE);
    }

    public CustomPaletteEditor(CraftingUiTheme.Scope scope) {
        this.scope = scope;
        preset = CraftingUiTheme.current(scope);
        if (preset == CraftingUiTheme.CUSTOM) preset = CraftingUiTheme.VANILLA;
        presetName = CraftingThemeWheel.themeName(preset).getString();
        group(0);
    }

    private void group(int n) {
        group=n;
        list.reset();
        count = 0;
        for (int i=0;i<palette.size();i++) if (palette.group(i)==n) ids[count++]=i;
        select(ids[0]);
    }
    private void select(int i) {
        selected=i;
        activeLabel=palette.label(i);
        int c=palette.color(i);
        Color.RGBtoHSB(c>>16&255,c>>8&255,c&255,hsv);
        hex=String.format(Locale.ROOT,"%08X",c);
        focus=false;
    }
    private void cycle(int step) {
        do { preset=step>0 ? preset.next() : preset.previous(); } while(preset==CraftingUiTheme.CUSTOM);
        presetName=CraftingThemeWheel.themeName(preset).getString();
        confirm=0;
    }
    private void button(GuiGraphics g,Font f,int x,int y,int w,String name,boolean hot) {
        boolean over=new UiRect(x, y, w, 17).contains(mx, my);
        PlanSurface.button(g,x,y,w,17,hot?PlanUiConfig.Color.ACCENT.value():over?PlanUiConfig.Color.HOVER.value():PlanUiConfig.Color.BUTTON.value(),over?PlanUiConfig.Color.ACCENT.value():PlanUiConfig.Color.BORDER.value());
        String t = UiDraw.ellipsize(f, name, w - 4);
        g.drawString(f,t,x+(w-f.width(t))/2,y+5,hot?(PlanUiDraw.isLight(PlanUiConfig.Color.ACCENT.value())?0xFF141414:0xFFFFFFFF):PlanUiConfig.Color.TEXT.value(),false);
    }
    public void render(GuiGraphics g,Font f,int width,int height,int mouseX,int mouseY) {
        preset.preview(() -> renderPanel(g, f, width, height, mouseX, mouseY));
    }

    private void renderPanel(GuiGraphics g,Font f,int width,int height,int mouseX,int mouseY) {
        mx=mouseX; my=mouseY;
        int w=Math.min(470,width-8), h=Math.min(300,height-8);
        left=(width-w)/2+7; right=left+w-14;
        top=(height-h)/2+6; bottom=top+h-12;
        split=left+(right-left)*45/100;
        rowH=h>=226?18:15;
        rows=Math.max(1,(bottom-top-104)/rowH);
        list.setExtent(count, rows);
        int offset = list.offset();
        squareH=bottom-top-95;
        g.pose().pushPose();
        try {
            g.pose().translate(0,0,UiDepth.THEME);
            g.drawManaged(()->{
                g.fill(0,0,width,height,PlanUiDraw.withAlpha(PlanUiConfig.Color.BACKGROUND.value(), 0x65));
                PlanSurface.frame(g,left-7,top-6,w,h,PlanUiConfig.Color.PANEL.value(),PlanUiConfig.Color.BORDER.value());
                g.drawString(f,I18n.get("rsi.theme.edit_palette"),left,top+5,PlanUiConfig.Color.TEXT.value(),false);
                button(g,f,right-178,top,17,"<",false);
                String name=f.plainSubstrByWidth(presetName,80);
                g.drawString(f,name,right-119-f.width(name)/2,top+5,PlanUiConfig.Color.MUTED.value(),false);
                button(g,f,right-77,top,17,">",false);
                button(g,f,right-56,top,56,confirm==1?I18n.get("rsi.theme.palette.confirm_replace"):I18n.get("rsi.theme.palette.load_preset"),confirm==1);
                int tab=(split-left-9)/2;
                button(g,f,left,top+22,tab,I18n.get("config.rs_integration.file.common"),group==0);
                button(g,f,left+tab+3,top+22,tab,I18n.get("rsi.plan.workspace.heading"),group==1);
                int start=top+43;
                for(int n=0;n<rows && n+offset<count;n++){
                    int id=ids[offset+n],y=start+n*rowH;
                    boolean active=id==selected;
                    if(active||new UiRect(left, y, split-left-9, rowH).contains(mx, my))
                        g.fill(left,y,split-10,y+rowH-1,active?PlanUiConfig.Color.SELECTED.value():PlanUiConfig.Color.HOVER.value());
                    int cy=y+(rowH-10)/2;
                    sample(g,left+3,cy,10,palette.color(id));
                    g.drawString(f,f.plainSubstrByWidth(palette.label(id),split-left-29),left+17,cy+1,active?PlanUiConfig.Color.TEXT.value():PlanUiConfig.Color.MUTED.value(),false);
                }
                if(rows<count){
                    int track=rows*rowH,thumb=Math.max(10,track*rows/count);
                    int y = list.thumbY(start, track, thumb);
                    UiDraw.scrollRail(g, split - 8, start, 4, track, y, thumb, PlanUiConfig.Color.BORDER.value(), PlanUiConfig.Color.ACCENT.value());
                }
                palette.preview(() -> previewCard(g, f));
                picker(g,f);
                button(g,f,left,bottom-17,58,confirm==2?I18n.get("rsi.theme.palette.confirm_reset"):I18n.get("rsi.theme.palette.reset_all"),confirm==2);
                if(failed)g.drawString(f,I18n.get("rsi.theme.palette.failed"),left+63,bottom-12,PlanUiConfig.Color.ERROR.value(),false);
                button(g,f,right-125,bottom-17,52,I18n.get("gui.cancel"),false);
                button(g,f,right-69,bottom-17,69,I18n.get("rsi.theme.palette.apply"),true);
            });
        } finally {g.pose().popPose();}
    }
    private void previewCard(GuiGraphics g, Font f) {
        boolean shared = group == 0;
        int panel = shared ? CraftingUiColors.PANEL.argb() : PlanUiConfig.Color.PANEL.value();
        int line = shared ? CraftingUiColors.BORDER.argb() : PlanUiConfig.Color.BORDER.value();
        int text = shared ? CraftingUiColors.TEXT.argb() : PlanUiConfig.Color.TEXT.value();
        int accent = shared ? CraftingUiColors.ACCENT.argb() : PlanUiConfig.Color.ACCENT.value();
        int row = shared ? CraftingUiColors.SELECTED_ROW.argb() : PlanUiConfig.Color.SELECTED.value();
        int danger = shared ? CraftingUiColors.DANGER.argb() : PlanUiConfig.Color.ERROR.value();
        int good = shared ? CraftingUiColors.SUCCESS.argb() : PlanUiConfig.Color.READY.value();
        int w = split - left - 6, y = bottom - 59;
        PlanSurface.card(g, left, y, w, 37, panel, line, false);
        g.fill(left + 3, y + 3, left + w - 3, y + 18, row);
        g.fill(left + 3, y + 3, left + 5, y + 18, accent);
        String count = "12 / 64";
        int rightX = left + w - 7 - f.width(count);
        int room = Math.max(0, rightX - left - 10);
        g.drawString(f, f.plainSubstrByWidth(I18n.get("item.minecraft.iron_ingot"), room), left + 7, y + 6, text, false);
        g.drawString(f, count, rightX, y + 6, good, false);
        g.drawString(f, f.plainSubstrByWidth(I18n.get("item.minecraft.redstone"), room), left + 7, y + 22, text, false);
        g.drawString(f, "8 / 4", left + w - 7 - f.width("8 / 4"), y + 22, danger, false);
    }

    private void sample(GuiGraphics g,int x,int y,int size,int c){
        g.fill(x,y,x+size,y+size,0xffeeeeee);
        g.fill(x,y,x+size/2,y+size/2,0xff797979);
        g.fill(x+size/2,y+size/2,x+size,y+size,0xff797979);
        g.fill(x,y,x+size,y+size,c);
    }
    private void picker(GuiGraphics g,Font f){
        int c=palette.color(selected), x=split+3, y=top+43, w=right-x-17;
        sample(g,x,top+22,16,c);
        palette.preview(() -> {
            int panel=group==0 ? CraftingUiColors.PANEL.argb() : PlanUiConfig.Color.PANEL.value();
            int text=group==0 ? CraftingUiColors.TEXT.argb() : PlanUiConfig.Color.TEXT.value();
            int accent=group==0 ? CraftingUiColors.ACCENT.argb() : PlanUiConfig.Color.ACCENT.value();
            g.fill(right-44,top+22,right,top+38,panel);
            g.fill(right-19,top+25,right-4,top+35,accent);
            g.drawString(f,"Aa",right-39,top+27,text,false);
        });

        g.drawString(f,f.plainSubstrByWidth(activeLabel,right-x-65),x+21,top+27,PlanUiConfig.Color.TEXT.value(),false);
        // 色相分六段线性变化，饱和度和明度合批绘制。
        for(int i=0;i<w;i++){
            int bright=Color.HSBtoRGB(hsv[0],(float)i/(w-1),1);
            g.fillGradient(x+i,y,x+i+1,y+squareH,bright,0xff000000);
        }
        for(int i=0;i<6;i++)
            g.fillGradient(right-12,y+i*squareH/6,right,y+(i+1)*squareH/6,
                    Color.HSBtoRGB(i/6f,1,1),Color.HSBtoRGB((i+1)/6f,1,1));
        int cx=x+Math.round(hsv[1]*(w-1)),cy=y+Math.round((1-hsv[2])*(squareH-1));
        UiDraw.outline(g, cx-3,cy-3,7,7,0xff101010);
        UiDraw.outline(g, cx-2,cy-2,5,5,PlanUiConfig.Color.TEXT.value());
        int hy=y+Math.round(hsv[0]*(squareH-1));
        UiDraw.outline(g, right-14,hy-2,16,5,PlanUiConfig.Color.TEXT.value());
        int ay=bottom-47;
        for(int i=0;i<right-x;i++){
            int a=i*255/(right-x-1);
            int bg=i/5%2==0?0xffeeeeee:0xff858585;
            g.fill(x+i,ay,x+i+1,ay+7,bg);
            g.fill(x+i,ay,x+i+1,ay+7,(c&0xffffff)|(a<<24));
        }
        int ax=x+(c>>>24)*(right-x-1)/255;
        UiDraw.outline(g, ax-2,ay-2,5,11,0xff111111);
        UiDraw.outline(g, ax-1,ay-1,3,9,PlanUiConfig.Color.TEXT.value());
        boolean valid=hex.length()==6||hex.length()==8;
        PlanSurface.button(g,x,bottom-36,right-x-55,15,focus&&replace?PlanUiConfig.Color.SELECTED.value():PlanUiConfig.Color.BACKGROUND.value(),
                !valid?PlanUiConfig.Color.ERROR.value():focus?PlanUiConfig.Color.ACCENT.value():PlanUiConfig.Color.BORDER.value());
        g.drawString(f,"#"+hex+(focus&&!replace?"_":""),x+4,bottom-32,PlanUiConfig.Color.TEXT.value(),false);
        button(g,f,right-51,bottom-37,51,I18n.get("rsi.theme.palette.reset_one"),false);
    }
    public void click(double x,double y,int button){
        if(done||button!=0)return;
        int old=confirm;
        confirm=drag=0;
        int px=split+3;
        if(new UiRect(px, bottom-36, right-px-55, 15).contains(x, y)){focus=replace=true;return;}
        if(focus){
            if(!applyHex()){
                if(new UiRect(right-69, bottom-17, 69, 17).contains(x, y))return;
                select(selected);
            }
            focus=false;
        }
        if(new UiRect(right-178, top, 17, 17).contains(x, y)){cycle(-1);return;}
        if(new UiRect(right-77, top, 17, 17).contains(x, y)){cycle(1);return;}
        if(new UiRect(right-56, top, 56, 17).contains(x, y)){
            if(old==1){palette.load(preset);select(selected);}else confirm=1;
            return;
        }
        if(new UiRect(left, top+22, split-left-6, 17).contains(x, y)){group(x<left+(split-left-9)/2+2?0:1);return;}
        if(new UiRect(left, top+43, split-left-10, rows*rowH).contains(x, y)){
            int index=list.offset()+((int)y-top-43)/rowH;
            if(index<count)select(ids[index]);
            return;
        }
        if(new UiRect(right-51, bottom-37, 51, 17).contains(x, y)){palette.reset(selected);select(selected);return;}
        if(new UiRect(left, bottom-17, 58, 17).contains(x, y)){
            if(old==2){palette.resetAll();select(selected);}else confirm=2;
            return;
        }
        if(new UiRect(right-125, bottom-17, 52, 17).contains(x, y)){cancel();return;}
        if(new UiRect(right-69, bottom-17, 69, 17).contains(x, y)){done=palette.save(scope);failed=!done;return;}
        if(new UiRect(px, top+43, right-px-17, squareH).contains(x, y))drag=1;
        if(new UiRect(right-14, top+42, 16, squareH+2).contains(x, y))drag=2;
        if(new UiRect(px, bottom-49, right-px, 11).contains(x, y))drag=3;
        if(new UiRect(split-10, top+43, 9, rows*rowH).contains(x, y)&&rows<count)drag=4;
        drag(x,y,button);
    }
    public void drag(double x,double y,int button){
        if(done||drag==0||button!=0)return;
        if(drag==4){
            int track=rows*rowH,thumb=Math.max(10,track*rows/count);
            list.setOffset((int) Math.round((y - top - 43 - thumb / 2.0) * list.maxOffset() / Math.max(1, track - thumb)));
            return;
        }
        float v=Mth.clamp((float)(y-top-43)/(squareH-1),0,1);
        int a=palette.color(selected)>>>24;
        if(drag==1){
            hsv[1]=Mth.clamp((float)(x-split-3)/(right-split-21),0,1);
            hsv[2]=1-v;
        }else if(drag==2)hsv[0]=v;
        else a=Math.round(255*Mth.clamp((float)(x-split-3)/(right-split-4),0,1));
        int c=(Color.HSBtoRGB(hsv[0],hsv[1],hsv[2])&0xffffff)|(a<<24);
        if(c!=palette.color(selected)){
            palette.set(selected,c);
            hex=String.format(Locale.ROOT,"%08X",c);
        }
    }
    public void release(){drag=0;}
    public void scroll(double x,double y,double delta){
        int step=delta>0?-1:1;
        if(y<top+20&&x>=right-178)cycle(step);
        else list.wheel(Math.signum(delta), 2);
    }
    private boolean applyHex(){
        if(hex.length()!=6&&hex.length()!=8)return false;
        palette.set(selected,(int)Long.parseLong(hex.length()==6?"FF"+hex:hex,16));
        select(selected);
        return true;
    }
    public void key(int key,int modifiers){
        if(done)return;
        if(key==GLFW.GLFW_KEY_ESCAPE){if(focus)select(selected);else cancel();return;}
        if(!focus)return;
        if((modifiers&(GLFW.GLFW_MOD_CONTROL|GLFW.GLFW_MOD_SUPER))!=0){
            if(key==GLFW.GLFW_KEY_A)replace=true;
            if(key==GLFW.GLFW_KEY_C)Minecraft.getInstance().keyboardHandler.setClipboard("#"+hex);
            if(key==GLFW.GLFW_KEY_V){
                String s=Minecraft.getInstance().keyboardHandler.getClipboard().trim();
                if(s.matches("(?i)(#|0x)?([0-9a-f]{6}|[0-9a-f]{8})")){
                    hex=s.replaceFirst("(?i)^(#|0x)","").toUpperCase(Locale.ROOT);
                    applyHex();
                }
            }
        }else if(key==GLFW.GLFW_KEY_BACKSPACE||key==GLFW.GLFW_KEY_DELETE){
            hex=replace?"":hex.substring(0,Math.max(0,hex.length()-1));
            replace=false;
        }else if(key==GLFW.GLFW_KEY_ENTER||key==GLFW.GLFW_KEY_KP_ENTER)applyHex();
    }
    public void type(char ch){
        if(done||!focus||ch>127||Character.digit(ch,16)<0)return;
        if(replace)hex="";
        replace=false;
        if(hex.length()<8)hex+=Character.toUpperCase(ch);
        if(hex.length()==8){
            applyHex();
            focus=true;
        }
    }
    public boolean closed(){return done;}
    public void cancel(){if(!done)palette.cancel();done=true;}
}
