package com.zwx.ime;
import android.app.AlertDialog;
import android.content.*;
import android.inputmethodservice.InputMethodService;
import android.media.AudioManager;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.*;

public class ImeService extends InputMethodService{
    private Engine engine;
    private KeyboardView kb;
    private HandwritingView hw;
    private LinearLayout root,candBar,panelBox,toolBar;
    private TextView compView;
    private HorizontalScrollView candScroll;
    private StringBuilder composing=new StringBuilder();
    private StringBuilder calcExpr=new StringBuilder();
    private boolean nine=false,english=false,handMode=false,passwordField=false,gameMode=false;
    private String lastCommitted="";
    private Voice voice;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private List<String> currentCands=new ArrayList<>();
    private ClipboardManager clipboard;

    public void onCreate(){
        super.onCreate();
        engine=new Engine();
        applyFuzzy();
        new Thread(()->{
            try{
                engine.load(getAssets().open("lexicon.tsv.gz"));
                engine.loadBigram(getAssets().open("bigram.tsv.gz"));
                try{engine.loadEnglish(getAssets().open("english.txt"));}catch(Exception ignored){}
                loadUser();
                ui.post(this::refreshCandidates);
            }catch(Exception ignored){}
        }).start();
        HandwritingView.loadTemplates(this);
        voice=new Voice(this);
        nine=Prefs.sp(this).getBoolean("nine",false);
        clipboard=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
        if(clipboard!=null)clipboard.addPrimaryClipChangedListener(()->{
            if(passwordField)return;
            try{
                ClipData cd=clipboard.getPrimaryClip();
                if(cd!=null&&cd.getItemCount()>0){
                    CharSequence t=cd.getItemAt(0).coerceToText(this);
                    if(t!=null&&t.length()>0&&t.length()<=500)addClipHistory(t.toString());
                }
            }catch(Exception ignored){}
        });
    }
    private void applyFuzzy(){
        SharedPreferences sp=Prefs.sp(this);
        engine.fuzzyZCS=sp.getBoolean("fuzzyZCS",true);
        engine.fuzzyNL=sp.getBoolean("fuzzyNL",false);
        engine.fuzzyNasal=sp.getBoolean("fuzzyNasal",true);
        engine.fuzzyFH=sp.getBoolean("fuzzyFH",false);
    }
    private void loadUser(){
        Map<String,Integer> m=new HashMap<>();
        String s=Prefs.sp(this).getString("userWords","");
        for(String kv:s.split(";")){String[] p=kv.split("=");if(p.length==2)try{m.put(p[0],Integer.parseInt(p[1]));}catch(Exception ignored){}}
        engine.setUserCount(m);
    }
    private void saveUser(){
        StringBuilder sb=new StringBuilder();
        for(Map.Entry<String,Integer> e:engine.userCounts().entrySet())
            sb.append(e.getKey()).append("=").append(e.getValue()).append(";");
        Prefs.sp(this).edit().putString("userWords",sb.toString()).apply();
    }
    // ---------- feedback ----------
    private void feedback(){
        SharedPreferences sp=Prefs.sp(this);
        if(sp.getBoolean("sound",false)){
            try{((AudioManager)getSystemService(AUDIO_SERVICE)).playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD,0.6f);}catch(Exception ignored){}
        }
        int vib=sp.getInt("vib",40);
        if(vib>0){
            try{
                Vibrator v=(Vibrator)getSystemService(VIBRATOR_SERVICE);
                if(v!=null&&v.hasVibrator()){
                    int amp=1+(int)(254*(vib/100.0));
                    if(Build.VERSION.SDK_INT>=26)v.vibrate(VibrationEffect.createOneShot(18,amp));
                    else v.vibrate(18);
                }
            }catch(Exception ignored){}
        }
    }
    // ---------- view ----------
    public View onCreateInputView(){
        applyFuzzy();
        boolean dark=Prefs.dark(this);
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(dark?0xFF17181C:0xFFECEEF3);
        compView=new TextView(this);
        compView.setTextSize(15);compView.setPadding(dp(12),dp(4),dp(12),0);
        compView.setTextColor(dark?0xFF9DB8E8:0xFF3B7DFF);
        root.addView(compView);
        candScroll=new HorizontalScrollView(this);
        candScroll.setHorizontalScrollBarEnabled(false);
        candBar=new LinearLayout(this);candBar.setOrientation(LinearLayout.HORIZONTAL);
        candScroll.addView(candBar);
        root.addView(candScroll,new LinearLayout.LayoutParams(-1,dp(46)));
        toolBar=new LinearLayout(this);toolBar.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView toolScroll=new HorizontalScrollView(this);
        toolScroll.setHorizontalScrollBarEnabled(false);
        toolScroll.addView(toolBar);
        root.addView(toolScroll,new LinearLayout.LayoutParams(-1,dp(40)));
        buildToolBar(dark);
        panelBox=new LinearLayout(this);panelBox.setOrientation(LinearLayout.VERTICAL);
        panelBox.setVisibility(View.GONE);
        root.addView(panelBox);
        kb=new KeyboardView(this);kb.dark=dark;kb.nine=nine;kb.english=english;
        kb.listener=new KeyboardView.Listener(){
            public void onKey(String code){ImeService.this.onKey(code);}
            public void onSwipe(String letters){
                List<String> c=engine.swipeCandidates(letters,lastCommitted,20);
                compView.setText("滑行："+letters);
                showCandidates(c,false);
            }
            public void onCursorMove(int dir){
                if(ic()!=null)ic().sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,dir>0?KeyEvent.KEYCODE_DPAD_RIGHT:KeyEvent.KEYCODE_DPAD_LEFT));
            }
            public void onBatchDelete(){
                composing.setLength(0);
                if(ic()!=null){
                    CharSequence before=ic().getTextBeforeCursor(200,0);
                    if(before!=null){
                        String s=before.toString();
                        int cut=s.length();
                        for(int i=s.length()-1;i>=0;i--){
                            char ch=s.charAt(i);
                            if("。！？；\n".indexOf(ch)>=0){cut=s.length()-i-1;break;}
                            if(i==0)cut=s.length();
                        }
                        if(cut>0)ic().deleteSurroundingText(cut,0);
                    }
                }
                refreshCandidates();
            }
            public void onKeyDownFeedback(){feedback();}
        };
        root.addView(kb);
        hw=new HandwritingView(this);hw.dark=dark;hw.setVisibility(View.GONE);
        hw.listener=cands->showCandidates(cands,true);
        root.addView(hw);
        LinearLayout hwBar=new LinearLayout(this);hwBar.setOrientation(LinearLayout.HORIZONTAL);
        hwBar.setVisibility(View.GONE);hwBar.setTag("hwBar");
        for(String t:new String[]{"返回键盘","重写","退一笔","空格","删除","回车"}){
            Button b=new Button(this);b.setText(t);b.setTextSize(14);
            b.setOnClickListener(v->{
                switch(t){
                    case "返回键盘": setHandMode(false);break;
                    case "重写": hw.clear();break;
                    case "退一笔": hw.undo();break;
                    case "空格": commit(" ");break;
                    case "删除": deleteOne();break;
                    case "回车": enter();break;
                }
            });
            hwBar.addView(b,new LinearLayout.LayoutParams(0,dp(48),1));
        }
        root.addView(hwBar);
        refreshCandidates();
        return root;
    }
    private void buildToolBar(boolean dark){
        toolBar.removeAllViews();
        String[][] tools={{"展开","EXPAND"},{"剪贴板","CLIP"},{"短语","PHRASE"},{"😀","EMOJI"},{"数字","NUM"},{"计算","CALC"},{"游戏","GAME"},{"🔐密码库","VAULT"}};
        for(String[] t:tools){
            TextView tv=new TextView(this);tv.setText(t[0]);tv.setTextSize(14);
            tv.setPadding(dp(14),dp(8),dp(14),dp(8));
            tv.setTextColor(dark?0xFFC9CDD6:0xFF444854);
            String act=t[1];
            tv.setOnClickListener(v->{feedback();onTool(act);});
            toolBar.addView(tv);
        }
    }
    private int dp(int v){return (int)(v*getResources().getDisplayMetrics().density);}
    private void setHandMode(boolean on){
        handMode=on;hidePanel();
        kb.setVisibility(on?View.GONE:View.VISIBLE);
        hw.setVisibility(on?View.VISIBLE:View.GONE);
        View bar=root.findViewWithTag("hwBar");
        if(bar!=null)bar.setVisibility(on?View.VISIBLE:View.GONE);
        if(on){composing.setLength(0);compView.setText("手写输入（离线识别）");showCandidates(Collections.emptyList(),true);}
        else refreshCandidates();
    }
    private InputConnection ic(){return getCurrentInputConnection();}
    private void commit(String text){
        if(ic()!=null)ic().commitText(text,1);
        if(passwordField)return; // never learn/record in password fields
        lastCommitted+=text;
        if(lastCommitted.length()>20)lastCommitted=lastCommitted.substring(lastCommitted.length()-20);
        if(text.length()>=1&&text.charAt(0)>0x4e00){engine.learn(text);saveUser();}
    }
    private void deleteOne(){
        if(composing.length()>0){composing.deleteCharAt(composing.length()-1);refreshCandidates();}
        else if(ic()!=null)ic().deleteSurroundingText(1,0);
    }
    private void enter(){
        if(composing.length()>0){pickFirst();return;}
        if(ic()!=null)ic().sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER));
    }
    private void pickFirst(){if(!currentCands.isEmpty())pick(currentCands.get(0));}
    private void pick(String cand){
        commit(cand);
        composing.setLength(0);
        compView.setText("");
        showCandidates(passwordField?Collections.emptyList():engine.associate(lastCommitted,10),false);
    }
    private void refreshCandidates(){
        if(passwordField){compView.setText("🔐 密码框：英文键盘，不联想不记录");showCandidates(Collections.emptyList(),false);return;}
        compView.setText(composing.toString());
        if(composing.length()==0){showCandidates(engine.associate(lastCommitted,10),false);return;}
        List<String> cands;
        if(nine&&!english)cands=engine.candidates9(composing.toString(),lastCommitted,30);
        else cands=engine.candidates(composing.toString(),lastCommitted,30);
        showCandidates(cands,false);
    }
    private void showCandidates(List<String> cands,boolean hand){
        currentCands=new ArrayList<>(cands);
        candBar.removeAllViews();
        boolean dark=Prefs.dark(this);
        for(int i=0;i<cands.size();i++){
            String c=cands.get(i);
            TextView tv=new TextView(this);
            tv.setText(c);tv.setTextSize(19);
            tv.setPadding(dp(14),dp(8),dp(14),dp(8));
            tv.setTextColor(i==0?0xFF3B7DFF:(dark?0xFFF2F3F5:0xFF22242A));
            if(i==0)tv.setTypeface(null,android.graphics.Typeface.BOLD);
            tv.setOnClickListener(v->{feedback();if(hand){commit(c);hw.clear();}else pick(c);});
            candBar.addView(tv);
        }
        candScroll.scrollTo(0,0);
    }
    // ---------- panels ----------
    private String openPanel="";
    private void hidePanel(){openPanel="";if(panelBox!=null){panelBox.setVisibility(View.GONE);panelBox.removeAllViews();}if(kb!=null)kb.setVisibility(handMode?View.GONE:View.VISIBLE);}
    private void showPanel(String name){
        if(openPanel.equals(name)){hidePanel();return;}
        openPanel=name;
        panelBox.removeAllViews();panelBox.setVisibility(View.VISIBLE);
        kb.setVisibility(View.GONE);
        switch(name){
            case "EXPAND": panelExpand();break;
            case "CLIP": panelClip();break;
            case "PHRASE": panelPhrase();break;
            case "EMOJI": panelEmoji();break;
        }
    }
    private TextView panelTitle(String t){
        TextView tv=new TextView(this);tv.setText(t);tv.setTextSize(14);
        tv.setPadding(dp(12),dp(8),dp(12),dp(4));
        tv.setTextColor(Prefs.dark(this)?0xFF9AA0AE:0xFF666C7A);
        return tv;
    }
    private ScrollView panelScroll(LinearLayout content){
        ScrollView sv=new ScrollView(this);sv.addView(content);
        sv.setLayoutParams(new LinearLayout.LayoutParams(-1,dp(220)));
        return sv;
    }
    private void panelExpand(){
        panelBox.addView(panelTitle("全部候选（点选上屏）"));
        GridLayout grid=new GridLayout(this);grid.setColumnCount(4);
        List<String> all=currentCands;
        if(composing.length()>0&&!nine)all=engine.candidates(composing.toString(),lastCommitted,60);
        for(String c:all){
            TextView tv=new TextView(this);tv.setText(c);tv.setTextSize(18);
            tv.setPadding(dp(12),dp(10),dp(12),dp(10));
            tv.setTextColor(Prefs.dark(this)?0xFFF2F3F5:0xFF22242A);
            tv.setOnClickListener(v->{hidePanel();pick(c);});
            grid.addView(tv);
        }
        panelBox.addView(panelScroll(wrap(grid)));
        addCloseBtn();
    }
    private LinearLayout wrap(View v){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);l.addView(v);return l;}
    private void addCloseBtn(){
        Button b=new Button(this);b.setText("返回键盘");
        b.setOnClickListener(v->hidePanel());
        panelBox.addView(b);
    }
    private List<String> clipHistory(){
        String s=Prefs.sp(this).getString("clipHistory","");
        List<String> out=new ArrayList<>();
        for(String p:s.split("\u0002"))if(!p.isEmpty())out.add(p);
        return out;
    }
    private void saveClipHistory(List<String> list){
        Prefs.sp(this).edit().putString("clipHistory",String.join("\u0002",list)).apply();
    }
    private void addClipHistory(String t){
        List<String> list=clipHistory();
        list.remove(t);list.add(0,t);
        while(list.size()>30)list.remove(list.size()-1);
        saveClipHistory(list);
    }
    private void panelClip(){
        panelBox.addView(panelTitle("剪贴板历史（本地保存，长按删除）"));
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        List<String> hist=clipHistory();
        if(hist.isEmpty())list.addView(panelTitle("暂无记录，复制文字后会出现在这里"));
        for(String t:hist){
            TextView tv=new TextView(this);tv.setText(t.replace("\n"," "));tv.setTextSize(15);
            tv.setPadding(dp(12),dp(10),dp(12),dp(10));tv.setMaxLines(2);
            tv.setTextColor(Prefs.dark(this)?0xFFF2F3F5:0xFF22242A);
            tv.setOnClickListener(v->{hidePanel();commit(t);});
            tv.setOnLongClickListener(v->{List<String> l=clipHistory();l.remove(t);saveClipHistory(l);openPanel="";showPanel("CLIP");return true;});
            list.addView(tv);
        }
        panelBox.addView(panelScroll(list));
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        Button clear=new Button(this);clear.setText("清空全部");
        clear.setOnClickListener(v->{saveClipHistory(new ArrayList<>());openPanel="";showPanel("CLIP");});
        row.addView(clear,new LinearLayout.LayoutParams(0,dp(44),1));
        Button close=new Button(this);close.setText("返回键盘");
        close.setOnClickListener(v->hidePanel());
        row.addView(close,new LinearLayout.LayoutParams(0,dp(44),1));
        panelBox.addView(row);
    }
    private List<String> phrases(){
        String s=Prefs.sp(this).getString("phrases","");
        List<String> out=new ArrayList<>();
        for(String p:s.split("\u0002"))if(!p.isEmpty())out.add(p);
        if(out.isEmpty()){
            out.addAll(Arrays.asList("好的，收到","稍等一下","我马上到","谢谢","没问题","在吗？","打团了，快来","集合！","撤退","救我一下"));
        }
        return out;
    }
    private void savePhrases(List<String> list){Prefs.sp(this).edit().putString("phrases",String.join("\u0002",list)).apply();}
    private void panelPhrase(){
        panelBox.addView(panelTitle("快捷短语（点选上屏，长按删除）"));
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        for(String t:phrases()){
            TextView tv=new TextView(this);tv.setText(t);tv.setTextSize(16);
            tv.setPadding(dp(12),dp(10),dp(12),dp(10));
            tv.setTextColor(Prefs.dark(this)?0xFFF2F3F5:0xFF22242A);
            tv.setOnClickListener(v->{hidePanel();commit(t);});
            tv.setOnLongClickListener(v->{List<String> l=phrases();l.remove(t);savePhrases(l);openPanel="";showPanel("PHRASE");return true;});
            list.addView(tv);
        }
        panelBox.addView(panelScroll(list));
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        Button add=new Button(this);add.setText("＋ 添加短语");
        add.setOnClickListener(v->{
            EditText et=new EditText(this);et.setHint("输入常用语");
            new AlertDialog.Builder(this).setTitle("添加快捷短语").setView(et)
                .setPositiveButton("添加",(d,w)->{
                    String t=et.getText().toString().trim();
                    if(!t.isEmpty()){List<String> l=phrases();l.add(t);savePhrases(l);openPanel="";showPanel("PHRASE");}
                }).setNegativeButton("取消",null).show();
        });
        row.addView(add,new LinearLayout.LayoutParams(0,dp(44),1));
        Button close=new Button(this);close.setText("返回键盘");
        close.setOnClickListener(v->hidePanel());
        row.addView(close,new LinearLayout.LayoutParams(0,dp(44),1));
        panelBox.addView(row);
    }
    private void panelEmoji(){
        panelBox.addView(panelTitle("表情"));
        String[] emojis="😀 😁 😂 🤣 😊 😍 😘 😎 🤔 😅 😭 😡 👍 👎 👏 🙏 💪 🔥 ❤️ 💔 🎉 🎂 🍺 ☕ 🍚 🐶 🐱 🐢 🌹 🌙 ⭐ ☀️ 🌧️ ⚡ 🚗 ✈️ 🏠 💰 📱 💻 🎮 🏆 ⚽ 🏀 🎵 📷 ✅ ❌ ⚠️ 💯 🙈 🙉 🙊 😴 🤒 🤧 🥳 😇 🤗 🤫 🤐 🙄 😏 😌 😋 🤤 😜 🤪 😳 🥺 😢 😤 🤯 🥶 🥵".split(" ");
        GridLayout grid=new GridLayout(this);grid.setColumnCount(8);
        for(String e:emojis){
            TextView tv=new TextView(this);tv.setText(e);tv.setTextSize(24);
            tv.setPadding(dp(8),dp(8),dp(8),dp(8));
            tv.setOnClickListener(v->{feedback();commit(e);});
            grid.addView(tv);
        }
        panelBox.addView(panelScroll(wrap(grid)));
        addCloseBtn();
    }
    private void onTool(String act){
        switch(act){
            case "EXPAND": case "CLIP": case "PHRASE": case "EMOJI": showPanel(act);return;
            case "NUM": hidePanel();kb.mode=kb.mode==2?0:2;kb.requestLayout();kb.invalidate();return;
            case "CALC": hidePanel();kb.mode=kb.mode==3?0:3;calcExpr.setLength(0);compView.setText("计算器：输入算式，= 出结果上屏");kb.requestLayout();kb.invalidate();return;
            case "GAME":
                hidePanel();gameMode=!gameMode;kb.mode=gameMode?4:0;
                compView.setText(gameMode?"游戏键盘：紧凑模式，短语在工具栏「短语」里":"");
                kb.requestLayout();kb.invalidate();return;
            case "VAULT":
                VaultActivity.fillCallback=text->ui.post(()->{if(ic()!=null)ic().commitText(text,1);});
                Intent i=new Intent(this,VaultActivity.class);
                i.putExtra("pick",true);i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);return;
        }
    }
    // ---------- keys ----------
    private void onKey(String code){
        if(code.startsWith("CALC:")){calcKey(code.substring(5));return;}
        switch(code){
            case "DEL":
                if(kb.mode==3&&calcExpr.length()>0){calcExpr.deleteCharAt(calcExpr.length()-1);compView.setText("计算："+calcExpr);return;}
                deleteOne();return;
            case "CLEAR": composing.setLength(0);refreshCandidates();return;
            case "ENTER": enter();return;
            case "SPACE": if(composing.length()>0)pickFirst();else commit(" ");return;
            case "SHIFT": kb.shift=!kb.shift;kb.invalidate();return;
            case "SYM": kb.mode=1;kb.invalidate();return;
            case "ABC": kb.mode=0;kb.requestLayout();kb.invalidate();return;
            case "LAYOUT":
                nine=!nine;kb.nine=nine;composing.setLength(0);
                Prefs.sp(this).edit().putBoolean("nine",nine).apply();
                kb.invalidate();refreshCandidates();return;
            case "HAND": setHandMode(true);return;
            case "LANG":
                english=!english;kb.english=english;composing.setLength(0);
                kb.invalidate();refreshCandidates();return;
            case "VOICE": toggleVoice();return;
            case "GAME_EXIT": gameMode=false;kb.mode=0;compView.setText("");kb.requestLayout();kb.invalidate();return;
        }
        if(code.startsWith("9:")){composing.append(code.charAt(2));refreshCandidates();return;}
        if(code.length()==1){
            char ch=code.charAt(0);
            if(passwordField||english&&Character.isLetter(ch)){
                if(Character.isLetter(ch)){
                    commit(kb.shift?(""+ch).toUpperCase():""+ch);
                    if(kb.shift){kb.shift=false;kb.invalidate();}
                }else commit(code);
            }else if(Character.isLetter(ch)){
                composing.append(ch);refreshCandidates();
            }else{
                if(composing.length()>0)pickFirst();
                commit(code);
            }
        }
    }
    private void calcKey(String k){
        if(k.equals("C")){calcExpr.setLength(0);compView.setText("计算器：输入算式，= 出结果上屏");return;}
        if(k.equals("=")){
            try{
                double r=eval(calcExpr.toString());
                String out=(r==Math.floor(r)&&!Double.isInfinite(r))?String.valueOf((long)r):String.valueOf(r);
                compView.setText(calcExpr+" = "+out+"（已上屏）");
                commit(out);
                calcExpr.setLength(0);
            }catch(Exception e){compView.setText("算式有误："+calcExpr);}
            return;
        }
        calcExpr.append(k);
        compView.setText("计算："+calcExpr);
    }
    private double eval(String expr){
        String s=expr.replace("×","*").replace("÷","/");
        return new Object(){
            int pos=-1,ch;
            void next(){ch=++pos<s.length()?s.charAt(pos):-1;}
            boolean eat(int c){while(ch==' ')next();if(ch==c){next();return true;}return false;}
            double parse(){next();double v=expr2();if(pos<s.length())throw new RuntimeException();return v;}
            double expr2(){double v=term();for(;;){if(eat('+'))v+=term();else if(eat('-'))v-=term();else return v;}}
            double term(){double v=factor();for(;;){if(eat('*'))v*=factor();else if(eat('/'))v/=factor();else return v;}}
            double factor(){
                if(eat('+'))return factor();
                if(eat('-'))return -factor();
                double v;int start=pos;
                if(eat('(')){v=expr2();eat(')');}
                else{while(ch>='0'&&ch<='9'||ch=='.')next();v=Double.parseDouble(s.substring(start,pos));}
                return v;
            }
        }.parse();
    }
    private void toggleVoice(){
        if(passwordField){compView.setText("密码框不支持语音");return;}
        if(voice.isRecording()){voice.stop();compView.setText("识别中…");return;}
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            compView.setText("请先打开输入法设置授予录音权限");
            Intent i=new Intent(this,SettingsActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(i);
            return;
        }
        compView.setText("🎤 正在听…再点语音键结束");
        voice.start(new Voice.Callback(){
            public void onText(String t){ui.post(()->{compView.setText("");if(!t.isEmpty())commit(t);refreshCandidates();});}
            public void onError(String e){ui.post(()->compView.setText(e));}
        });
    }
    public void onStartInput(EditorInfo info,boolean restarting){
        super.onStartInput(info,restarting);
        composing.setLength(0);
        int variation=info.inputType&InputType.TYPE_MASK_VARIATION;
        int cls=info.inputType&InputType.TYPE_MASK_CLASS;
        passwordField=(cls==InputType.TYPE_CLASS_TEXT&&(variation==InputType.TYPE_TEXT_VARIATION_PASSWORD||variation==InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD||variation==InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
            ||(cls==InputType.TYPE_CLASS_NUMBER&&variation==InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        if(passwordField){english=true;if(kb!=null){kb.english=true;kb.mode=0;kb.invalidate();}}
        if(ic()!=null&&!passwordField){
            CharSequence before=ic().getTextBeforeCursor(20,0);
            lastCommitted=before==null?"":before.toString();
        }
        if(kb!=null)refreshCandidates();
    }
}
