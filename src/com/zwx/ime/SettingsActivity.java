package com.zwx.ime;
import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.provider.Settings;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.nio.charset.StandardCharsets;

public class SettingsActivity extends Activity{
    protected void onCreate(Bundle b){
        super.onCreate(b);
        SharedPreferences sp=Prefs.sp(this);
        ScrollView sv=new ScrollView(this);
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48,48,48,48);
        sv.addView(root);
        TextView title=new TextView(this); title.setText("离线拼音·Rust"); title.setTextSize(24);
        root.addView(title);
        TextView sub=new TextView(this);
        sub.setText("拼音整句联想 · 26键/9键 · 手写 · 语音(SenseVoice) 全部本地离线运行\n模型版本："+sp.getString("modelVersion",Updater.MODEL_VERSION));
        root.addView(sub);
        Button enable=new Button(this); enable.setText("1. 启用输入法（系统设置）");
        enable.setOnClickListener(v->startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        root.addView(enable);
        Button pick=new Button(this); pick.setText("2. 切换到本输入法");
        pick.setOnClickListener(v->((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showInputMethodPicker());
        root.addView(pick);
        Button mic=new Button(this); mic.setText("授予录音权限（语音输入用）");
        mic.setOnClickListener(v->requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},1));
        root.addView(mic);
        // theme
        root.addView(label("皮肤：跟随系统 / 浅色 / 深色"));
        RadioGroup rg=new RadioGroup(this); rg.setOrientation(RadioGroup.HORIZONTAL);
        String[] themes={"跟随系统","浅色","深色"};
        for(int i=0;i<3;i++){RadioButton rb=new RadioButton(this);rb.setText(themes[i]);rb.setId(i);rg.addView(rb);}
        rg.check(sp.getInt("theme",0));
        rg.setOnCheckedChangeListener((g,id)->sp.edit().putInt("theme",id).apply());
        root.addView(rg);
        // skins (v2.7.20): fixed color schemes; 0 = follow theme above
        root.addView(label("键盘皮肤（选完重新打开键盘即生效，重启不丢；键盘候选栏右侧 ⚙ 也可换）"));
        RadioGroup skg=new RadioGroup(this); skg.setOrientation(RadioGroup.VERTICAL);
        for(int i=0;i<Skin.NAMES.length;i++){
            LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            RadioButton rb=new RadioButton(this);rb.setText(Skin.NAMES[i]);rb.setId(300+i);
            row.addView(rb);
            Skin pal=i==0?Skin.LIGHT:Skin.SKINS[i-1];
            for(int col:new int[]{pal.bg,pal.key,pal.func,pal.accent}){
                android.view.View sw=new android.view.View(this);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(56,56);
                lp.setMargins(10,6,0,6);sw.setLayoutParams(lp);
                android.graphics.drawable.GradientDrawable gd=new android.graphics.drawable.GradientDrawable();
                gd.setColor(col);gd.setCornerRadius(12);gd.setStroke(2,0xFFB8BDC9);
                sw.setBackground(gd);row.addView(sw);
            }
            skg.addView(row);
        }
        skg.check(300+Prefs.skinId(this));
        skg.setOnCheckedChangeListener((g,id)->Prefs.setSkinId(this,id-300));
        root.addView(skg);
        // layout
        Switch nineSw=new Switch(this); nineSw.setText("默认9键九宫格（关=26键）");
        nineSw.setChecked(sp.getBoolean("nine",false));
        nineSw.setOnCheckedChangeListener((v,c)->sp.edit().putBoolean("nine",c).apply());
        root.addView(nineSw);
        // keyboard height slider (9-key and 26-key, remembered)
        TextView kbhLabel=new TextView(this);
        kbhLabel.setText("键盘高度："+sp.getInt("kbHeight",100)+"%（70%–140%，9键/26键都生效）");
        root.addView(kbhLabel);
        SeekBar kbh=new SeekBar(this);kbh.setMax(70);kbh.setProgress(sp.getInt("kbHeight",100)-70);
        kbh.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int prog,boolean fromUser){
                int pct=70+prog;
                sp.edit().putInt("kbHeight",pct).apply();
                kbhLabel.setText("键盘高度："+pct+"%（70%–140%，9键/26键都生效）");
            }
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        root.addView(kbh);
        // font choice + size (v2.3, applies next time keyboard opens)
        root.addView(label("字体（选完重新打开键盘即生效）"));
        RadioGroup frg=new RadioGroup(this); frg.setOrientation(RadioGroup.VERTICAL);
        String[] fonts={"内置字体（推荐，不受手机主题影响）","系统字体（跟随手机主题，可能变手写体）","系统衬线字体","系统等宽字体"};
        for(int i=0;i<fonts.length;i++){RadioButton rb=new RadioButton(this);rb.setText(fonts[i]);rb.setId(100+i);frg.addView(rb);}
        frg.check(100+sp.getInt("fontChoice",0));
        TextView fontPreview=new TextView(this);
        fontPreview.setText("预览：为什么啊 da ta 123 ABC");
        fontPreview.setTextSize(20);
        frg.setOnCheckedChangeListener((g,id)->{
            sp.edit().putInt("fontChoice",id-100).apply();
            Fonts.reload();fontPreview.setTypeface(Fonts.get(this));
        });
        root.addView(frg);
        root.addView(fontPreview);
        root.addView(label("字号"));
        RadioGroup srg=new RadioGroup(this); srg.setOrientation(RadioGroup.HORIZONTAL);
        int[] scales={90,100,110,120};
        for(int i=0;i<scales.length;i++){RadioButton rb=new RadioButton(this);rb.setText(scales[i]+"%");rb.setId(200+i);srg.addView(rb);}
        int curScale=sp.getInt("fontScale",100);
        for(int i=0;i<scales.length;i++)if(scales[i]==curScale)srg.check(200+i);
        srg.setOnCheckedChangeListener((g,id)->sp.edit().putInt("fontScale",scales[id-200]).apply());
        root.addView(srg);
        // network switch default OFF
        root.addView(label("联网（默认开启；开着本身零请求，只有你点检查更新才只下载词库/模型，绝不上传）"));
        Switch net=new Switch(this); net.setText("允许联网更新模型/词库");
        net.setChecked(Prefs.netEnabled(this));
        TextView status=new TextView(this);
        net.setOnCheckedChangeListener((v,c)->{
            if(c){
                new AlertDialog.Builder(this).setTitle("开启联网？")
                    .setMessage("开启后本身不会联网；只有你点「检查模型更新」时，才从 GitHub 只下载词库/模型文件（HTTPS、哈希校验、失败回滚）。绝不上传打字内容、使用习惯、隐私或设备标识，无遥测。下载时服务器必然能看到连接的 IP 和时间，这是任何下载都避免不了的。")
                    .setPositiveButton("开启",(d,w)->{sp.edit().putBoolean("net",true).apply();status.setText("联网已开启");})
                    .setNegativeButton("取消",(d,w)->net.setChecked(false)).show();
            }else{sp.edit().putBoolean("net",false).apply();status.setText("联网已关闭");}
        });
        root.addView(net);
        Switch wifi=new Switch(this); wifi.setText("仅WiFi时更新");
        wifi.setChecked(sp.getBoolean("wifiOnly",true));
        wifi.setOnCheckedChangeListener((v,c)->sp.edit().putBoolean("wifiOnly",c).apply());
        root.addView(wifi);
        EditText url=new EditText(this);
        url.setHint("更新源清单URL（留空用 GitHub 官方源）");
        url.setText(sp.getString("updateUrl",""));
        root.addView(url);
        Switch lexUp=new Switch(this); lexUp.setText("词库更新（检查更新时下载词库文件，只下载不上传）");
        lexUp.setChecked(Prefs.lexUpdate(this));
        lexUp.setOnCheckedChangeListener((v,c)->sp.edit().putBoolean("lexUpdate",c).commit());
        root.addView(lexUp);
        Switch modelUp=new Switch(this); modelUp.setText("模型升级（语音模型随 App 版本更新）");
        modelUp.setChecked(Prefs.modelUpdate(this));
        modelUp.setOnCheckedChangeListener((v,c)->sp.edit().putBoolean("modelUpdate",c).commit());
        root.addView(modelUp);
        Button upd=new Button(this); upd.setText("检查模型更新");
        upd.setOnClickListener(v->{
            sp.edit().putString("updateUrl",url.getText().toString().trim()).apply();
            status.setText("检查中…");
            Updater.check(this,s->runOnUiThread(()->status.setText(s)));
        });
        root.addView(upd);

        // v2: fuzzy pinyin
        root.addView(label("模糊音（打字容错）"));
        String[][] fuzzies={{"fuzzyZCS","平翘舌 zh/z ch/c sh/s", "true"},{"fuzzyNL","n/l 不分","false"},{"fuzzyNasal","前后鼻音 in/ing en/eng an/ang","true"},{"fuzzyFH","f/h 不分","false"}};
        for(String[] f:fuzzies){
            Switch sw=new Switch(this);sw.setText(f[1]);
            sw.setChecked(sp.getBoolean(f[0],Boolean.parseBoolean(f[2])));
            sw.setOnCheckedChangeListener((v,c)->sp.edit().putBoolean(f[0],c).apply());
            root.addView(sw);
        }
        // v2: sound + vibration
        root.addView(label("按键反馈"));
        Switch sound=new Switch(this);sound.setText("按键音效");
        sound.setChecked(sp.getBoolean("sound",false));
        sound.setOnCheckedChangeListener((v,c)->sp.edit().putBoolean("sound",c).apply());
        root.addView(sound);
        TextView vibLabel=new TextView(this);
        vibLabel.setText("震动强度："+sp.getInt("vib",40)+"（0=关）");
        root.addView(vibLabel);
        SeekBar vib=new SeekBar(this);vib.setMax(100);vib.setProgress(sp.getInt("vib",40));
        vib.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int prog,boolean fromUser){
                sp.edit().putInt("vib",prog).apply();
                vibLabel.setText("震动强度："+prog+"（0=关）");
            }
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        root.addView(vib);
        // v2: vault
        root.addView(label("本地密码库（Keystore 加密，只存本机不联网）"));
        Button vaultBtn=new Button(this);vaultBtn.setText("打开密码库（指纹/锁屏密码解锁）");
        vaultBtn.setOnClickListener(v->startActivity(new Intent(this,VaultActivity.class)));
        root.addView(vaultBtn);
        // v2: backup export/import
        root.addView(label("个人词库备份（本地文件，含选词记忆+快捷短语+设置）"));
        Button exportBtn=new Button(this);exportBtn.setText("导出备份文件");
        exportBtn.setOnClickListener(v->{
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.setType("text/plain");i.putExtra(Intent.EXTRA_TITLE,"ime-backup.txt");
            startActivityForResult(i,11);
        });
        root.addView(exportBtn);
        Button importBtn=new Button(this);importBtn.setText("导入备份文件");
        importBtn.setOnClickListener(v->{
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.setType("text/plain");
            startActivityForResult(i,12);
        });
        root.addView(importBtn);
        // generic-format export of personal lexicon/habits:
        // plain-text pinyin + word + frequency, importable by
        // Baidu / Sogou / Rime. Local file only, never uploaded.
        root.addView(label("个人词库通用格式导出（拼音+词+词频，可导入百度/搜狗/Rime）"));
        String[][] exports={
            {"导出通用词表 TXT（拼音\t词\t词频）","ime-user-words.txt","13"},
            {"导出 Rime 词典（.dict.yaml）","ime-user-words-rime.dict.yaml","14"},
            {"导出百度/搜狗词表 TXT（词 拼音 词频）","ime-user-words-baidu-sogou.txt","15"}};
        for(String[] ex:exports){
            Button eb=new Button(this);eb.setText(ex[0]);
            final String fileTitle=ex[1];final int req=Integer.parseInt(ex[2]);
            eb.setOnClickListener(v->{
                Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.setType("text/plain");i.putExtra(Intent.EXTRA_TITLE,fileTitle);
                startActivityForResult(i,req);
            });
            root.addView(eb);
        }
        root.addView(status);

        // Tools that used to occupy a toolbar row on the keyboard
        // (v2.5.4: row removed to save space; 9/26 switch and hide
        // stay on the candidate row's right end). Tapping queues the
        // tool; it opens when the keyboard next appears on an input box.
        root.addView(label("工具（原键盘工具栏；点后回到输入框打开键盘即打开）"));
        String[][] tools={{"手写","HAND"},{"语音","VOICE"},{"剪贴板","CLIP"},{"短语","PHRASE"},
            {"表情","EMOJI"},{"计算","CALC"},{"游戏键盘","GAME"},{"高度调节","HEIGHT"}};
        for(String[] t:tools){
            Button tb=new Button(this);tb.setText(t[0]);
            final String act=t[1];
            tb.setOnClickListener(v->{
                sp.edit().putString("pendingTool",act).apply();
                Toast.makeText(this,"已选「"+t[0]+"」，点任意输入框打开键盘即打开",Toast.LENGTH_LONG).show();
            });
            root.addView(tb);
        }
        Switch assocSw=new Switch(this);assocSw.setText("智能联想（上屏后联想字词；9键底行「联想」键也可开关）");
        assocSw.setChecked(sp.getBoolean("assoc",true));
        assocSw.setOnCheckedChangeListener((v,c)->sp.edit().putBoolean("assoc",c).apply());
        root.addView(assocSw);
        Switch punctSw=new Switch(this);
        punctSw.setText("整句候选自动带标点（疑问？/感叹！/陈述。；联想里也出标点）");
        punctSw.setChecked(sp.getBoolean("autoPunct",true));
        punctSw.setOnCheckedChangeListener((v,c)->sp.edit().putBoolean("autoPunct",c).apply());
        root.addView(punctSw);
        // handwriting auto-commit (v2.6.4): default ON, 2 seconds
        root.addView(label("手写自动上屏"));
        Switch hwAuto=new Switch(this);
        hwAuto.setText("写好停笔自动上屏首选字（不用再点候选）");
        hwAuto.setChecked(Prefs.hwAutoCommit(this));
        hwAuto.setOnCheckedChangeListener((v,c)->sp.edit().putBoolean("hwAutoCommit",c).apply());
        root.addView(hwAuto);
        TextView hwDelayLabel=new TextView(this);
        hwDelayLabel.setText("停笔多久自动上屏："+(Prefs.hwAutoDelayMs(this)/1000.0)+" 秒（0.5–4 秒）");
        root.addView(hwDelayLabel);
        SeekBar hwDelay=new SeekBar(this);hwDelay.setMax(7);
        hwDelay.setProgress((Prefs.hwAutoDelayMs(this)-500)/500);
        hwDelay.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int prog,boolean fromUser){
                int ms=500+prog*500;
                sp.edit().putInt("hwAutoDelayMs",ms).apply();
                hwDelayLabel.setText("停笔多久自动上屏："+(ms/1000.0)+" 秒（0.5–4 秒）");
            }
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        root.addView(hwDelay);

        root.addView(label("关于与第三方声明"));
        TextView about=new TextView(this);
        String ver;try{ver=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(Exception e){ver="?";}
        about.setText("离线拼音·Rust（Rust引擎版，雾凇词库）v"+ver+"（可与标准版/雾凇版多装）\n"
          +"语音识别：SenseVoiceSmall by FunAudioLLM / Alibaba Group（FunASR Model License v1.1）\n"
          +"模型卡：https://huggingface.co/FunAudioLLM/SenseVoiceSmall\n"
          +"运行时 sherpa-onnx（Apache-2.0）；词库 jieba（MIT）；"
          +"语料 Tatoeba（CC-BY 2.0 FR）；手写数据 MakeMeAHanzi（LGPL/Arphic 条款）；"
          +"内置字体 Noto Sans CJK SC 子集（SIL OFL 1.1）。\n"
          +"全部本地离线运行，打字内容不上传；密码库仅存本机 Keystore 加密。");
        root.addView(about);
        Fonts.apply(sv);setContentView(sv);
    }

    protected void onActivityResult(int req,int res,Intent data){
        if(res!=RESULT_OK||data==null||data.getData()==null)return;
        SharedPreferences sp=Prefs.sp(this);
        try{
            if(req==11){
                StringBuilder sb=new StringBuilder();
                sb.append("IME-BACKUP-V1\n");
                for(String k:new String[]{"userWords","userWordPy","userPhrases","phrases","theme","nine","fuzzyZCS","fuzzyNL","fuzzyNasal","fuzzyFH","sound","vib","kbHeight","hwAutoCommit","hwAutoDelayMs"}){
                    Object v=sp.getAll().get(k);
                    if(v!=null)sb.append(k).append("=").append(String.valueOf(v).replace("\n"," ")).append("\n");
                }
                try(OutputStream os=getContentResolver().openOutputStream(data.getData())){
                    os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                }
                Toast.makeText(this,"备份已导出",Toast.LENGTH_SHORT).show();
            }else if(req>=13&&req<=15){
                String content=buildWordExport(req);
                try(OutputStream os=getContentResolver().openOutputStream(data.getData())){
                    os.write(content.getBytes(StandardCharsets.UTF_8));
                }
                Toast.makeText(this,"个人词库已导出（"+exportWordCount+" 条）",Toast.LENGTH_SHORT).show();
            }else if(req==12){
                String text;
                try(InputStream is=getContentResolver().openInputStream(data.getData());
                    ByteArrayOutputStream bos=new ByteArrayOutputStream()){
                    byte[] buf=new byte[8192];int n;while((n=is.read(buf))>0)bos.write(buf,0,n);
                    text=new String(bos.toByteArray(),StandardCharsets.UTF_8);
                }
                if(!text.startsWith("IME-BACKUP-V1")){Toast.makeText(this,"不是有效的备份文件",Toast.LENGTH_SHORT).show();return;}
                SharedPreferences.Editor ed=sp.edit();
                for(String line:text.split("\n")){
                    int eq=line.indexOf('=');if(eq<0)continue;
                    String k=line.substring(0,eq),v=line.substring(eq+1);
                    switch(k){
                        case "userWords": case "userWordPy": case "userPhrases": case "phrases": ed.putString(k,v);break;
                        case "theme": case "vib": case "kbHeight": try{ed.putInt(k,Integer.parseInt(v.trim()));}catch(Exception ignored){}break;
                        case "nine": case "fuzzyZCS": case "fuzzyNL": case "fuzzyNasal": case "fuzzyFH": case "sound":
                            ed.putBoolean(k,Boolean.parseBoolean(v.trim()));break;
                    }
                }
                ed.apply();
                Toast.makeText(this,"备份已导入，重启输入法生效",Toast.LENGTH_SHORT).show();
            }
        }catch(Exception e){Toast.makeText(this,"操作失败："+e.getMessage(),Toast.LENGTH_SHORT).show();}
    }
    private int exportWordCount=0;
    /** Personal lexicon/habits as plain text: pinyin + word +
     *  frequency (learned counts + shortcut phrases). Pinyin is
     *  looked up in the bundled lexicon (per-character fallback).
     *  Formats: 13 generic TSV, 14 Rime .dict.yaml,
     *  15 Baidu/Sogou custom-dictionary txt. */
    private String buildWordExport(int format)throws IOException{
        SharedPreferences sp=Prefs.sp(this);
        Map<String,Integer> words=new LinkedHashMap<>();
        for(String kv:sp.getString("userWords","").split(";")){
            String[] p=kv.split("=");
            if(p.length==2&&!p[0].isEmpty())try{
                words.merge(p[0],Integer.parseInt(p[1]),Integer::sum);
            }catch(Exception ignored){}
        }
        // personal learned phrases (v2.7.11) with stored readings
        Map<String,String> phrasePyOf=new HashMap<>();
        for(String kv:sp.getString("userPhrases","").split(";")){
            int eq=kv.indexOf('=');if(eq<0)continue;
            String[] v=kv.substring(eq+1).split(":");
            if(v.length!=2)continue;
            try{words.merge(kv.substring(0,eq),Integer.parseInt(v[0]),Integer::sum);
                phrasePyOf.put(kv.substring(0,eq),v[1].replace("'"," "));}
            catch(Exception ignored){}
        }
        for(String ph:sp.getString("phrases","").split("\u0002"))
            if(!ph.trim().isEmpty())words.merge(ph.trim(),1,Integer::sum);
        // v2.7.36 governance words are personal dictionary too:
        // pinned candidates and correction-ledger taught words
        for(String w:sp.getString("candPins","").split(";"))
            if(!w.isEmpty())words.merge(w,5,Integer::sum);
        for(String kv:sp.getString("correctionLedger","").split(";")){
            String[] pp=kv.split("\\|");
            if(pp.length==4&&!pp[2].isEmpty())
                words.merge(pp[2],5,Integer::sum);
        }
        // pinyin lookup: stream the bundled lexicon once, keep only
        // words we need (plus single chars for the fallback)
        Set<String> need=new HashSet<>();
        for(String w:words.keySet()){
            need.add(w);
            for(int i=0;i<w.length();i++)need.add(w.substring(i,i+1));
        }
        Map<String,String> pyOf=new HashMap<>();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(
                new GZIPInputStream(getAssets().open("lexicon.tsv.gz")),StandardCharsets.UTF_8))){
            String line;
            while((line=r.readLine())!=null){
                String[] p=line.split("\t");
                if(p.length>=2&&need.contains(p[0])&&!pyOf.containsKey(p[0]))
                    pyOf.put(p[0],p[1]);
            }
        }catch(Exception ignored){/* export still works, pinyin may be blank */}
        List<String[]> rows=new ArrayList<>(); // word, pinyin(spaced), freq
        for(Map.Entry<String,Integer> e:words.entrySet()){
            String w=e.getKey(),py=phrasePyOf.getOrDefault(w,pyOf.get(w));
            if(py==null){
                if(w.matches("[A-Za-z][A-Za-z' ]*"))py=w.toLowerCase(Locale.ROOT);
                else{
                    StringBuilder sb=new StringBuilder();boolean ok=true;
                    for(int i=0;i<w.length();i++){
                        String cp=pyOf.get(w.substring(i,i+1));
                        if(cp==null){ok=false;break;}
                        if(sb.length()>0)sb.append(' ');
                        sb.append(cp);
                    }
                    py=ok?sb.toString():"";
                }
            }
            rows.add(new String[]{w,py,String.valueOf(Math.max(1,e.getValue()))});
        }
        rows.sort((a,b)->{
            int c=Integer.compare(Integer.parseInt(b[2]),Integer.parseInt(a[2]));
            return c!=0?c:a[0].compareTo(b[0]);
        });
        exportWordCount=rows.size();
        StringBuilder sb=new StringBuilder();
        if(format==14){
            sb.append("---\nname: ime_user_words\nversion: \"1.0\"\nsort: by_weight\n...\n");
            for(String[] r:rows)
                sb.append(r[0]).append('\t').append(r[1]).append('\t').append(r[2]).append('\n');
        }else if(format==15){
            for(String[] r:rows)
                sb.append(r[0]).append(' ').append(r[1].replace(" ",""))
                  .append(' ').append(r[2]).append('\n');
        }else{
            sb.append("# 个人词库通用词表：拼音\t词\t词频（离线拼音输入法导出，可导入百度/搜狗/Rime）\n");
            for(String[] r:rows)
                sb.append(r[1].replace(" ","")).append('\t').append(r[0])
                  .append('\t').append(r[2]).append('\n');
        }
        return sb.toString();
    }
    private TextView label(String t){TextView tv=new TextView(this);tv.setText(t);tv.setPadding(0,36,0,8);return tv;}
}
