package com.zwx.ime;
import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import java.util.*;

/** Baidu-classic-style keyboard drawn from scratch (own artwork, classic layout metrics).
 *  9-key: left punctuation column (, . ? !), centre 3x3 letters with a tiny muted
 *  digit in the top-right corner (long-press = digit), right column delete/clear/enter
 *  (enter spans last row + bottom row). Bottom: 符号 | 123 | 空格 | 中/英 | 换行.
 *  26-key: qwerty rows (tiny muted digit corner on top row, long-press = digit),
 *  shift/delete on row 3, same Baidu bottom row. Digits live on the separate 123 pad.
 *  Gestures: swipe typing (26-key), space cursor slide, long-press space = voice,
 *  delete long-press repeat + left-swipe batch delete. Font forced sans-serif.
 *  v2.2 long-press popup (Baidu style): long-press a 9-key / letter key and a rounded
 *  popup appears above-left of the key with digit+lower/upper letters (9-key) or digit+toned
 *  pinyin/symbols (26-key). The digit sits at the right end nearest the finger and
 *  is highlighted by default; slide left to move through the symbols, slide right
 *  to come back, release to commit the highlighted item, slide down to cancel. */
public class KeyboardView extends View{
    public interface Listener{
        void onKey(String code);
        default void onSwipe(String letters){}
        default void onCursorMove(int dir){}
        default void onBatchDelete(){}
        default void onKeyDownFeedback(){}
        default void onCandidate(int index){}
        /** Long-press on a candidate: governance menu （置顶/减少推荐/
         *  删除学习记录）, local learning data only (v2.7.36). */
        default void onCandidateLongPress(int index){}
        default void onTool(String act){}
        default void onExpand(){}
        default void onSyllable(int index){}
        default void onSyllableOption(String opt){}
        /** Tap on the pinyin line: letter-level cursor position. */
        default void onPinyinCursor(int letterPos){}
        /** Tap on an already-picked segment in the pinyin line
         *  (dark block): revert it back to pinyin to re-pick. */
        default void onPickedSegment(int index){}
    }
    public Listener listener;
    public Skin skin=Skin.LIGHT;
    public boolean dark=false, nine=false, english=false, shift=false;
    // English caps: 0=lower, 1=temporary upper (one letter, then
    // auto back to lower), 2=caps lock (stays upper until tapped
    // again). Tap shift once=1, double-tap=2, tap while locked=0.
    public int shiftState=0; private long lastShiftTap=0;
    public void tapShift(){
        long now=System.currentTimeMillis();
        if(shiftState==2)shiftState=0;
        else if(shiftState==1&&now-lastShiftTap<450)shiftState=2;
        else shiftState=shiftState==1?0:1;
        lastShiftTap=now; shift=shiftState>0; invalidate();
    }
    /** After committing a letter: temporary caps auto-reverts. */
    public void letterCommitted(){
        if(shiftState==1){shiftState=0;shift=false;invalidate();}
    }
    /** Effective layout: 9-key is a Chinese-pinyin layout. Switching
     *  to English always shows the 26-key English keyboard (even when
     *  the Chinese layout preference is 9-key); switching back to
     *  Chinese restores the 9-key layout. The `nine` preference
     *  itself is untouched by language switching. */
    public boolean effectiveNine(){return nine&&!english&&inputKind==0;}
    public int inputKind=0; //0 pinyin 1 wubi 2 stroke
    public boolean assocOn=true; // 智能联想 toggle, state shown on the key
    public boolean englishAssoc=false; // abc toggle: English word association, persisted via Prefs (default off = letter by letter)
    // Editor action of the current input field (EditorInfo.imeOptions
    // & IME_MASK_ACTION; 0 when IME_FLAG_NO_ENTER_ACTION / multiline).
    // Bottom-right key follows it: search field -> blue 搜索，
    // send -> 发送， go -> 前往， next/done -> 下一步/完成，
    // plain field -> 换行 (screenshot behaviour).
    public int imeAction=0;
    public boolean actionKey(){return imeAction>=EditorInfo.IME_ACTION_GO&&imeAction<=EditorInfo.IME_ACTION_PREVIOUS;}
    public String enterLabel(){
        switch(imeAction){
            case EditorInfo.IME_ACTION_SEARCH:return "搜索";
            case EditorInfo.IME_ACTION_SEND:return "发送";
            case EditorInfo.IME_ACTION_GO:return "前往";
            case EditorInfo.IME_ACTION_NEXT:return "下一步";
            case EditorInfo.IME_ACTION_DONE:return "完成";
            case EditorInfo.IME_ACTION_PREVIOUS:return "上一步";
            default:return "换行";
        }
    }
    public float heightScale=1f;
    public float fontScale=1f; // user font-size setting
    private float fs(float v){return dp(v)*fontScale;} // user keyboard-height setting (0.7-1.4)
    public int mode=0; //0 normal 1 symbol 2 number 3 calc 4 game
    public boolean symbol(){return mode==1;}
    private final List<RectF> rects=new ArrayList<>();
    private final List<String> codes=new ArrayList<>(), labels=new ArrayList<>(), subs=new ArrayList<>();
    private int pressed=-1;
    private final TouchLogic.Tracker tracker=new TouchLogic.Tracker(); // per-pointer regions (v2.7.16)
    private int downIdx=-1; // key where finger landed; drift never changes it
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private float downX,downY,lastX; private long downTime;
    private final StringBuilder swipePath=new StringBuilder();
    private boolean swiping=false, cursorSliding=false, batchDeleted=false, longFired=false;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private Runnable repeatDel, longPress, enterTick;
    private final TouchLogic.EnterHold enterHold=new TouchLogic.EnterHold();
    private boolean enterCancelled=false;
    private boolean repeatDelFired=false; // long-press delete in progress
    private boolean voiceHold=false; // space long-press voice recording in progress
    // Symbol keyboard (screenshot layout): left category column
    // （最近/中文/英文/表情/网络， selected highlighted), right symbol
    // grid 5 per row (vertical scroll), bottom 返回（blue)+空格/锁+删除.
    // 锁 on = stay on symbol keyboard after picking; off = return to
    // letters after one symbol. 最近 = recently used symbols.
    public int symCat=1; public boolean symLock=false;
    private float symScroll=0; private RectF symGridRect=null;
    private boolean symTouch=false,symDragged=false; private float symDownY=0,symDownScroll=0;
    private int symDownIdx=-1;
    private List<String> recentSymbols(){
        String v=getContext().getSharedPreferences("ime",0).getString("recentSymbols","");
        List<String> out=new ArrayList<>();
        if(v!=null&&!v.isEmpty())for(String t:v.split("\u0001"))if(!t.isEmpty())out.add(t);
        return out;
    }
    private void noteRecentSymbol(String sym){
        List<String> r=recentSymbols();r.remove(sym);r.add(0,sym);
        while(r.size()>30)r.remove(r.size()-1);
        getContext().getSharedPreferences("ime",0).edit()
            .putString("recentSymbols",String.join("\u0001",r)).apply();
    }
    private List<String> symItems(){
        if(symCat==0){List<String> r=recentSymbols();
            return r.isEmpty()?Arrays.asList("，","。","？","！","、","；","：","“","”","（","）","…","—","·","～"):r;}
        String set=Symbols.SETS[symCat];
        if(Symbols.TOKEN[symCat])return Arrays.asList(set.split("\\|"));
        List<String> out=new ArrayList<>();
        set.codePoints().forEach(cp->out.add(new String(Character.toChars(cp))));
        return out;
    }
    private float catScroll=0; private RectF catColRect=null;
    private boolean catTouch=false,catDragged=false; private float catDownY=0,catDownScroll=0;
    private int catDownIdx=-1;
    private final List<PointF> trail=new ArrayList<>();
    // v2.2 long-press popup state; popupItems[0] is the default (digit), drawn at
    // the right end nearest the finger, symbols extend to its left.
    private String[] popupItems=null;
    private int popupSel=-1;           // index into popupItems, -1 = cancelled
    private RectF popupAnchor=null;    // the long-pressed key
    private boolean popupActive(){return popupItems!=null;}
    /** 9-key digit -> digit + lower/upper letters of that key (no symbols).
     *  Slide to select, release to commit. */
    private static final String[][] NINE_POPUP={
        {"1","@","#","'"},                   // 1 (@# key): digit + @ # + ' syllable separator (xi'an)
        {"2","a","b","c","A","B","C"},       // 2 ABC
        {"3","d","e","f","D","E","F"},       // 3 DEF
        {"4","g","h","i","G","H","I"},       // 4 GHI
        {"5","j","k","l","J","K","L"},       // 5 JKL
        {"6","m","n","o","M","N","O"},       // 6 MNO
        {"7","p","q","r","s","P","Q","R","S"}, // 7 PQRS
        {"8","t","u","v","T","U","V"},       // 8 TUV
        {"9","w","x","y","z","W","X","Y","Z"}, // 9 WXYZ
    };
    /** 26-key letter -> digit (top row) + toned pinyin / symbols. */
    private static String[] letterPopup(char ch){
        switch(ch){
            case 'q':return new String[]{"1","!"};
            case 'w':return new String[]{"2","@"};
            case 'e':return new String[]{"3","#","ē","é","ě","è"};
            case 'r':return new String[]{"4","￥","$"};
            case 't':return new String[]{"5","%"};
            case 'y':return new String[]{"6","^","ÿ"};
            case 'u':return new String[]{"7","&","ū","ú","ǔ","ù","ü"};
            case 'i':return new String[]{"8","*","ī","í","ǐ","ì"};
            case 'o':return new String[]{"9","(","ō","ó","ǒ","ò"};
            case 'p':return new String[]{"0",")"};
            case 'a':return new String[]{"ā","á","ǎ","à","@"};
            case 's':return new String[]{"$","§","ß"};
            case 'd':return new String[]{"#","°"};
            case 'f':return new String[]{"￥","£"};
            case 'g':return new String[]{"%","‰"};
            case 'h':return new String[]{"^","~"};
            case 'j':return new String[]{"&","_","-"};
            case 'k':return new String[]{"*","+"};
            case 'l':return new String[]{"=","|","\\"};
            case 'z':return new String[]{"¥","€"};
            case 'x':return new String[]{"×","÷"};
            case 'c':return new String[]{"©","¢"};
            case 'v':return new String[]{"ǖ","ǘ","ǚ","ǜ","ü"};
            case 'b':return new String[]{"•","·"};
            case 'n':return new String[]{"ñ","ń","ň","ǹ"};
            case 'm':return new String[]{"㎡","µ"};
            default:return null;
        }
    }
    /** Popup items for a key code, or null if the key has no long-press popup. */
    private String[] popupFor(String code){
        if(mode!=0)return null;
        if(code.startsWith("9:")){
            int d=code.charAt(2)-'1';
            return (d>=0&&d<NINE_POPUP.length)?NINE_POPUP[d]:null;
        }
        if(code.equals("SYM")&&effectiveNine())return NINE_POPUP[0];
        // 26-key key right of space: tap = . (default), long-press
        // popup slide to , then ' syllable separator (xi'an vs xian)
        if(code.equals("PERIOD"))return new String[]{".",",","'"};
        if(code.length()==1&&Character.isLetter(code.charAt(0)))return letterPopup(code.charAt(0));
        return null;
    }
    // ---- top strip: candidate row + always-visible toolbar, drawn on the
    // same canvas as the keys. (Previously separate TextViews above the
    // keyboard; on the user's HyperOS phone they rendered blank/invisible,
    // hiding pinyin, candidates and the 9/26-key switch. Canvas drawing
    // uses the exact path that renders the keys, so it cannot vanish.)
    private String compText="";
    // Pinyin-line edit mode (v2.7.26): tap the small pinyin row ->
    // it enlarges to normal candidate size with a letter cursor;
    // tap anywhere in it to move the cursor; typing inserts there,
    // delete removes the letter before it. pyCursor is a LETTER
    // index (separators excluded). Bounds/row bottom are recorded
    // during drawTop for tap hit-testing.
    private boolean pyEdit=false;
    private int pyCursor=-1;
    private float[] pyBounds=null;
    private float pyRowBottom=0;
    public void setPinyinEdit(boolean on,int cursor){
        pyEdit=on;pyCursor=cursor;invalidate();
    }
    public boolean pinyinEdit(){return pyEdit;}
    private List<String> topCands=new ArrayList<>();
    private boolean handTop=false;
    private float candScrollX=0;
    private final List<RectF> candRects=new ArrayList<>();
    private final List<RectF> sylRects=new ArrayList<>();
    private int selectedSyl=-1;
    private List<String> leftOptions=new ArrayList<>();
    private String leftOptCurrent=null; // syllable being typed/selected, highlighted in the column
    // Left syllable column: FIXED 4 visible cells (same geometry as the
    // punctuation column) no matter how many options exist; extra
    // options scroll inside the column (press any item and slide
    // up/down; a light tap selects, sliding never selects). v2.3.1
    // squeezed 2-8 options into the column height, so cell size and
    // count jumped around while typing.
    private float leftScroll=0;          // px scrolled inside the column (syllable mode)
    // Punctuation mode (idle, no syllable options): same fixed-4-cell
    // column, first four are the common ，。？！, slide up/down to
    // scroll in more symbols; light tap commits, sliding never does.
    // Scroll position is kept separately so typing (syllable mode)
    // never disturbs where the symbol list was left, and vice versa.
    private static final String[] LEFT_SYMBOLS={
        "，","。","？","！","、","；","：","“","”","‘","’","（","）",
        "《","》","…","—","·","@","#","¥","%","&","*","+","-","=",
        "/","\\","|","~","^","_","<",">","[","]","{","}","$","€","£","°","℃"};
    private float punctScroll=0;
    private RectF leftColRect=null;      // column bounds from last build()
    private float leftItemH=0,leftStride=0;
    private boolean leftTouch=false,leftDragged=false,leftTouchPunct=false;
    private List<String> leftTouchItems=null; // snapshot at DOWN; mid-touch refresh can't retarget
    private float leftDownY=0,leftDownScroll=0;
    private int leftDownIdx=-1,leftPressedIdx=-1;
    private boolean leftPunct(){return leftOptions.isEmpty();}
    private int leftCount(){return leftPunct()?LEFT_SYMBOLS.length:leftOptions.size();}
    private String leftItem(int i){return leftPunct()?LEFT_SYMBOLS[i]:leftOptions.get(i);}
    private float curLeftScroll(){return leftPunct()?punctScroll:leftScroll;}
    private void setCurLeftScroll(float v){if(leftPunct())punctScroll=v;else leftScroll=v;}
    public void setLeftOptions(List<String> opts){
        List<String> next=opts==null?new ArrayList<>():new ArrayList<>(opts);
        if(!next.equals(leftOptions)){
            // returning to the symbol column after typing pinyin:
            // always back to the start (，。？！ on top), never left
            // wherever it was scrolled to before typing
            if(next.isEmpty()&&!leftOptions.isEmpty())punctScroll=0;
            leftOptions=next;leftScroll=0;leftPressedIdx=-1;
        }
        invalidate();
    }
    /** Symbol column back to its first four (，。？！). */
    public void resetPunctScroll(){punctScroll=0;invalidate();}
    public void setLeftOptCurrent(String cur){leftOptCurrent=cur;invalidate();}
    public void setSelectedSyl(int i){selectedSyl=i;invalidate();}
    // pick-again: the re-opened segment's pinyin in the pinyin line
    // gets a contrasting (orange) highlight, distinct from the blue
    // selected-syllable pill and from normal composing pinyin
    private boolean compHighlightAll=false;
    public void setCompHighlightAll(boolean on){compHighlightAll=on;invalidate();}
    // Held picked segments (v2.7.30, held model v2.7.32): while
    // the rest of the sentence still composes, picked words stay
    // in the pinyin line where their pinyin was, EVERY one in a
    // DARK square block = picked but not yet in the input box,
    // tappable to revert to pinyin and re-pick.
    private List<String> pickedSegs=new ArrayList<>();
    private final List<RectF> pickedRects=new ArrayList<>();
    public void setPickedSegments(List<String> segs){
        pickedSegs=segs==null?new ArrayList<>():new ArrayList<>(segs);
        invalidate();
    }
    /** Draw picked segments at the left of the pinyin row,
     *  returns x where the remaining pinyin starts. */
    private float drawPickedSegs(Canvas cv,float S,float rowBottom,float textSize){
        pickedRects.clear();
        if(pickedSegs.isEmpty())return dp(6);
        p.setTextSize(textSize);p.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm=p.getFontMetrics();
        float sx=dp(6);
        for(int i=0;i<pickedSegs.size();i++){
            String t=pickedSegs.get(i);
            float w=p.measureText(t)+dp(10);
            RectF r=new RectF(sx,dp(1*S),sx+w,rowBottom-dp(1*S));
            pickedRects.add(r);
            // dark square block around every held picked word
            p.setColor(skin.dark?0xFF4B5563:0xFF374151);
            cv.drawRoundRect(r,dp(4),dp(4),p);
            p.setColor(0xFFFFFFFF);
            cv.drawText(t,r.centerX(),rowBottom/2-(fm.ascent+fm.descent)/2,p);
            sx+=w+dp(2);
        }
        return sx;
    }
        private RectF expandRect=null, layoutRect=null, gearRect=null;
    // v2.7.22 idle toolbar: the reserved 26dp pinyin row (fixed
    // height, anti-relayout) shows tool shortcuts when not composing
    // instead of blank space; composing swaps it back to pinyin.
    private static final String[][] IDLE_TOOLS={
        {"手写","HAND"},{"语音","VOICE"},{"剪贴板","CLIP"},{"常用语","PHRASE"},
        {"表情","EMOJI"},{"计算","CALC"},{"游戏","GAME"}};
    private final List<RectF> toolRects=new ArrayList<>();
    private final List<Integer> sylRectIdx=new ArrayList<>();
    private float candContentW=0;
    private int topTouch=0; //0 none 1 candidate row 2 toolbar
    private float topDownX, topDownY, topDownScroll; private boolean topDragged;
    private Runnable topLongPress; private boolean topLongFired;
    private int topDownCandIdx=-1;
    private void cancelTopLong(){
        if(topLongPress!=null){handler.removeCallbacks(topLongPress);topLongPress=null;}}
    // Dynamic top strip (v2.5.4 field feedback): the bubble/candidate
    // area above the keys is dead space when not typing, so it is
    // REMOVED (keyboard shrinks, keys move up) and only appears while
    // composing pinyin. Idle with association candidates shows just
    // the candidate row; idle with nothing shows only the toolbar
    // (hide/layout/height etc. must stay reachable).
    private boolean bubbleVisible(){return !compText.isEmpty();}
    /** Keys start: FIXED 56dp strip in BOTH states (v2.7.24).
     *  Key rows never move/resize idle vs typing; only strip
     *  content changes. Height % scales the whole layout. */
    private float layoutScale(){return ((mode==4)?0.8f:1f)*KeyboardGeometry.clampScale(heightScale);}
    private float keysTopDp(){return KeyboardGeometry.keysTopDp(layoutScale(),!compText.isEmpty());}
    private float toolScrollX=0;
    private boolean candVisible(){return true;} // candidate row always present (layout switch + ✕/⌄ on right)
    public float topHeightDp(){return KeyboardGeometry.topHeightDp(layoutScale());} // FIXED strip both states (v2.7.24): typing pinyin20+cand36, idle toolbar36 centred; keys identical, no resize:
    // toggling height on composing start/end resized the IME window,
    // forcing host-app relayout (WebView/RN hosts like Muse stalled
    // 1-2s and could restartInput mid-typing, 2026-12-17 v2.7.18)
    private void relayoutIfTopChanged(float before){
        if(Math.abs(topHeightDp()-before)>0.5f)requestLayout();
        invalidate();
    }
    public void setCompText(String t){
        compText=t==null?"":t;
        if(compText.isEmpty()){pyEdit=false;pyCursor=-1;}
        else if(pyEdit)pyCursor=PinyinEdit.clampPos(pyCursor,PinyinEdit.letterCount(compText));
        invalidate();
    }
    private float[] candWidths=null; // measured once per candidate list, not per frame
    public void setCandidates(String comp,List<String> cands,boolean hand){
        compText=comp==null?"":comp; topCands=cands==null?new ArrayList<>():new ArrayList<>(cands); handTop=hand;
        if(compText.isEmpty()){pyEdit=false;pyCursor=-1;}
        else if(pyEdit)pyCursor=PinyinEdit.clampPos(pyCursor,PinyinEdit.letterCount(compText));
        candScrollX=0;
        candWidths=new float[topCands.size()];
        float total=0;
        for(int i=0;i<topCands.size();i++){
            p.setTextSize(fs(19));
            p.setTypeface(i==0?Fonts.boldPeek(getContext()):Fonts.peek(getContext()));
            candWidths[i]=p.measureText(topCands.get(i))+dp(28);
            total+=candWidths[i];
        }
        candContentW=total;
        invalidate();
    }
    public KeyboardView(Context c){super(c);p.setTypeface(Fonts.peek(c));
        symLock=c.getSharedPreferences("ime",0).getBoolean("symLock",false);
        englishAssoc=Prefs.englishAssoc(c);}
    /** Clear transient touch/popup state (used on 9/26 layout switch so a
     *  stale pressed index/popup from the old layout can never be drawn
     *  or committed against the new key list). */
    public void resetTouchState(){
        pressed=-1;downIdx=-1;swiping=false;cursorSliding=false;batchDeleted=false;longFired=false;
        popupItems=null;popupSel=-1;popupAnchor=null;
        topTouch=0;topDragged=false;candScrollX=0;cancelTopLong();topLongFired=false;
        leftTouch=false;leftDragged=false;leftPressedIdx=-1;leftDownIdx=-1;leftTouchItems=null;
        swipePath.setLength(0);trail.clear();tracker.clear();
        stopRepeat();stopLong();
    }
    private int bg(){return skin.bg;}
    private int keyBg(boolean func){return func?skin.func:skin.key;}
    private int fg(){return skin.fg;}
    private int muted(){return skin.muted;}
    private int accent(){return skin.accent;}
    protected void onMeasure(int w,int h){
        int width=MeasureSpec.getSize(w);
        float kh=width*0.122f;
        float scale=layoutScale();
        setMeasuredDimension(width,(int)((kh*4+dp(16)+dp(KeyboardGeometry.TOP_DP))*scale));
    }
    private float dp(float v){return v*getResources().getDisplayMetrics().density;}
    private void build(){
        rects.clear();codes.clear();labels.clear();subs.clear();
        float W=getWidth(),pad=dp(6),gap=dp(6);
        float kh=(getHeight()-dp(keysTopDp())-dp(12))/4f;
        if(mode==1){
            float top=dp(keysTopDp())+dp(6);
            float catW=(W-pad*2)*0.18f;
            float gridX=pad+catW+gap, gridW=W-pad-gridX;
            float gridH=kh*3-gap;
            // left category column (27 categories), selected
            // highlighted,上下滑滚动 (5 visible)
            float catH=(gridH-gap*4)/5f;
            catColRect=new RectF(pad,top,pad+catW,top+gridH);
            float catMax=Math.max(0,Symbols.CATS.length*(catH+gap)-gap-gridH);
            catScroll=Math.max(0,Math.min(catMax,catScroll));
            for(int i=0;i<Symbols.CATS.length;i++){
                float y=top+i*(catH+gap)-catScroll;
                if(y+catH<top||y>top+gridH)continue;
                add(pad,y,catW,catH,"SYMCAT:"+i,Symbols.CATS[i],"");
            }
            // right symbol grid, 5 per row, vertical scroll
            symGridRect=new RectF(gridX,top,gridX+gridW,top+gridH);
            List<String> items=symItems();
            float cellW=(gridW-gap*4)/5f, cellH=(gridH-gap*3)/4f; // 4 rows visible: more symbols per page
            int rows=(items.size()+4)/5;
            float maxScroll=Math.max(0,rows*(cellH+gap)-gap-gridH);
            symScroll=Math.max(0,Math.min(maxScroll,symScroll));
            for(int i=0;i<items.size();i++){
                int r=i/5,c=i%5;
                float y=top+r*(cellH+gap)-symScroll;
                if(y+cellH<top||y>top+gridH)continue;
                String sym=items.get(i);
                add(gridX+c*(cellW+gap),y,cellW,cellH,"SYMTOK:"+sym,sym,"");
            }
            // bottom: 返回（blue) | 空格 | 锁 | 删除
            float by=top+3*kh, bh=kh-gap;
            float u=(W-pad*2-gap*3)/10f, x=pad;
            add(x,by,u*2.2f,bh,"ABC","返回","");x+=u*2.2f+gap;
            add(x,by,u*4.6f,bh,"SPACE","空格","");x+=u*4.6f+gap;
            add(x,by,u*1.4f,bh,"SYMLOCK","锁定",symLock?"开":"关");x+=u*1.4f+gap;
            add(x,by,u*1.8f,bh,"DEL","⌫","");
            return;
        }
        if(mode==2){
            // Number keyboard (screenshot): left + - × / column,
            // centre 1-9, right 删除/@/./换行， bottom 符号/返回/0/空格/换行
            String[][] grid={{"1","2","3","DEL"},
                             {"4","5","6","@"},
                             {"7","8","9","."}};
            float kw=(W-pad*2-gap*4)/5f;
            // left symbol column: exactly 4 cells (+ - × /), the
            // 3-row height split into 4 equal parts
            String[] ops={"+","-","×","/"};
            float colH=kh*3-gap, opH=(colH-gap*3)/4f;
            for(int i=0;i<4;i++)
                add(pad,dp(keysTopDp())+dp(6)+i*(opH+gap),kw,opH,ops[i],ops[i],"");
            for(int r=0;r<3;r++)for(int c=0;c<4;c++){
                String t=grid[r][c];
                add(pad+(c+1)*(kw+gap),dp(keysTopDp())+dp(6)+r*kh,kw,kh-gap,
                    t.equals("DEL")?"DEL":t,t.equals("DEL")?"⌫":t,"");
            }
            float by=dp(keysTopDp())+dp(6)+3*kh, bh=kh-gap;
            float u=(W-pad*2-gap*4)/10f, x=pad;
            String[][] bot={{"SYM","符号","1.6"},{"ABC","返回","1.6"},
                            {"0","0","1.8"},{"SPACE","空格","2.6"},{"ENTER",enterLabel(),"2.4"}};
            for(String[] k:bot){float w=u*Float.parseFloat(k[2]);
                add(x,by,w,bh,k[0],k[1],"");x+=w+gap;}
            return;
        }
        if(mode==3){
            String[][] grid={{"7","8","9","÷","DEL"},{"4","5","6","×","C"},{"1","2","3","-","("},{"ABC","0",".","=","+"}};
            float kw=(W-pad*2-gap*4)/5f;
            for(int r=0;r<4;r++)for(int c=0;c<5;c++){
                String t=grid[r][c];
                String code=t.equals("DEL")?"DEL":t.equals("ABC")?"ABC":"CALC:"+t;
                String label=t.equals("DEL")?"⌫":t.equals("ABC")?"返回":t.equals("C")?"清空":t;
                add(pad+c*(kw+gap),dp(keysTopDp())+dp(6)+r*kh,kw,kh-gap,code,label,"");
            }
            return;
        }
        if(effectiveNine()&&mode!=4){
            // Baidu 9-key: left punctuation column / centre 3x3 / right func column
            float sideW=(W-pad*2-gap*4)*0.165f;
            float midW=(W-pad*2-gap*4-sideW*2)/3f;
            // left column: punctuation when idle; while composing it
            // follows typing and shows the current syllable's tappable
            // pinyin options (da/ta/fa...), or a tapped syllable's
            // options, so a wrong syllable is fixed by tapping
            float pgap=gap*0.7f;
            {
                // One column, two modes, identical geometry: syllable
                // options while composing, scrollable symbols when idle
                // (first four = ，。？！). Always exactly 4 cells tall.
                float colTop=dp(keysTopDp())+dp(6), colH=kh*3-gap;
                float ph=(colH-pgap*3)/4f;
                leftColRect=new RectF(pad,colTop,pad+sideW,colTop+colH);
                leftItemH=ph; leftStride=ph+pgap;
                int count=leftCount();
                float maxScroll=Math.max(0,count*leftStride-pgap-colH);
                float scroll=Math.max(0,Math.min(maxScroll,curLeftScroll()));
                setCurLeftScroll(scroll);
                for(int i=0;i<count;i++){
                    float y=colTop+i*leftStride-scroll;
                    if(y+ph<colTop||y>colTop+colH)continue; // outside the 4-cell window
                    String item=leftItem(i);
                    add(pad,y,sideW,ph,(leftPunct()?"LEFTSYM:":"SYLOPT:")+i+":"+item,item,"");
                }
                // fewer than 4 options: blank filler cells keep the
                // column geometry fixed instead of stretching cells
                for(int i=count;i<4;i++)
                    add(pad,colTop+i*leftStride,sideW,ph,"SYLOPT_EMPTY","","");
            }
            String[][] letters={{"@#","ABC","DEF"},{"GHI","JKL","MNO"},{"PQRS","TUV","WXYZ"}};
            for(int r=0;r<3;r++)for(int c=0;c<3;c++){
                int digit=r*3+c+1;
                float x=pad+sideW+gap+c*(midW+gap), y=dp(keysTopDp())+dp(6)+r*kh;
                if(r==0&&c==0) add(x,y,midW,kh-gap,"SYM","@#","1");
                else add(x,y,midW,kh-gap,"9:"+digit,letters[r][c],""+digit);
            }
            float rx=W-pad-sideW;
            // right column (Baidu screenshot): 删除 / 清空 / tall
            // 换行·搜索 spanning row 3 + bottom row, same width as
            // the column above it; bottom row stops left of it, so
            // 中/英 sits bottom-row right of 空格， left of 搜索.
            add(rx,dp(keysTopDp())+dp(6),sideW,kh-gap,"DEL","⌫","");
            add(rx,dp(keysTopDp())+dp(6)+kh,sideW,kh-gap,"CLEAR","清空","");
            add(rx,dp(keysTopDp())+dp(6)+2*kh,sideW,2*kh-gap,"ENTER",enterLabel(),"");
            bottomRow(W,kh,pad,gap,sideW);
            return;
        }
        if(inputKind==2&&mode==0&&!english){
            // Stroke input: 5 big keys 横1 竖2 撇3 捺4 折5 + delete/clear/enter
            String[][] sk={{"1","一 横"},{"2","丨 竖"},{"3","丿 撇"},{"4","丶 捺"},{"5","乙 折"}};
            float kw=(W-pad*2-gap*4)/5f;
            for(int r=0;r<2;r++)for(int c=0;c<5;c++){
                if(r==0){add(pad+c*(kw+gap),dp(keysTopDp())+dp(6),kw,kh*1.6f-gap,"STROKE:"+sk[c][0],sk[c][1],"");}
            }
            float y2=dp(keysTopDp())+dp(6)+kh*1.6f;
            add(pad,y2,kw*2+gap,kh*1.4f-gap,"DEL","⌫ 删除","");
            add(pad+2*(kw+gap),y2,kw*2+gap,kh*1.4f-gap,"CLEAR","清空","");
            add(pad+4*(kw+gap),y2,kw,kh*1.4f-gap,"ENTER",enterLabel(),"");
            bottomRow(W,kh,pad,gap,0);
            return;
        }
        // 26-key, Baidu classic distribution
        String[] rows={"qwertyuiop","asdfghjkl","zxcvbnm"};
        String digits="1234567890";
        float kw=(W-pad*2-gap*9)/10f;
        for(int r=0;r<3;r++){
            String row=rows[r];
            float x=pad+(10-row.length())*(kw+gap)/2f;
            if(r==2){
                float sw=(W-pad*2-gap*8-kw*7)/2f;
                add(pad,dp(keysTopDp())+dp(6)+2*kh,sw,kh-gap,"SHIFT",shiftState==2?"⇪":"⇧",shiftState==2?"锁":shiftState==1?"大写":"");
                x=pad+sw+gap;
                for(int i=0;i<row.length();i++){
                    String ch=""+row.charAt(i);
                    add(x+i*(kw+gap),dp(keysTopDp())+dp(6)+r*kh,kw,kh-gap,ch,shift?ch.toUpperCase():ch,"");
                }
                add(W-pad-sw,dp(keysTopDp())+dp(6)+2*kh,sw,kh-gap,"DEL","⌫","");
            }else{
                for(int i=0;i<row.length();i++){
                    String ch=""+row.charAt(i);
                    add(x+i*(kw+gap),dp(keysTopDp())+dp(6)+r*kh,kw,kh-gap,ch,shift?ch.toUpperCase():ch,
                        r==0?""+digits.charAt(i):"");
                }
            }
        }
        bottomRow(W,kh,pad,gap,0);
    }
    /** Baidu bottom row: 符号 | 123 | 空格(English) | 中/英 | 换行.
     *  In 9-key the enter key already occupies the right column (sideW>0). */
    private void bottomRow(float W,float kh,float pad,float gap,float sideW){
        float y=dp(keysTopDp())+dp(6)+3*kh, h=kh-gap;
        if(mode==4){
            float u=(W-pad*2-gap*4)/10f, x=pad;
            String[][] keys={{"GAME_EXIT","退出游戏","1.8"},{"SPACE","空格","3.6"},{"VOICE","语音","1.1"},{"LANG",english?"EN":"中/英","1.4"},{"ENTER","发送","2.1"}};
            for(String[] k:keys){float w=u*Float.parseFloat(k[2]);add(x,y,w,h,k[0],k[1],"");x+=w+gap;}
            return;
        }
        float avail=W-pad*2-(sideW>0?sideW+gap:0);
        float x=pad;
        String spaceLabel=english?"English":"空格"; // it IS the space key: label it 空格, never 拼音
        // 9-key bottom row (Baidu screenshot): 符号 | 123 | 空格（麦克风）| 中/英,
        // tall 换行/搜索 in the right column. No ' separator key taking
        // space left of 空格: separator lives in long-press popups
        // (9-key: long-press @#; 26-key: long-press the . key).
        String[][] keys=mode==1?
            new String[][]{{"ABC","返回","1.6"},{"123","123","1.5"},{"SPACE",spaceLabel,"3.6"},{"，","，","1"},{"。","。","1"},{"ENTER",enterLabel(),"1.3"}}:
            effectiveNine()?
            new String[][]{{"SYM","符号","1.9"},{"123","123","1.9"},{"SPACE",spaceLabel,"3.2"},{"LANG","中/英","1.8"}}:
            english?
            // English 26 bottom (Baidu screenshot): 符/123/abc/空格（麦克风）/./中英/换行
            // abc toggles English word association (underline = on)
            new String[][]{{"SYM","符","1.1"},{"123","123","1.2"},{"ABCASSOC","abc","1.2"},{"SPACE",spaceLabel,"3.3"},{"PERIOD",".","0.9"},{"LANG","中/英","1.2"},{"ENTER",enterLabel(),"1.1"}}:
            // Chinese 26 bottom (Baidu): 符号/123/空格（麦克风）/./中英/换行
            new String[][]{{"SYM","符号","1.6"},{"123","123","1.5"},{"SPACE",spaceLabel,"3.2"},{"PERIOD",".","0.9"},{"LANG","中/英","1.5"},{"ENTER",enterLabel(),"1.5"}};
        // unit from actual key count + weights: the old fixed
        // (avail-4 gaps)/10 pushed the 7-key English row past the
        // right screen edge (enter key clipped, left side slack)
        double wsum=0;int nkeys=0;
        for(String[] k:keys){if(sideW>0&&k[0].equals("ENTER"))continue;wsum+=Float.parseFloat(k[2]);nkeys++;}
        float u=(float)((avail-gap*Math.max(0,nkeys-1))/wsum);
        for(String[] k:keys){
            if(sideW>0&&k[0].equals("ENTER"))continue; // tall enter already placed
            float w=u*Float.parseFloat(k[2]);
            add(x,y,w,h,k[0],k[1],k[0].equals("ASSOC")?(assocOn?"开":"关"):k[0].equals("SPACE")?"语音":"");
            x+=w+gap;
        }
    }
    private void add(float x,float y,float w,float h,String code,String label,String sub){
        rects.add(new RectF(x,y,x+w,y+h));codes.add(code);labels.add(label);subs.add(sub);
    }
    protected void onDraw(Canvas cv){
        try{drawAll(cv);}catch(Throwable t){android.util.Log.e("OfflineIME","onDraw nine="+nine+" mode="+mode,t);}
    }
    private long buildKey=Long.MIN_VALUE;
    private long computeBuildKey(){
        long k=getWidth()*1000003L+getHeight();
        k=k*31+mode; k=k*31+(nine?1:0); k=k*31+(english?1:0); // comp state excluded: keys identical idle/typing
        k=k*31+inputKind; k=k*31+imeAction; k=k*31+(shift?1:0);
        k=k*31+(assocOn?1:0); k=k*31+(englishAssoc?1:0);
        k=k*31+Float.floatToIntBits(heightScale);
        k=k*31+Float.floatToIntBits(fontScale);
        k=k*31+leftOptions.hashCode(); k=k*31+Float.floatToIntBits(leftScroll);
        k=k*31+Float.floatToIntBits(punctScroll);
        k=k*31+symCat; k=k*31+Float.floatToIntBits(symScroll);
        k=k*31+Float.floatToIntBits(catScroll);
        return k;
    }
    private void drawAll(Canvas cv){
        // Geometry cache: build() reallocates every key RectF/label;
        // it ran on EVERY frame (each keypress invalidation, pressed
        // state, candidate update). Rebuild only when geometry inputs
        // actually change (2026-12-17 v2.7.18 typing-lag fix).
        long bk=computeBuildKey();
        if(bk!=buildKey){buildKey=bk;build();}
        cv.drawColor(bg());
        drawTop(cv);
        if(swiping&&trail.size()>1){
            p.setColor(accent());p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp(3));
            Path path=new Path();
            for(int i=0;i<trail.size();i++){PointF pt=trail.get(i);if(i==0)path.moveTo(pt.x,pt.y);else path.lineTo(pt.x,pt.y);}
            cv.drawPath(path,p);p.setStyle(Paint.Style.FILL);
        }
        for(int i=0;i<rects.size()&&i<codes.size()&&i<labels.size()&&i<subs.size();i++){
            RectF r=rects.get(i); String code=codes.get(i),label=labels.get(i),sub=subs.get(i);
            boolean func=!(code.length()==1||code.startsWith("9:")||code.startsWith("LEFTSYM:"));
            boolean send=(code.equals("ENTER")&&(mode==4||actionKey()))||(code.equals("ABC")&&mode==1);
            boolean leftCur=(code.startsWith("SYLOPT:")&&label.equals(leftOptCurrent))
                ||(code.equals("ASSOC")&&assocOn)
                ||(code.equals("SYMCAT:"+symCat))
                ||(code.equals("SYMLOCK")&&symLock)
                ||(code.equals("SHIFT")&&shiftState>0);
            boolean leftPressed=leftPressedIdx>=0
                &&(code.startsWith("SYLOPT:"+leftPressedIdx+":")
                   ||code.startsWith("LEFTSYM:"+leftPressedIdx+":"));
            boolean clipLeft=(code.startsWith("SYLOPT")||code.startsWith("LEFTSYM:"))&&leftColRect!=null;
            boolean clipSym=code.startsWith("SYMTOK:")&&symGridRect!=null;
            boolean clipCat=code.startsWith("SYMCAT:")&&catColRect!=null;
            if(clipLeft){cv.save();cv.clipRect(leftColRect);}
            if(clipSym){cv.save();cv.clipRect(symGridRect);}
            if(clipCat){cv.save();cv.clipRect(catColRect);}
            p.setColor(send?accent():((i==pressed||leftPressed)?skin.pressed
                :leftCur?skin.accentSoft:keyBg(func)));
            if(code.startsWith("SYLOPT")||code.startsWith("LEFTSYM:")){
                // left pinyin column (screenshot): flat cells, one
                // column, brighter divider line between rows
                cv.drawRect(r,p);
                p.setColor(skin.divider);
                cv.drawRect(r.left,r.bottom-dp(1),r.right,r.bottom,p);
            }else if(i==pressed){
                float ix=r.width()*0.02f, iy=r.height()*0.02f;
                cv.drawRoundRect(new RectF(r.left+ix,r.top+iy,r.right-ix,r.bottom-iy),dp(7),dp(7),p);
            }else cv.drawRoundRect(r,dp(8),dp(8),p);
            if(code.equals("ENTER")&&i==pressed){
                float pr=enterHold.progress(System.currentTimeMillis());
                if(pr>0){ // hold-to-settings progress fill
                    p.setColor(accent());
                    cv.save();cv.clipRect(r.left,r.top,r.left+r.width()*pr,r.bottom);
                    cv.drawRoundRect(r,dp(8),dp(8),p);cv.restore();
                }
            }
            p.setColor(send?0xFFFFFFFF:leftCur?accent():fg());
            p.setTextAlign(Paint.Align.CENTER);
            float size;
            if(code.startsWith("SYLOPT:"))size=fs(label.length()>4?12:15);
            else if(code.startsWith("9:")||label.equals("@#"))size=fs(19);
            else if(label.length()==1)size=fs(20);
            else if(label.length()==2)size=fs(16);
            else size=fs(14);
            p.setTextSize(size);
            Paint.FontMetrics fm=p.getFontMetrics();
            if(code.equals("PERIOD")){
                // screenshot key face: , on top, . below; tap=. long-press=,
                p.setTextSize(fs(15));
                cv.drawText(",",r.centerX(),r.centerY()-dp(3),p);
                p.setTextSize(fs(20));
                cv.drawText(".",r.centerX(),r.centerY()+dp(13),p);
            }else cv.drawText(label,r.centerX(),r.centerY()-(fm.ascent+fm.descent)/2,p);
            if(code.equals("ABCASSOC")&&englishAssoc){
                p.setColor(accent());
                float uw=p.measureText(label);
                cv.drawRect(r.centerX()-uw/2,r.centerY()+dp(11),r.centerX()+uw/2,r.centerY()+dp(13),p);
            }
            if(code.equals("ENTER")){
                // tiny gear badge: long-press Enter opens settings;
                // secondary corner hint, main label unchanged
                p.setColor(send?0xCCFFFFFF:muted());
                p.setTextSize(dp(10));p.setTextAlign(Paint.Align.RIGHT);
                cv.drawText("⚙",r.right-dp(4),r.top+dp(12),p);
                p.setTextAlign(Paint.Align.CENTER);
            }
            // tiny muted corner hint (digit / mic), Baidu style — never competes with the letter
            if(!sub.isEmpty()){
                p.setColor(muted());
                if(code.equals("SPACE")){
                    p.setTextSize(dp(12));p.setTextAlign(Paint.Align.RIGHT);
                    cv.drawText(sub,r.right-dp(7),r.centerY()-(p.getFontMetrics().ascent+p.getFontMetrics().descent)/2,p);
                }else{
                    p.setTextSize(dp(9));p.setTextAlign(Paint.Align.RIGHT);
                    cv.drawText(sub,r.right-dp(5),r.top+dp(13),p);
                }
                p.setTextAlign(Paint.Align.CENTER);
            }
            if(clipLeft)cv.restore();
            if(clipSym)cv.restore();
            if(clipCat)cv.restore();
        }
        // left-column scroll progress bar removed (user 2026-12-17): visual only, scrolling unchanged
        if(popupActive())drawPopup(cv);
    }
    /** Popup geometry: above-left of the anchor key, digit cell (rightmost) roughly
     *  over the key, symbols extending left; clamped inside the keyboard width.
     *  Top-row popups extend above this view into the candidate-bar area
     *  (parent must not clip children). */
    /** Popup cell width from the widest item glyph: gap between glyphs =
     *  glyph width / 3, uniform for every item (v2.7.0; was fixed 46dp
     *  cells with huge gaps around ~21dp glyphs). Edge padding = gap/2
     *  each side so the visual spacing stays consistent. */
    private float popupCell(){
        p.setTypeface(Fonts.peek(getContext()));
        p.setTextSize(dp(21));
        float maxW=0;
        if(popupItems!=null)for(String s:popupItems)maxW=Math.max(maxW,p.measureText(s));
        if(maxW<=0)maxW=dp(14);
        return maxW+maxW/3f;
    }
    private RectF popupRect(){
        if(popupItems==null||popupItems.length==0||popupAnchor==null)return new RectF(0,0,0,0);
        float cell=Math.min(popupCell(),(getWidth()-dp(8))/popupItems.length), h=dp(50);
        float w=cell*popupItems.length;
        float right=popupAnchor.centerX()+cell/2f;
        float left=Math.max(dp(4),Math.min(right-w,getWidth()-dp(4)-w));
        float top=popupAnchor.top-h-dp(8);
        return new RectF(left,top,left+w,top+h);
    }

    /** Enlarged pinyin edit row (v2.7.26): normal-size letters
     *  (17sp, not enlarged), syllable separators muted,
     *  accent cursor at pyCursor, horizontally scrolled so the
     *  cursor stays visible on long sentences. Records letter
     *  boundaries in pyBounds for tap-to-move-cursor. */
    private void drawPinyinEdit(Canvas cv,float W,float S,float rowBottom){
        String[] syls=compText.split("'");
        int letters=PinyinEdit.letterCount(compText);
        int cursor=PinyinEdit.clampPos(pyCursor<0?letters:pyCursor,letters);
        pyCursor=cursor;
        p.setTextSize(fs(17));p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Fonts.peek(getContext()));
        float sepW=p.measureText("'");
        // held picked segments occupy the left of the edit row too
        // (all dark blocks); pinyin letters follow them
        float pickedW=0;
        for(String t:pickedSegs)pickedW+=p.measureText(t)+dp(12);
        float[] sylW=new float[syls.length];
        float total=dp(16)+pickedW;
        for(int i=0;i<syls.length;i++){sylW[i]=p.measureText(syls[i]);total+=sylW[i]+(i<syls.length-1?sepW:0);}
        // raw (unscrolled) boundary x per letter, then shift so
        // the cursor is comfortably inside the row
        float[] raw=new float[letters+1];
        float x=dp(8)+pickedW;int li=0;
        for(int i=0;i<syls.length;i++){
            for(int j=0;j<syls[i].length();j++){
                raw[li]=x+p.measureText(syls[i].substring(0,j));li++;
            }
            raw[li]=x+sylW[i];
            x+=sylW[i]+(i<syls.length-1?sepW:0);
        }
        float avail=W-dp(8);
        float shift=0;
        if(total>avail){
            shift=Math.max(0,Math.min(total-avail,raw[cursor]-avail*0.65f));
        }
        pyBounds=new float[letters+1];
        for(int i=0;i<=letters;i++)pyBounds[i]=raw[i]-shift;
        // editing pill background
        p.setColor(skin.accentSoft);
        cv.drawRoundRect(new RectF(dp(4),dp(3*S),W-dp(4),rowBottom-dp(3*S)),dp(9),dp(9),p);
        Paint.FontMetrics fm=p.getFontMetrics();
        float base=rowBottom/2-(fm.ascent+fm.descent)/2;
        cv.save();cv.clipRect(dp(4),0,W-dp(4),rowBottom);
        // held picked segments (scrolled with the row), all dark blocks
        pickedRects.clear();
        float px=dp(6)-shift;
        p.setTextAlign(Paint.Align.CENTER);
        for(int i=0;i<pickedSegs.size();i++){
            String t=pickedSegs.get(i);
            float w=p.measureText(t)+dp(10);
            RectF r=new RectF(px,dp(3*S),px+w,rowBottom-dp(3*S));
            pickedRects.add(r);
            p.setColor(skin.dark?0xFF4B5563:0xFF374151);
            cv.drawRoundRect(r,dp(4),dp(4),p);
            p.setColor(0xFFFFFFFF);
            cv.drawText(t,r.centerX(),base,p);
            px+=w+dp(2);
        }
        p.setTextAlign(Paint.Align.LEFT);
        float dx=dp(8)+pickedW-shift;
        for(int i=0;i<syls.length;i++){
            p.setColor(fg());
            cv.drawText(syls[i],dx,base,p);
            dx+=sylW[i];
            if(i<syls.length-1){p.setColor(muted());cv.drawText("'",dx,base,p);dx+=sepW;}
        }
        // cursor
        float cx=pyBounds[cursor];
        p.setColor(accent());
        cv.drawRoundRect(new RectF(cx-dp(1.2f),dp(6*S),cx+dp(1.2f),rowBottom-dp(6*S)),dp(1.2f),dp(1.2f),p);
        cv.restore();
        p.setTextAlign(Paint.Align.CENTER);
    }
    /** Top strip (v2.7.23, user preference restored): typing shows
     *  TWO rows -- small pinyin on top (20dp, syllables tappable),
     *  candidates below (36dp). Idle shows ONE 36dp toolbar/
     *  association row centred in the same fixed 56dp strip;
     *  key geometry identical both states, window never resizes, host
     *  never relayouts (Muse lag fix preserved). Right cluster
     *  (gear / layout / collapse) tightened per user screenshot. */
    private void drawTop(Canvas cv){
        float W=getWidth();
        boolean typing=!compText.isEmpty();
        float S=layoutScale(); float rowH=dp(KeyboardGeometry.candRowHeightDp(S)), cy=dp(KeyboardGeometry.candRowTopDp(S,typing)); // idle centred in fixed strip
        // pinyin edit mode: pinyin row 22->28dp (NORMAL font size,
        // letters + cursor), candidate row shrinks inside the SAME
        // fixed 56dp strip -- keys never move, window never resizes
        boolean pyEd=typing&&pyEdit;
        if(pyEd){cy=dp(24*S);rowH=dp(32*S);}
        pyRowBottom=typing?cy:0;
        candRects.clear(); sylRects.clear(); sylRectIdx.clear(); toolRects.clear(); pickedRects.clear();
        p.setStyle(Paint.Style.FILL);p.setAlpha(255);p.setTypeface(Fonts.peek(getContext()));
        float iconW=dp(34), layoutW=dp(56), gearW=dp(34);
        expandRect=new RectF(W-iconW,cy,W,cy+rowH);
        layoutRect=new RectF(W-iconW-layoutW,cy,W-iconW,cy+rowH);
        gearRect=new RectF(W-iconW-layoutW-gearW,cy,W-iconW-layoutW,cy+rowH);
        float areaR=W-iconW-layoutW-gearW;
        // --- pinyin row (typing only, small text above candidates;
        // tap it -> enlarged edit row with letter cursor, v2.7.26) ---
        if(pyEd){
            drawPinyinEdit(cv,W,S,cy);
        }else if(typing){
            String[] syls=compText.split("'");
            // picked segments first (dark block on the last), the
            // remaining pinyin follows where its place was
            float pickedEnd=drawPickedSegs(cv,S,cy,fs(13));
            p.setTextSize(fs(13));p.setTextAlign(Paint.Align.CENTER);
            float[] ws=new float[syls.length]; float need=dp(14);
            for(int i=0;i<syls.length;i++){ws[i]=p.measureText(syls[i])+dp(9);need+=ws[i];}
            float avail=W-dp(16)-(pickedEnd-dp(6)); int start=syls.length; float acc=0;
            while(start>0&&acc+ws[start-1]<=avail){acc+=ws[start-1];start--;}
            if(start==syls.length)start=syls.length-1;
            Paint.FontMetrics fm=p.getFontMetrics();
            float sx=pickedEnd, py=dp(10*S);
            // letter boundaries for tap-to-edit cursor placement;
            // hidden head syllables collapse to the left edge
            int totalLetters=PinyinEdit.letterCount(compText);
            pyBounds=new float[totalLetters+1];
            int hidden=0;for(int i=0;i<start;i++)hidden+=syls[i].length();
            if(start>0){p.setColor(muted());cv.drawText("\u2026",sx+dp(4),py-(fm.ascent+fm.descent)/2,p);sx+=dp(10);}
            for(int i=0;i<=hidden;i++)pyBounds[i]=sx;
            int letterIdx=hidden;
            for(int i=start;i<syls.length;i++){
                RectF r=new RectF(sx,dp(1*S),sx+ws[i],dp(19*S));
                float textW=p.measureText(syls[i]);
                float tx=r.centerX()-textW/2;
                for(int j=0;j<syls[i].length();j++){
                    pyBounds[letterIdx]=tx+p.measureText(syls[i].substring(0,j));
                    letterIdx++;
                }
                pyBounds[letterIdx]=tx+textW;
                sylRects.add(r); sylRectIdx.add(i);
                if(compHighlightAll){p.setColor(0xFFF59E0B);cv.drawRoundRect(r,dp(7),dp(7),p);p.setColor(0xFF1A1205);}
                else if(i==selectedSyl){p.setColor(accent());cv.drawRoundRect(r,dp(7),dp(7),p);p.setColor(0xFFFFFFFF);}
                else p.setColor(skin.subFg);
                cv.drawText(syls[i],r.centerX(),py-(fm.ascent+fm.descent)/2,p);
                if(i<syls.length-1){p.setColor(muted());cv.drawText("'",r.right,py-(fm.ascent+fm.descent)/2,p);}
                sx+=ws[i];
            }
        }
        // --- right controls (tight cluster) ---
        String icon=typing?"\u2228":(!topCands.isEmpty()?"\u2715":"\u2304");
        p.setColor(skin.subFg);p.setTextSize(fs(19));p.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm2=p.getFontMetrics();
        cv.drawText(icon,expandRect.centerX(),cy+rowH/2-(fm2.ascent+fm2.descent)/2,p);
        p.setColor(skin.accentSoft);
        cv.drawRoundRect(new RectF(layoutRect.left+dp(2),cy+dp(6*S),layoutRect.right-dp(2),cy+rowH-dp(6*S)),dp(8),dp(8),p);
        p.setColor(accent());p.setTextSize(fs(12.5f));
        String layoutLabel=inputKind==1?"\u4e94\u7b14\u25be":inputKind==2?"\u7b14\u753b\u25be":english?(nine?"\u4e2d\u65879\u952e":"\u4e2d\u658726\u952e"):(nine?"\u4e5d\u5bab\u683c\u25be":"26\u952e\u25be");
        cv.drawText(layoutLabel,layoutRect.centerX(),cy+rowH/2-(p.getFontMetrics().ascent+p.getFontMetrics().descent)/2,p);
        p.setColor(skin.subFg);p.setTextSize(fs(18));
        cv.drawText("\u2699",gearRect.centerX(),cy+rowH/2-(p.getFontMetrics().ascent+p.getFontMetrics().descent)/2,p);
        // --- candidates, or idle tool shortcuts when row empty ---
        if(!typing&&topCands.isEmpty()){
            // measured cells + horizontal scroll: labels never overlap
            p.setTextSize(fs(13));p.setTypeface(Fonts.peek(getContext()));
            Paint.FontMetrics tfm=p.getFontMetrics();
            float[] tws=new float[IDLE_TOOLS.length]; float total=0;
            for(int i=0;i<IDLE_TOOLS.length;i++){tws[i]=p.measureText(IDLE_TOOLS[i][0])+dp(22);total+=tws[i];}
            toolScrollX=Math.max(0,Math.min(Math.max(0,total-areaR),toolScrollX));
            cv.save();cv.clipRect(0,cy,areaR,cy+rowH);
            float x=-toolScrollX;
            for(int i=0;i<IDLE_TOOLS.length;i++){
                RectF r=new RectF(x,cy,x+tws[i],cy+rowH);
                toolRects.add(r);
                if(r.right>0&&r.left<areaR){
                    p.setColor(skin.subFg);
                    cv.drawText(IDLE_TOOLS[i][0],r.centerX(),cy+rowH/2-(tfm.ascent+tfm.descent)/2,p);
                }
                x+=tws[i];
            }
            cv.restore();
        }else{
            cv.save();cv.clipRect(0,cy,areaR,cy+rowH);
            float x=-candScrollX;
            for(int i=0;i<topCands.size();i++){
                String c=topCands.get(i);
                float w=(candWidths!=null&&i<candWidths.length)?candWidths[i]:dp(60);
                RectF r=new RectF(x,cy,x+w,cy+rowH);
                candRects.add(r);
                if(r.right<0||r.left>areaR){x+=w;continue;}
                p.setTextSize(fs(19));
                p.setTypeface(i==0?Fonts.boldPeek(getContext()):Fonts.peek(getContext()));
                if(i==0&&typing){
                    p.setColor(skin.firstCandBg);
                    cv.drawRoundRect(new RectF(r.left+dp(4),cy+dp(4*S),r.right-dp(4),cy+rowH-dp(4*S)),dp(10),dp(10),p);
                }
                p.setColor(i==0&&typing?skin.firstCandFg:fg());
                p.setTextAlign(Paint.Align.CENTER);
                Paint.FontMetrics fm=p.getFontMetrics();
                cv.drawText(c,r.centerX(),cy+rowH/2-(fm.ascent+fm.descent)/2,p);
                x+=w;
            }
            p.setTypeface(Fonts.peek(getContext()));
            cv.restore();
        }
        p.setColor(skin.divider);
        cv.drawRect(0,cy+rowH-dp(1),W,cy+rowH,p);
    }
    private boolean toolHit(float x,float y){
        if(!compText.isEmpty()||listener==null)return false;
        for(int i=0;i<toolRects.size()&&i<IDLE_TOOLS.length;i++)
            if(toolRects.get(i).contains(x,y)){listener.onTool(IDLE_TOOLS[i][1]);return true;}
        return false;
    }
    private boolean onTopTouch(int act,float x,float y){
        switch(act){
            case MotionEvent.ACTION_DOWN:
                topTouch=1; topDownX=x; topDownY=y; topDragged=false;
                topLongFired=false;topDownCandIdx=-1;
                for(int i=0;i<candRects.size();i++)
                    if(candRects.get(i).contains(x,y)){topDownCandIdx=i;break;}
                cancelTopLong();
                if(topDownCandIdx>=0&&listener!=null){
                    final int idx=topDownCandIdx;
                    topLongPress=()->{
                        if(!topDragged&&topTouch==1){
                            topLongFired=true;
                            listener.onCandidateLongPress(idx);
                        }};
                    handler.postDelayed(topLongPress,450);
                }
                if(listener!=null)listener.onKeyDownFeedback();
                topDownScroll=(compText.isEmpty()&&topCands.isEmpty())?toolScrollX:candScrollX;
                return true;
            case MotionEvent.ACTION_MOVE:{
                float dx=topDownX-x;
                if(pyEdit&&!compText.isEmpty()&&topDownY<pyRowBottom&&pyBounds!=null){
                    // drag along the pinyin line slides the cursor
                    int pos=PinyinEdit.posForX(pyBounds,x);
                    if(pos!=pyCursor){pyCursor=pos;invalidate();
                        if(listener!=null)listener.onPinyinCursor(pos);}
                    return true;
                }
                if(Math.abs(dx)>dp(TouchLogic.CAND_DRAG_DP)){topDragged=true;cancelTopLong();}
                if(topDragged){
                    float areaW=getWidth()-dp(124);
                    if(compText.isEmpty()&&topCands.isEmpty()){
                        toolScrollX=Math.max(0,topDownScroll+dx); // clamped in drawTop
                    }else{
                        float max=Math.max(0,candContentW-areaW+dp(20));
                        candScrollX=Math.max(0,Math.min(max,topDownScroll+dx));
                    }
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                cancelTopLong();
                if(topLongFired){topLongFired=false;topTouch=0;return true;}
                if(!topDragged&&listener!=null){
                    // tap a picked segment (dark block): revert it
                    // to pinyin for re-picking -- before the pinyin
                    // cursor handling, it sits in the same row
                    for(int i=0;i<pickedRects.size();i++)
                        if(pickedRects.get(i).contains(topDownX,topDownY)){
                            listener.onPickedSegment(i);topTouch=0;return true;
                        }
                    // tap pinyin line: enter edit mode (normal font
                    // size + letter cursor) / move cursor to tap
                    if(!compText.isEmpty()&&topDownY<pyRowBottom&&pyBounds!=null){
                        int pos=PinyinEdit.posForX(pyBounds,topDownX);
                        pyEdit=true;pyCursor=pos;invalidate();
                        listener.onPinyinCursor(pos);
                        topTouch=0;return true;
                    }
                    boolean sylHit=false;
                    for(int i=0;i<sylRects.size();i++)
                        if(sylRects.get(i).contains(topDownX,topDownY)){listener.onSyllable(sylRectIdx.get(i));sylHit=true;break;}
                    if(sylHit){}
                    else if(toolHit(topDownX,topDownY)){}
                    else if(gearRect!=null&&gearRect.contains(topDownX,topDownY))listener.onTool("SETTINGS");
                    else if(layoutRect!=null&&layoutRect.contains(topDownX,topDownY))listener.onTool("LAYOUT");
                    else if(expandRect!=null&&expandRect.contains(topDownX,topDownY)){
                        // ∨ expand while composing; ✕ clear association
                        // when idle words shown; ⌄ hide when row empty
                        if(!compText.isEmpty())listener.onExpand();
                        else if(!topCands.isEmpty())listener.onTool("CLEAR_ASSOC");
                        else listener.onTool("HIDE");
                    }
                    else for(int i=0;i<candRects.size();i++)
                        if(candRects.get(i).contains(topDownX,topDownY)){listener.onCandidate(i);break;}
                }
                topTouch=0; return true;
            case MotionEvent.ACTION_CANCEL:
                cancelTopLong();topLongFired=false;
                topTouch=0; return true;
        }
        return true;
    }
    private int leftIdxAt(float y,int count,float scroll){
        if(leftColRect==null||leftStride<=0)return -1;
        int idx=(int)Math.floor((y-leftColRect.top+scroll)/leftStride);
        return (idx>=0&&idx<count)?idx:-1;
    }
    /** Left column touch (both modes): light tap = select that syllable
     *  / commit that symbol; press and slide up/down = scroll the list
     *  (release after sliding selects nothing). Handled separately from
     *  the key grid so a candidate refresh rebuilding rects/codes
     *  mid-touch can never retarget or drop the tap (v2.3.1: taps did
     *  nothing); the item list is snapshotted at DOWN for the same reason. */
    private boolean onLeftTouch(int act,float x,float y){
        switch(act){
            case MotionEvent.ACTION_DOWN:
                leftTouch=true;leftDragged=false;
                leftTouchPunct=leftPunct();
                leftTouchItems=new ArrayList<>();
                for(int i=0;i<leftCount();i++)leftTouchItems.add(leftItem(i));
                leftDownY=y;leftDownScroll=curLeftScroll();
                leftDownIdx=leftIdxAt(y,leftTouchItems.size(),leftDownScroll);
                leftPressedIdx=leftDownIdx;
                if(listener!=null)listener.onKeyDownFeedback();
                invalidate();return true;
            case MotionEvent.ACTION_MOVE:{
                float dy=leftDownY-y;
                if(Math.abs(dy)>dp(TouchLogic.LIST_DRAG_DP))leftDragged=true;
                if(leftDragged&&leftColRect!=null&&leftTouchItems!=null){
                    float maxScroll=Math.max(0,leftTouchItems.size()*leftStride-leftColRect.height());
                    float v=Math.max(0,Math.min(maxScroll,leftDownScroll+dy));
                    if(leftTouchPunct)punctScroll=v;else leftScroll=v;
                    leftPressedIdx=-1;
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:{
                boolean tap=!leftDragged;
                int idx=leftDownIdx;
                boolean punct=leftTouchPunct;
                List<String> items=leftTouchItems;
                leftTouch=false;leftPressedIdx=-1;leftDownIdx=-1;leftTouchItems=null;
                invalidate();
                if(tap&&items!=null&&idx>=0&&idx<items.size()&&listener!=null){
                    if(punct)listener.onKey(items.get(idx)); // symbol: commit like any punct key
                    else listener.onSyllableOption(items.get(idx));
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                leftTouch=false;leftPressedIdx=-1;leftDownIdx=-1;leftTouchItems=null;invalidate();return true;
        }
        return true;
    }
    /** Symbol grid touch: light tap picks the symbol (recorded into
     *  最近； returns to letters unless 锁 is on); slide up/down scrolls. */
    private boolean onSymTouch(int act,float x,float y){
        switch(act){
            case MotionEvent.ACTION_DOWN:
                symTouch=true;symDragged=false;symDownY=y;symDownScroll=symScroll;
                symDownIdx=idxAt(x,y);
                if(listener!=null)listener.onKeyDownFeedback();
                return true;
            case MotionEvent.ACTION_MOVE:{
                float dy=symDownY-y;
                if(Math.abs(dy)>dp(TouchLogic.LIST_DRAG_DP))symDragged=true;
                if(symDragged){symScroll=symDownScroll+dy;invalidate();}
                return true;
            }
            case MotionEvent.ACTION_UP:{
                boolean tap=!symDragged;int idx=symDownIdx;
                symTouch=false;symDownIdx=-1;
                if(tap&&idx>=0&&idx<codes.size()&&codes.get(idx).startsWith("SYMTOK:")&&listener!=null){
                    String sym=codes.get(idx).substring(7);
                    noteRecentSymbol(sym);
                    listener.onKey(codes.get(idx));
                    if(!symLock)listener.onKey("ABC");
                }
                invalidate();return true;
            }
            case MotionEvent.ACTION_CANCEL:
                symTouch=false;symDownIdx=-1;return true;
        }
        return true;
    }
    /** Category column touch: slide up/down scrolls the 27
     *  categories, light tap selects (grid refills, scroll reset). */
    private boolean onCatTouch(int act,float x,float y){
        switch(act){
            case MotionEvent.ACTION_DOWN:
                catTouch=true;catDragged=false;catDownY=y;catDownScroll=catScroll;
                catDownIdx=idxAt(x,y);
                if(listener!=null)listener.onKeyDownFeedback();
                return true;
            case MotionEvent.ACTION_MOVE:{
                float dy=catDownY-y;
                if(Math.abs(dy)>dp(TouchLogic.LIST_DRAG_DP))catDragged=true;
                if(catDragged){catScroll=catDownScroll+dy;invalidate();}
                return true;
            }
            case MotionEvent.ACTION_UP:{
                boolean tap=!catDragged;int idx=catDownIdx;
                catTouch=false;catDownIdx=-1;
                if(tap&&idx>=0&&idx<codes.size()&&codes.get(idx).startsWith("SYMCAT:")){
                    symCat=Integer.parseInt(codes.get(idx).substring(7));symScroll=0;
                }
                invalidate();return true;
            }
            case MotionEvent.ACTION_CANCEL:
                catTouch=false;catDownIdx=-1;return true;
        }
        return true;
    }
    private void drawPopup(Canvas cv){
        if(popupItems==null||popupItems.length==0||popupAnchor==null)return;
        RectF r=popupRect();
        float cell=r.width()/popupItems.length;
        // shadow + bubble
        p.setStyle(Paint.Style.FILL);
        p.setColor(dark?0x66000000:0x33000000);
        cv.drawRoundRect(new RectF(r.left,r.top+dp(3),r.right,r.bottom+dp(3)),dp(14),dp(14),p);
        p.setColor(skin.panel);
        cv.drawRoundRect(r,dp(14),dp(14),p);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp(1));
        p.setColor(skin.panelStroke);
        cv.drawRoundRect(r,dp(14),dp(14),p);
        p.setStyle(Paint.Style.FILL);
        // pointer triangle under the digit cell (rightmost) toward the key
        float px=r.right-cell/2f;
        Path tri=new Path();
        tri.moveTo(px-dp(7),r.bottom-dp(1));tri.lineTo(px+dp(7),r.bottom-dp(1));tri.lineTo(px,r.bottom+dp(7));tri.close();
        p.setColor(skin.panel);
        cv.drawPath(tri,p);
        // items: index 0 (digit) at the right end, symbols to its left
        p.setTextAlign(Paint.Align.CENTER);
        for(int i=0;i<popupItems.length;i++){
            float cx=r.right-cell*(i+0.5f);
            if(i==popupSel){
                p.setColor(accent());
                float hi=cell/8f; // gap/2: cell=glyph+gap, gap=glyph/3
                cv.drawRoundRect(new RectF(cx-cell/2f+hi,r.top+dp(4),cx+cell/2f-hi,r.bottom-dp(4)),dp(10),dp(10),p);
                p.setColor(0xFFFFFFFF);
            }else p.setColor(fg());
            p.setTextSize(dp(21));
            Paint.FontMetrics fm=p.getFontMetrics();
            cv.drawText(popupItems[i],cx,r.centerY()-(fm.ascent+fm.descent)/2,p);
        }
    }
    private int idxAt(float x,float y){
        // gap tolerance: taps landing in the 6dp gaps between keys
        // go to the nearest key instead of hitting nothing
        float[][] rr=new float[rects.size()][4];
        for(int i=0;i<rects.size();i++){RectF r=rects.get(i);
            rr[i][0]=r.left;rr[i][1]=r.top;rr[i][2]=r.right;rr[i][3]=r.bottom;}
        return TouchLogic.hitIndex(rr,x,y,dp(TouchLogic.HIT_EXPAND_DP));
    }
    public boolean onTouchEvent(MotionEvent e){
        try{return touchInner(e);}catch(Throwable t){android.util.Log.e("OfflineIME","onTouch nine="+nine+" mode="+mode,t);resetTouchState();invalidate();return true;}
    }
    /** Multi-touch dispatch (v2.7.16): every pointer is tracked by
     *  id and region. Two-thumb rollover commits the first key the
     *  moment the second finger lands (SPACE/DEL/popup included --
     *  they used to vanish); a candidate/left-column finger no
     *  longer blocks a key finger; POINTER_UP commits that
     *  finger's key instead of waiting for the first finger. */
    private boolean touchInner(MotionEvent e){
        int act=e.getActionMasked();
        if(act==MotionEvent.ACTION_DOWN||act==MotionEvent.ACTION_POINTER_DOWN){
            int pi=e.getActionIndex(),pid=e.getPointerId(pi);
            float x=e.getX(pi),y=e.getY(pi);
            int region=regionAt(x,y);
            int verdict=tracker.onDown(pid,region);
            if(verdict==TouchLogic.IGNORE)return true;
            if(verdict==TouchLogic.ROLLOVER)finishKey(true); // commit first key now
            switch(region){
                case TouchLogic.R_TOP:return onTopTouch(MotionEvent.ACTION_DOWN,x,y);
                case TouchLogic.R_LEFT:return onLeftTouch(MotionEvent.ACTION_DOWN,x,y);
                case TouchLogic.R_SYM:return onSymTouch(MotionEvent.ACTION_DOWN,x,y);
                case TouchLogic.R_CAT:return onCatTouch(MotionEvent.ACTION_DOWN,x,y);
                default:keyDown(x,y);return true;
            }
        }
        if(act==MotionEvent.ACTION_MOVE){
            for(int i=0;i<e.getPointerCount();i++){
                int region=tracker.regionOf(e.getPointerId(i));
                float x=e.getX(i),y=e.getY(i);
                switch(region){
                    case TouchLogic.R_TOP:onTopTouch(act,x,y);break;
                    case TouchLogic.R_LEFT:onLeftTouch(act,x,y);break;
                    case TouchLogic.R_SYM:onSymTouch(act,x,y);break;
                    case TouchLogic.R_CAT:onCatTouch(act,x,y);break;
                    case TouchLogic.R_KEY:keyMove(x,y);break;
                    default:break; // dead finger: ignore
                }
            }
            return true;
        }
        if(act==MotionEvent.ACTION_UP||act==MotionEvent.ACTION_POINTER_UP){
            int pi=e.getActionIndex(),pid=e.getPointerId(pi);
            float x=e.getX(pi),y=e.getY(pi);
            int region=tracker.onUp(pid);
            switch(region){
                case TouchLogic.R_TOP:return onTopTouch(MotionEvent.ACTION_UP,x,y);
                case TouchLogic.R_LEFT:return onLeftTouch(MotionEvent.ACTION_UP,x,y);
                case TouchLogic.R_SYM:return onSymTouch(MotionEvent.ACTION_UP,x,y);
                case TouchLogic.R_CAT:return onCatTouch(MotionEvent.ACTION_UP,x,y);
                case TouchLogic.R_KEY:finishKey(true);return true;
                default:return true; // dead finger lifts: nothing
            }
        }
        if(act==MotionEvent.ACTION_CANCEL){
            tracker.clear();
            if(topTouch!=0)onTopTouch(act,0,0);
            if(leftTouch)onLeftTouch(act,0,0);
            if(symTouch)onSymTouch(act,0,0);
            if(catTouch)onCatTouch(act,0,0);
            finishKey(false);
            return true;
        }
        return super.onTouchEvent(e);
    }
    private int regionAt(float x,float y){
        if(y<dp(keysTopDp()))return TouchLogic.R_TOP;
        if(mode==1&&catColRect!=null&&catColRect.contains(x,y))return TouchLogic.R_CAT;
        if(mode==1&&symGridRect!=null&&symGridRect.contains(x,y))return TouchLogic.R_SYM;
        if(effectiveNine()&&mode==0&&leftColRect!=null&&leftColRect.contains(x,y))
            return TouchLogic.R_LEFT;
        return TouchLogic.R_KEY;
    }
    private void keyDown(float x,float y){
        int idx=idxAt(x,y);
        pressed=idx; downIdx=idx; downX=lastX=x; downY=y; downTime=System.currentTimeMillis();
        swiping=false; cursorSliding=false; batchDeleted=false; longFired=false;
        popupItems=null; popupSel=-1; popupAnchor=null;
        swipePath.setLength(0); trail.clear(); trail.add(new PointF(x,y));
        if(idx>=0&&codes.get(idx).length()==1&&Character.isLetter(codes.get(idx).charAt(0)))
            swipePath.append(codes.get(idx));
        if(listener!=null)listener.onKeyDownFeedback();
        if(idx>=0){
            String code=codes.get(idx);
            if(code.equals("DEL")){
                // long-press repeats are DEL_LONG, not DEL: the
                // service limits them to the current sentence
                // only (composing, or last committed sentence),
                // never earlier text. Single tap stays DEL.
                repeatDelFired=false;
                repeatDel=new Runnable(){
                    int n=0;
                    public void run(){
                        repeatDelFired=true;
                        if(listener!=null)listener.onKey("DEL_LONG");
                        // hold-to-delete accelerates: 90ms -> 25ms
                        // per step, until the finger lifts or the
                        // input box is empty (service side)
                        n++;
                        handler.postDelayed(this,Math.max(25,90-n*3));
                    }
                };
                handler.postDelayed(repeatDel,400);
            }else if(code.equals("ENTER")){
                // long-press (800ms) Enter = settings center, with
                // progress fill + haptic tick; tap stays Enter,
                // slide-off cancels, firing never also sends Enter
                enterHold.down(System.currentTimeMillis());
                enterTick=new Runnable(){public void run(){
                    if(enterHold.progress(System.currentTimeMillis())>0){
                        invalidate();handler.postDelayed(this,50);}}};
                handler.postDelayed(enterTick,50);
                longPress=()->{if(enterHold.shouldFire(System.currentTimeMillis())){
                    enterHold.markFired();longFired=true;
                    if(listener!=null){listener.onKeyDownFeedback();
                        listener.onTool("SETTINGS");}invalidate();}};
                handler.postDelayed(longPress,TouchLogic.EnterHold.THRESHOLD_MS);
            }else if(code.equals("SPACE")){
                // tap = space; long-press = voice input
                // (SenseVoice offline): hold to talk, release
                // to finish and commit; tap again also ends
                longPress=()->{longFired=true;voiceHold=true;
                    if(listener!=null)listener.onKey("VOICE_START");};
                handler.postDelayed(longPress,450);
            }else{
                // long-press = Baidu-style popup (digit+symbols /
                // toned pinyin), slide to select, release to commit
                final String[] items=popupFor(code);
                final RectF anchor=new RectF(rects.get(idx));
                if(items!=null){
                    longPress=()->{
                        longFired=true;popupItems=items;popupSel=0;popupAnchor=anchor;
                        if(listener!=null)listener.onKeyDownFeedback();
                        invalidate();
                    };
                    handler.postDelayed(longPress,550);
                }
            }
        }
        invalidate();
    }
    private void keyMove(float x,float y){
        int idx=idxAt(x,y);
        if(popupActive()){
            // slide left through symbols, right back to the digit;
            // slide well down to cancel (release commits nothing)
            int sel;
            if(y-downY>dp(64))sel=-1;
            else{
                sel=Math.round((downX-x)/Math.max(popupCell(),dp(24)));
                sel=Math.max(0,Math.min(popupItems.length-1,sel));
            }
            if(sel!=popupSel){
                popupSel=sel;
                if(listener!=null)listener.onKeyDownFeedback();
            }
            invalidate(); return;
        }
        trail.add(new PointF(x,y));
        String downCode=pressed>=0&&pressed<codes.size()?codes.get(pressed):"";
        if(downCode.equals("ENTER"))enterHold.move(x-downX,y-downY,getResources().getDisplayMetrics().density);
        if(Math.hypot(x-downX,y-downY)>dp(downCode.equals("SPACE")?42:18))stopLong();
        if(downCode.equals("SPACE")&&Math.abs(x-downX)>dp(TouchLogic.SPACE_SLIDE_DP)){
            cursorSliding=true;
            if(Math.abs(x-lastX)>=dp(16)){
                if(listener!=null)listener.onCursorMove(x>lastX?1:-1);
                lastX=x;
            }
            return;
        }
        if(downCode.equals("DEL")&&!repeatDelFired&&downX-x>dp(56)&&!batchDeleted){
            batchDeleted=true; stopRepeat();
            if(listener!=null)listener.onBatchDelete();
            return;
        }
        if(mode==0&&!effectiveNine()&&idx>=0&&codes.get(idx).length()==1&&Character.isLetter(codes.get(idx).charAt(0))){
            char ch=codes.get(idx).charAt(0);
            if(swipePath.length()==0||swipePath.charAt(swipePath.length()-1)!=ch){
                swipePath.append(ch);
                if(swipePath.length()>=3&&Math.hypot(x-downX,y-downY)>dp(TouchLogic.SWIPE_DP))swiping=true;
            }
        }
        // finger drift must not retarget/drop the key (v2.3 fix:
        // wrong-key commits like da->re'a and lost input)
        invalidate();
    }
    /** Commit (or cancel) the current key touch. Shared by finger
     *  UP, rollover second-finger DOWN, and ACTION_CANCEL. */
    private void finishKey(boolean commit){
        stopRepeat(); stopLong();
        if(enterTick!=null){handler.removeCallbacks(enterTick);enterTick=null;}
        enterCancelled=enterHold.cancelled();enterHold.reset();
        if(voiceHold){voiceHold=false;
            if(listener!=null)listener.onKey("VOICE_END");}
        boolean wasRepeatDel=repeatDelFired;
        if(repeatDelFired&&listener!=null)listener.onKey("DEL_LONG_END");
        repeatDelFired=false;
        if(popupActive()){
            // release commits the highlighted digit/symbol; cancelled
            // (slid down) or ACTION_CANCEL commits nothing
            if(commit&&listener!=null&&popupSel>=0)
                listener.onKey("POPUP:"+popupItems[popupSel]);
            popupItems=null; popupSel=-1; popupAnchor=null;
            pressed=-1; downIdx=-1; swiping=false; trail.clear(); invalidate(); return;
        }
        if(commit&&listener!=null&&!longFired){
            if(swiping&&swipePath.length()>=3) listener.onSwipe(swipePath.toString());
            else if(cursorSliding||batchDeleted){/* gesture consumed */}
            else if(downIdx>=0&&downIdx<codes.size()){
                String dc=codes.get(downIdx);
                if(dc.startsWith("SYMCAT:")){symCat=Integer.parseInt(dc.substring(7));symScroll=0;invalidate();}
                else if(dc.equals("SYMLOCK")){symLock=!symLock;
                    getContext().getSharedPreferences("ime",0).edit().putBoolean("symLock",symLock).apply();
                    invalidate();}
                else if(dc.equals("ABCASSOC")){englishAssoc=!englishAssoc;
                    Prefs.setEnglishAssoc(getContext(),englishAssoc);invalidate();
                    if(listener!=null)listener.onTool("ABCASSOC");}
                else if(dc.equals("ENTER")&&enterCancelled){/* slid off: no enter, no settings */}
                else if(!(dc.equals("DEL")&&(wasRepeatDel||System.currentTimeMillis()-downTime>450)))
                    listener.onKey(dc);
            }
        }
        pressed=-1; downIdx=-1; swiping=false; trail.clear(); invalidate();
    }
    private void stopRepeat(){if(repeatDel!=null){handler.removeCallbacks(repeatDel);repeatDel=null;}}
    private void stopLong(){if(longPress!=null){handler.removeCallbacks(longPress);longPress=null;}}
}
