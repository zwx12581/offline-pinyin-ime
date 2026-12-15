package com.zwx.ime;
import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.view.*;
import java.util.*;

/** Baidu-classic-style keyboard drawn from scratch. Layouts: 26-key, 9-key, symbols,
 *  number pad, calculator, game (compact). Gestures: swipe typing (26-key),
 *  space-bar cursor slide, delete long-press repeat + left-swipe batch delete. */
public class KeyboardView extends View{
    public interface Listener{
        void onKey(String code);
        default void onSwipe(String letters){}
        default void onCursorMove(int dir){}
        default void onBatchDelete(){}
        default void onKeyDownFeedback(){}
    }
    public Listener listener;
    public boolean dark=false, nine=false, english=false, shift=false;
    public int mode=0; //0 normal 1 symbol 2 number 3 calc 4 game
    public boolean symbol(){return mode==1;}
    private final List<RectF> rects=new ArrayList<>();
    private final List<String> codes=new ArrayList<>(), labels=new ArrayList<>();
    private int pressed=-1;
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private float downX,downY,lastX; private long downTime;
    private final StringBuilder swipePath=new StringBuilder();
    private boolean swiping=false, cursorSliding=false, batchDeleted=false;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private Runnable repeatDel;
    public KeyboardView(Context c){super(c);}
    private int bg(){return dark?0xFF17181C:0xFFECEEF3;}
    private int keyBg(boolean func){return dark?(func?0xFF26282F:0xFF33363F):(func?0xFFD9DDE6:0xFFFFFFFF);}
    private int fg(){return dark?0xFFF2F3F5:0xFF22242A;}
    private int accent(){return 0xFF3B7DFF;}
    protected void onMeasure(int w,int h){
        int width=MeasureSpec.getSize(w);
        float kh=width*0.115f;
        float scale=(mode==4)?0.78f:1f;
        setMeasuredDimension(width,(int)((kh*4+dp(14))*scale));
    }
    private float dp(float v){return v*getResources().getDisplayMetrics().density;}
    private void build(){
        rects.clear();codes.clear();labels.clear();
        float W=getWidth(),pad=dp(4),gap=dp(5);
        float kh=(getHeight()-dp(10))/4f;
        if(mode==1){
            String[] rows={"1234567890","@#¥%&*+-=","，。！？、；：",""};
            for(int r=0;r<3;r++){
                String row=rows[r]; float kw=(W-pad*2-gap*(row.length()-1))/row.length();
                for(int i=0;i<row.length();i++) add(pad+i*(kw+gap),dp(5)+r*kh,kw,kh-gap,""+row.charAt(i),""+row.charAt(i));
            }
            bottomRow(W,kh,pad,gap); return;
        }
        if(mode==2||mode==3){
            String[][] grid=mode==2?
              new String[][]{{"1","2","3","DEL"},{"4","5","6","，"},{"7","8","9","。"},{"ABC","0",".","ENTER"}}:
              new String[][]{{"7","8","9","÷","DEL"},{"4","5","6","×","C"},{"1","2","3","-","("},{"ABC","0",".","=","+"}};
            int cols=grid[0].length;
            float kw=(W-pad*2-gap*(cols-1))/cols;
            for(int r=0;r<4;r++)for(int c=0;c<cols;c++){
                String t=grid[r][c];
                String code=t.equals("DEL")?"DEL":t.equals("ENTER")?"ENTER":t.equals("ABC")?"ABC":(mode==3?"CALC:"+t:t);
                String label=t.equals("DEL")?"⌫":t.equals("ENTER")?"↵":t.equals("ABC")?"返回":t.equals("C")?"清空":t;
                add(pad+c*(kw+gap),dp(5)+r*kh,kw,kh-gap,code,label);
            }
            if(mode==3){
                // extra row buttons overlaid via bottom strip codes in last row already; add func keys row above? use long labels
            }
            return;
        }
        if(nine&&mode!=4){
            String[][] grid={{"1","2 ABC","3 DEF"},{"4 GHI","5 JKL","6 MNO"},{"7 PQRS","8 TUV","9 WXYZ"}};
            float colW=W*0.17f, midW=(W-colW*2-pad*2-gap*4)/3f;
            String[] left={"，","。","？"};
            for(int r=0;r<3;r++){
                float y=dp(5)+r*kh;
                add(pad,y,colW,kh-gap,left[r],left[r]);
                for(int c=0;c<3;c++){
                    String t=grid[r][c];
                    add(pad+colW+gap+c*(midW+gap),y,midW,kh-gap,"9:"+t.charAt(0),t);
                }
                if(r==0) add(W-pad-colW,y,colW,kh-gap,"DEL","⌫");
                if(r==1) add(W-pad-colW,y,colW,kh-gap,"CLEAR","重输");
                if(r==2) add(W-pad-colW,y,colW,kh-gap,"ENTER","↵");
            }
            bottomRow(W,kh,pad,gap); return;
        }
        String[] rows={"qwertyuiop","asdfghjkl","zxcvbnm"};
        for(int r=0;r<3;r++){
            String row=rows[r];
            float kw=(W-pad*2-gap*9)/10f;
            float x=pad+(10-row.length())*(kw+gap)/2f;
            if(r==2){ add(pad,dp(5)+2*kh,kw*1.4f,kh-gap,"SHIFT","⇧"); x=pad+kw*1.4f+gap; }
            for(int i=0;i<row.length();i++){
                String ch=""+row.charAt(i);
                add(x+i*(kw+gap),dp(5)+r*kh,kw,kh-gap,ch,shift?ch.toUpperCase():ch);
            }
            if(r==2) add(W-pad-kw*1.4f,dp(5)+2*kh,kw*1.4f,kh-gap,"DEL","⌫");
        }
        bottomRow(W,kh,pad,gap);
    }
    private void bottomRow(float W,float kh,float pad,float gap){
        float y=dp(5)+3*kh, h=kh-gap;
        float u=(W-pad*2-gap*6)/10f;
        float x=pad;
        String[][] keys=mode==1? new String[][]{{"ABC","返回","1.4"},{"SPACE","空格","4.2"},{"，","，","1"},{"。","。","1"},{"DEL","⌫","1.2"},{"ENTER","↵","1.2"}}
          : mode==4? new String[][]{{"GAME_EXIT","退出游戏","1.6"},{"SPACE","空格","3.4"},{"VOICE","🎤","1"},{"LANG",english?"EN":"中/英","1.3"},{"ENTER","发送","1.7"}}
          : new String[][]{{"SYM","符号","1.3"},{"LAYOUT",nine?"26键":"9键","1.2"},{"HAND","手写","1.1"},{"SPACE","空格","3.0"},{"VOICE","🎤","0.9"},{"LANG",english?"EN":"中/英","1.2"},{"ENTER","↵","1.3"}};
        for(String[] k:keys){
            float w=u*Float.parseFloat(k[2]);
            add(x,y,w,h,k[0],k[1]); x+=w+gap;
        }
    }
    private void add(float x,float y,float w,float h,String code,String label){
        rects.add(new RectF(x,y,x+w,y+h));codes.add(code);labels.add(label);
    }
    protected void onDraw(Canvas cv){
        build();
        cv.drawColor(bg());
        // swipe trail
        if(swiping&&swipePath.length()>1){
            p.setColor(accent());p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp(3));
            // trail points stored in trail list
            Path path=new Path();
            for(int i=0;i<trail.size();i++){PointF pt=trail.get(i);if(i==0)path.moveTo(pt.x,pt.y);else path.lineTo(pt.x,pt.y);}
            cv.drawPath(path,p);p.setStyle(Paint.Style.FILL);
        }
        for(int i=0;i<rects.size();i++){
            RectF r=rects.get(i); String code=codes.get(i);
            boolean func=code.length()>1&&!code.startsWith("9:");
            p.setColor(i==pressed?(dark?0xFF4A4E5A:0xFFC9D6F5):keyBg(func));
            if(code.equals("ENTER")) p.setColor(accent());
            cv.drawRoundRect(r,dp(7),dp(7),p);
            p.setColor(code.equals("ENTER")?0xFFFFFFFF:fg());
            String label=labels.get(i);
            p.setTextSize(label.length()>2?dp(13):(nine&&code.startsWith("9:")?dp(15):dp(19)));
            p.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm=p.getFontMetrics();
            cv.drawText(label,r.centerX(),r.centerY()-(fm.ascent+fm.descent)/2,p);
        }
    }
    private final List<PointF> trail=new ArrayList<>();
    private int idxAt(float x,float y){
        for(int i=0;i<rects.size();i++) if(rects.get(i).contains(x,y))return i;
        return -1;
    }
    public boolean onTouchEvent(MotionEvent e){
        float x=e.getX(),y=e.getY();
        int idx=idxAt(x,y);
        switch(e.getAction()){
            case MotionEvent.ACTION_DOWN:
                pressed=idx; downX=lastX=x; downY=y; downTime=System.currentTimeMillis();
                swiping=false; cursorSliding=false; batchDeleted=false;
                swipePath.setLength(0); trail.clear(); trail.add(new PointF(x,y));
                if(idx>=0&&codes.get(idx).length()==1&&Character.isLetter(codes.get(idx).charAt(0)))
                    swipePath.append(codes.get(idx));
                if(listener!=null)listener.onKeyDownFeedback();
                if(idx>=0&&codes.get(idx).equals("DEL")){
                    repeatDel=new Runnable(){public void run(){
                        if(listener!=null)listener.onKey("DEL");
                        handler.postDelayed(this,90);
                    }};
                    handler.postDelayed(repeatDel,450);
                }
                invalidate(); return true;
            case MotionEvent.ACTION_MOVE:{
                trail.add(new PointF(x,y));
                String downCode=pressed>=0?codes.get(pressed):"";
                if(downCode.equals("SPACE")&&Math.abs(x-downX)>dp(14)){
                    cursorSliding=true;
                    if(Math.abs(x-lastX)>=dp(16)){
                        if(listener!=null)listener.onCursorMove(x>lastX?1:-1);
                        lastX=x;
                    }
                    return true;
                }
                if(downCode.equals("DEL")&&downX-x>dp(56)&&!batchDeleted){
                    batchDeleted=true; stopRepeat();
                    if(listener!=null)listener.onBatchDelete();
                    return true;
                }
                if(mode==0&&!nine&&idx>=0&&codes.get(idx).length()==1&&Character.isLetter(codes.get(idx).charAt(0))){
                    char ch=codes.get(idx).charAt(0);
                    if(swipePath.length()==0||swipePath.charAt(swipePath.length()-1)!=ch){
                        swipePath.append(ch);
                        if(swipePath.length()>=3&&Math.hypot(x-downX,y-downY)>dp(46))swiping=true;
                    }
                }
                if(!swiping&&idx!=pressed){pressed=idx;}
                invalidate(); return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                stopRepeat();
                if(e.getAction()==MotionEvent.ACTION_UP&&listener!=null){
                    if(swiping&&swipePath.length()>=3) listener.onSwipe(swipePath.toString());
                    else if(cursorSliding||batchDeleted){/* gesture consumed */}
                    else if(pressed>=0&&idx==pressed){
                        // long-press delete already repeated; avoid extra single delete after repeat fired
                        if(!(codes.get(pressed).equals("DEL")&&System.currentTimeMillis()-downTime>450))
                            listener.onKey(codes.get(pressed));
                    }
                }
                pressed=-1; swiping=false; trail.clear(); invalidate(); return true;
        }
        return super.onTouchEvent(e);
    }
    private void stopRepeat(){if(repeatDel!=null){handler.removeCallbacks(repeatDel);repeatDel=null;}}
}
