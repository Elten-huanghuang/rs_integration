package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.CustomPalette;
import com.huanghuang.rsintegration.config.CraftingUiColors;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

import java.awt.Color;
import java.util.Locale;

/** The controls deliberately keep their own contrast even when the user edits text or alpha. */
public final class CustomPaletteEditor {
    private static final int TEXT=0xfff2f4ff, MUTED=0xffbec5d9, ACCENT=0xffbfaaff, BORDER=0xff474c63;
    private final CustomPalette palette = new CustomPalette();
    private final int[] ids = new int[palette.size()];
    private final float[] hsv = new float[3];
    private int left, right, top, bottom, split, rows, rowH, squareH, count, group, offset, selected;
    private int drag, mx, my;
    private boolean done, focus, replace, failed;
    private String hex, activeLabel;
    private CraftingUiTheme preset = CraftingUiTheme.current();
    private String presetName;
    private int confirm;

    public CustomPaletteEditor() {
        if (preset == CraftingUiTheme.CUSTOM) preset = CraftingUiTheme.VANILLA;
        presetName = CraftingThemeWheel.themeName(preset).getString();
        group(0);
    }

    private void group(int n) {
        group=n;
        offset=count=0;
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
    private boolean hit(double x,double y,int a,int b,int w,int h) {
        return x>=a && y>=b && x<a+w && y<b+h;
    }
    private void button(GuiGraphics g,Font f,int x,int y,int w,String name,boolean hot) {
        boolean over=hit(mx,my,x,y,w,17);
        PlanSurface.button(g,x,y,w,17,hot?ACCENT:over?0xff414762:0xff292d40,over?ACCENT:BORDER);
        String t=f.width(name)>w-4?f.plainSubstrByWidth(name,w-4):name;
        g.drawString(f,t,x+(w-f.width(t))/2,y+5,hot?0xff171a2b:TEXT,false);
    }
    public void render(GuiGraphics g,Font f,int width,int height,int mouseX,int mouseY) {
        mx=mouseX; my=mouseY;
        int w=Math.min(470,width-8), h=Math.min(300,height-8);
        left=(width-w)/2+7; right=left+w-14;
        top=(height-h)/2+6; bottom=top+h-12;
        split=left+(right-left)*45/100;
        rowH=h>=226?18:15;
        rows=Math.max(1,(bottom-top-66)/rowH);
        offset=Mth.clamp(offset,0,Math.max(0,count-rows));
        squareH=bottom-top-95;
        g.pose().pushPose();
        try {
            g.pose().translate(0,0,UiDepth.THEME);
            g.drawManaged(()->{
                g.fill(0,0,width,height,0x65050913);
                PlanSurface.frame(g,left-7,top-6,w,h,0xff191c2b,BORDER);
                g.drawString(f,"自定义配色",left,top+5,TEXT,false);
                button(g,f,right-178,top,17,"<",false);
                String name=f.plainSubstrByWidth(presetName,80);
                g.drawString(f,name,right-119-f.width(name)/2,top+5,MUTED,false);
                button(g,f,right-77,top,17,">",false);
                button(g,f,right-56,top,56,confirm==1?"确认覆盖":"套用预设",confirm==1);
                int tab=(split-left-9)/2;
                button(g,f,left,top+22,tab,"通用",group==0);
                button(g,f,left+tab+3,top+22,tab,"合成预览",group==1);
                int start=top+43;
                for(int n=0;n<rows && n+offset<count;n++){
                    int id=ids[offset+n],y=start+n*rowH;
                    boolean active=id==selected;
                    if(active||hit(mx,my,left,y,split-left-9,rowH))
                        g.fill(left,y,split-10,y+rowH-1,active?0xff423a62:0xff30354b);
                    int cy=y+(rowH-10)/2;
                    sample(g,left+3,cy,10,palette.color(id));
                    g.drawString(f,f.plainSubstrByWidth(palette.label(id),split-left-29),left+17,cy+1,active?TEXT:MUTED,false);
                }
                if(rows<count){
                    int track=rows*rowH,thumb=Math.max(10,track*rows/count);
                    int y=start+offset*(track-thumb)/(count-rows);
                    g.fill(split-7,start,split-5,start+track,BORDER);
                    g.fill(split-8,y,split-4,y+thumb,ACCENT);
                }
                picker(g,f);
                button(g,f,left,bottom-17,58,confirm==2?"确认重置":"全部重置",confirm==2);
                if(failed)g.drawString(f,"保存失败",left+63,bottom-12,0xffff9d93,false);
                button(g,f,right-125,bottom-17,52,"取消",false);
                button(g,f,right-69,bottom-17,69,"保存并应用",true);
            });
        } finally {g.pose().popPose();}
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

        g.drawString(f,f.plainSubstrByWidth(activeLabel,right-x-65),x+21,top+27,TEXT,false);
        // Hue in six linear segments, saturation and value in a single batch.
        for(int i=0;i<w;i++){
            int bright=Color.HSBtoRGB(hsv[0],(float)i/(w-1),1);
            g.fillGradient(x+i,y,x+i+1,y+squareH,bright,0xff000000);
        }
        for(int i=0;i<6;i++)
            g.fillGradient(right-12,y+i*squareH/6,right,y+(i+1)*squareH/6,
                    Color.HSBtoRGB(i/6f,1,1),Color.HSBtoRGB((i+1)/6f,1,1));
        int cx=x+Math.round(hsv[1]*(w-1)),cy=y+Math.round((1-hsv[2])*(squareH-1));
        g.renderOutline(cx-3,cy-3,7,7,0xff101010);
        g.renderOutline(cx-2,cy-2,5,5,TEXT);
        int hy=y+Math.round(hsv[0]*(squareH-1));
        g.renderOutline(right-14,hy-2,16,5,TEXT);
        int ay=bottom-47;
        for(int i=0;i<right-x;i++){
            int a=i*255/(right-x-1);
            int bg=i/5%2==0?0xffeeeeee:0xff858585;
            g.fill(x+i,ay,x+i+1,ay+7,bg);
            g.fill(x+i,ay,x+i+1,ay+7,(c&0xffffff)|(a<<24));
        }
        int ax=x+(c>>>24)*(right-x-1)/255;
        g.renderOutline(ax-2,ay-2,5,11,0xff111111);
        g.renderOutline(ax-1,ay-1,3,9,TEXT);
        boolean valid=hex.length()==6||hex.length()==8;
        PlanSurface.button(g,x,bottom-36,right-x-55,15,focus&&replace?0xff423a62:0xff101320,
                !valid?0xffed807a:focus?ACCENT:BORDER);
        g.drawString(f,"#"+hex+(focus&&!replace?"_":""),x+4,bottom-32,TEXT,false);
        button(g,f,right-51,bottom-37,51,"重置此项",false);
    }
    public void click(double x,double y,int button){
        if(done||button!=0)return;
        int old=confirm;
        confirm=drag=0;
        int px=split+3;
        if(hit(x,y,px,bottom-36,right-px-55,15)){focus=replace=true;return;}
        if(focus){
            if(!applyHex()){
                if(hit(x,y,right-69,bottom-17,69,17))return;
                select(selected);
            }
            focus=false;
        }
        if(hit(x,y,right-178,top,17,17)){cycle(-1);return;}
        if(hit(x,y,right-77,top,17,17)){cycle(1);return;}
        if(hit(x,y,right-56,top,56,17)){
            if(old==1){palette.load(preset);select(selected);}else confirm=1;
            return;
        }
        if(hit(x,y,left,top+22,split-left-6,17)){group(x<left+(split-left-9)/2+2?0:1);return;}
        if(hit(x,y,left,top+43,split-left-10,rows*rowH)){
            int index=offset+((int)y-top-43)/rowH;
            if(index<count)select(ids[index]);
            return;
        }
        if(hit(x,y,right-51,bottom-37,51,17)){palette.reset(selected);select(selected);return;}
        if(hit(x,y,left,bottom-17,58,17)){
            if(old==2){palette.resetAll();select(selected);}else confirm=2;
            return;
        }
        if(hit(x,y,right-125,bottom-17,52,17)){cancel();return;}
        if(hit(x,y,right-69,bottom-17,69,17)){done=palette.save();failed=!done;return;}
        if(hit(x,y,px,top+43,right-px-17,squareH))drag=1;
        if(hit(x,y,right-14,top+42,16,squareH+2))drag=2;
        if(hit(x,y,px,bottom-49,right-px,11))drag=3;
        if(hit(x,y,split-10,top+43,9,rows*rowH)&&rows<count)drag=4;
        drag(x,y,button);
    }
    public void drag(double x,double y,int button){
        if(done||drag==0||button!=0)return;
        if(drag==4){
            int track=rows*rowH,thumb=Math.max(10,track*rows/count);
            offset=Mth.clamp((int)Math.round((y-top-43-thumb/2.0)*(count-rows)/(track-thumb)),0,count-rows);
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
        else offset=Mth.clamp(offset+step*2,0,Math.max(0,count-rows));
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
