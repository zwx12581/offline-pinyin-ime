package com.zwx.ime;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Pinyin lattice decoder: Viterbi over syllable lattice + unigram log-freq
 *  + bigram bonus (prev word + candidate forming a lexicon word / known collocation)
 *  + user-learned frequency. Context = last committed text. */
public class Engine {
    public static class Entry { public String word; public String[] syl; public String py; public double score;
        Entry(String w,String[] s,double sc){word=w;syl=s;py=String.join("",s);score=sc;} }
    /** Candidate + how many composing characters (pinyin letters in
     *  26-key, digit-code chars in 9-key) it consumes. A candidate that
     *  covers only the first word of a long composing string must commit
     *  just that part and KEEP the remaining pinyin composing (Baidu
     *  behaviour); discarding the remainder truncated whole sentences
     *  to the first one or two characters (v2.3.0 field bug). */
    public static class Cand { public String text; public int consumed;
        public Cand(String t,int c){text=t;consumed=c;} }
    // Lexicon is loaded on a background thread while the UI thread may
    // already query candidates (e.g. tapping the 9/26-key switch right
    // after opening the keyboard). Publishing half-built HashMaps caused
    // ConcurrentModificationException on the UI thread = IME crash.
    // Fix: build into local maps, publish atomically, queries return
    // empty until ready.
    private volatile Map<String,List<Entry>> byPy=Collections.emptyMap();
    private volatile Map<String,Entry> byWord=Collections.emptyMap();
    private volatile Set<String> syllables=Collections.emptySet();
    private volatile boolean ready=false;
    public boolean isReady(){return ready;}
    private final Map<String,Integer> userCount=new java.util.concurrent.ConcurrentHashMap<>();
    private volatile Map<String,Double> bigram=Collections.emptyMap();
    private final Set<String> hotwords=Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    // v2: fuzzy pinyin toggles
    public boolean fuzzyZCS=true, fuzzyNL=false, fuzzyNasal=true, fuzzyFH=false;
    private Map<String,List<Entry>> byFuzzy=null; private String fuzzyKey="";
    private Map<String,List<Entry>> byInitials=null;
    private volatile List<String> englishWords=Collections.emptyList();
    public void loadEnglish(InputStream in)throws IOException{List<String> out=new ArrayList<>();BufferedReader r=new BufferedReader(new InputStreamReader(in,"UTF-8"));String l;while((l=r.readLine())!=null){l=l.trim();if(!l.isEmpty())out.add(l);}r.close();englishWords=out;}
    private String fuzzyNorm(String py){
        String t=py;
        if(fuzzyZCS)t=t.replace("zh","z").replace("ch","c").replace("sh","s");
        if(fuzzyNasal)t=t.replace("ing","in").replace("eng","en").replace("ang","an").replace("iang","ian").replace("uang","uan");
        if(fuzzyNL)t=t.replace('l','n');
        if(fuzzyFH)t=t.replace('f','h');
        return t;
    }
    private synchronized Map<String,List<Entry>> fuzzyIndex(){
        String key=fuzzyZCS+","+fuzzyNL+","+fuzzyNasal+","+fuzzyFH;
        if(byFuzzy!=null&&key.equals(fuzzyKey))return byFuzzy;
        fuzzyKey=key; byFuzzy=new HashMap<>();
        if(!(fuzzyZCS||fuzzyNL||fuzzyNasal||fuzzyFH))return byFuzzy;
        for(List<Entry> es:byPy.values())for(Entry e:es){
            String n=fuzzyNorm(e.py);
            if(!n.equals(e.py))byFuzzy.computeIfAbsent(n,k->new ArrayList<>()).add(e);
        }
        for(List<Entry> l:byFuzzy.values())l.sort((a,b)->Double.compare(b.score,a.score));
        return byFuzzy;
    }
    private synchronized Map<String,List<Entry>> initialsIndex(){
        if(byInitials!=null)return byInitials;
        byInitials=new HashMap<>();
        for(Entry e:byWord.values()){
            if(e.syl.length<2)continue;
            StringBuilder sb=new StringBuilder();
            for(String sy:e.syl)if(!sy.isEmpty())sb.append(sy.charAt(0));
            byInitials.computeIfAbsent(sb.toString(),k->new ArrayList<>()).add(e);
        }
        for(List<Entry> l:byInitials.values())l.sort((a,b)->Double.compare(b.score,a.score));
        return byInitials;
    }
    /** span lookup: exact entries, plus fuzzy entries (penalty handled by caller via marker list) */
    private final Set<Entry> fuzzyEntries=Collections.newSetFromMap(new IdentityHashMap<>());
    private List<Entry> spanEntries(String span,boolean[] fuzzyHit){
        List<Entry> exact=byPy.get(span);
        List<Entry> fz=fuzzyIndex().get(fuzzyNorm(span));
        fuzzyEntries.clear();
        if(fz==null||fz.isEmpty()){fuzzyHit[0]=false;return exact;}
        if(exact==null){fuzzyHit[0]=true;fuzzyEntries.addAll(fz);return fz;}
        fuzzyHit[0]=false;
        List<Entry> merged=new ArrayList<>(exact);
        for(Entry e:fz)if(!merged.contains(e)){merged.add(e);fuzzyEntries.add(e);}
        return merged;
    }
    /** English candidates for mixed input: exact word first, then prefix completions. */
    public List<String> englishCandidates(String input,int limit){
        List<String> out=new ArrayList<>();
        if(input==null||input.length()<2)return out;
        for(String w:englishWords)if(w.equals(input)){out.add(w);break;}
        for(String w:englishWords){if(w.startsWith(input)&&!w.equals(input)){out.add(w);if(out.size()>=limit)break;}}
        return out;
    }
    /** Swipe decoding: word pinyin / english word as subsequence of swipe path, same first/last letter. */
    public List<String> swipeCandidates(String path,String prev,int limit){
        if(!ready)return new ArrayList<>();
        LinkedHashMap<String,Double> cand=new LinkedHashMap<>();
        if(path==null||path.length()<3)return new ArrayList<>();
        List<Object[]> scored=new ArrayList<>();
        for(List<Entry> es:byPy.values()){
            Entry e=es.get(0);
            if(e.py.length()>=3&&e.py.charAt(0)==path.charAt(0)&&e.py.charAt(e.py.length()-1)==path.charAt(path.length()-1)&&isSubseq(e.py,path))
                scored.add(new Object[]{e.word,score(e,prev)-0.35*Math.abs(path.length()-e.py.length())});
        }
        for(int i=0;i<englishWords.size();i++){
            String w=englishWords.get(i);
            if(w.length()>=3&&w.charAt(0)==path.charAt(0)&&w.charAt(w.length()-1)==path.charAt(path.length()-1)&&isSubseq(w,path))
                scored.add(new Object[]{w,-2.0-0.01*i-0.35*Math.abs(path.length()-w.length())});
        }
        scored.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        for(Object[] o:scored){cand.putIfAbsent((String)o[0],(Double)o[1]);if(cand.size()>=limit)break;}
        return new ArrayList<>(cand.keySet());
    }
    private boolean isSubseq(String needle,String hay){
        int i=0,miss=0;
        for(int j=0;j<hay.length()&&i<needle.length();j++){
            if(hay.charAt(j)==needle.charAt(i))i++;
        }
        if(i==needle.length())return true;
        // allow one skipped letter in needle (e.g. double letter in hello)
        for(int skip=1;skip<needle.length()-1;skip++){
            String n2=needle.substring(0,skip)+needle.substring(skip+1);
            int k=0;for(int j=0;j<hay.length()&&k<n2.length();j++)if(hay.charAt(j)==n2.charAt(k))k++;
            if(k==n2.length())return true;
        }
        return false;
    }
    /** Pinyin typo correction variants: transposition, deletion, dedupe. */
    private List<String> corrections(String py){
        LinkedHashSet<String> out=new LinkedHashSet<>();
        for(int i=0;i+1<py.length();i++){char[] c=py.toCharArray();char t=c[i];c[i]=c[i+1];c[i+1]=t;out.add(new String(c));}
        for(int i=0;i<py.length();i++)out.add(py.substring(0,i)+py.substring(i+1));
        out.remove(py);return new ArrayList<>(out);
    }
    public void setHotwords(Collection<String> h){hotwords.clear();if(h!=null)hotwords.addAll(h);}
    public void loadBigram(InputStream gz)throws IOException{Map<String,Double> m=new HashMap<>();BufferedReader r=new BufferedReader(new InputStreamReader(new GZIPInputStream(gz),"UTF-8"));String l;while((l=r.readLine())!=null){String[] p=l.split("\t");if(p.length>=3)m.put(p[0]+"\u0001"+p[1],Double.parseDouble(p[2]));}r.close();bigram=m;}
    // function-word context rules: prevChar -> boosted chars for a syllable
    private static final Map<String,String> CTX=new HashMap<>();
    static{
        // de/di/de handled in scoring via prev word class below
    }
    public void load(InputStream gz) throws IOException{
        Map<String,List<Entry>> py=new TreeMap<>();
        Map<String,Entry> word=new HashMap<>();
        Set<String> syl=new HashSet<>();
        BufferedReader r=new BufferedReader(new InputStreamReader(new GZIPInputStream(gz),"UTF-8"));
        String line;
        while((line=r.readLine())!=null){
            String[] p=line.split("\t"); if(p.length<3) continue;
            String[] sy=p[1].split(" ");
            Entry e=new Entry(p[0],sy,Double.parseDouble(p[2]));
            py.computeIfAbsent(e.py,k->new ArrayList<>()).add(e);
            word.putIfAbsent(e.word,e);
            for(String x:sy) syl.add(x);
        }
        r.close();
        addExtra(py,word,syl);
        for(List<Entry> l:py.values()) l.sort((a,b)->Double.compare(b.score,a.score));
        // atomic publish: UI queries never see a half-built lexicon
        byPy=py; byWord=word; syllables=syl;
        synchronized(this){byFuzzy=null;byInitials=null;byCode=null;}
        ready=true;
    }

    /** Polyphonic single chars (lexicon carries one reading per word)
     *  and common spoken collocations the corpus lexicon misses or
     *  underweights (吃糖/买菜/唱歌/超市...). Without these the decoder
     *  picks same-sound strangers (池塘 for 吃糖, 买才 for 买菜) and
     *  common readings simply do not exist (长 chang, 行 hang).
     *  Format: word syllables score; existing entries are raised to
     *  at least the given score, never lowered. */
    private static final String[] EXTRA={
        "长 chang -8.6","行 hang -9.2","乐 yue -10.2","重 chong -9.8","还 huan -8.8",
        "都 du -8.2","为 wei -6.2","得 dei -7.4","着 zhao -9.4","发 fa -7.2",
        "少 shao -8.0","教 jiao -7.6","觉 jiao -9.6","空 kong -8.4","藏 zang -10.4",
        "薄 bo -11.2","系 ji -10.6","结 jie -9.0","散 san -9.2","盛 cheng -11.4",
        "省 xing -10.8","曾 zeng -9.6","参 shen -11.0","差 chai -10.6","差 ci -11.4",
        "朝 zhao -10.2","调 tiao -9.8","转 zhuan -8.6","量 liang -9.0","难 nan -7.8",
        "看 kan -6.4","好 hao -6.2","恶 wu -11.6","中 zhong -5.4","间 jian -7.8",
        "更 geng -6.8","便 pian -9.8","强 qiang -8.2","劲 jing -11.2","率 shuai -11.0",
        "泊 bo -11.8","迫 pai -11.6","亲 qing -11.2","切 qie -10.2","数 shu -9.0",
        "载 zai -10.4","折 she -11.4","铺 pu -10.2","啊 a -5.6","嗯 en -7.2","嗯 ng -8.4",
        "吃糖 chi tang -7.6","买菜 mai cai -7.6","唱歌 chang ge -7.2","超市 chao shi -7.8",
        "张三 zhang san -8.2","上网 shang wang -8.0","在家上网 zai jia shang wang -8.6",
        "来晚了 lai wan le -7.2","上车 shang che -7.2","长大 zhang da -7.2","很长 hen chang -7.6",
        "买个 mai ge -7.4","为什么啊 wei shen me a -7.2","晚上好 wan shang hao -7.4",
        "早上好 zao shang hao -7.4","我爱你 wo ai ni -6.8","我爱 wo ai -7.0","爱我 ai wo -7.6","很冷 hen leng -7.2",
        "去超市 qu chao shi -8.0","买手机 mai shou ji -8.0","打电话 da dian hua -7.4",
        "发微信 fa wei xin -8.0","看电视 kan dian shi -8.0","玩游戏 wan you xi -8.0",
        "打游戏 da you xi -7.8","点外卖 dian wai mai -8.2","叫外卖 jiao wai mai -8.2",
        "上班了 shang ban le -8.0","下班了 xia ban le -8.0","回家了 hui jia le -7.8",
        "吃饭了 chi fan le -7.8","睡觉了 shui jiao le -7.8","起床了 qi chuang le -8.0",
        "洗澡了 xi zao le -8.4","出门了 chu men le -8.2","到家了 dao jia le -8.0",
        "知道了 zhi dao le -7.2","没问题 mei wen ti -7.2","没关系 mei guan xi -7.2",
        "对不起 dui bu qi -7.2","谢谢你 xie xie ni -7.2","辛苦了 xin ku le -8.0",
        "太好了 tai hao le -7.6","真的吗 zhen de ma -7.8","怎么样 zen me yang -7.4",
        "多少钱 duo shao qian -7.4","在哪里 zai na li -7.6","怎么走 zen me zou -8.0",
        "我饿了 wo e le -8.0","我累了 wo lei le -8.0","我困了 wo kun le -8.2",
        "好想你 hao xiang ni -8.4","想你了 xiang ni le -8.2","喜欢你 xi huan ni -7.8",
        "明天见 ming tian jian -7.8","晚安 wan an -8.0","早安 zao an -8.2",
        "加油 jia you -8.0","集合 ji he -8.6","撤退 che tui -9.2","打团 da tuan -9.0",
        "开黑 kai hei -9.4","上分 shang fen -9.4","吃鸡 chi ji -9.2","王者 wang zhe -8.8",
        "原神 yuan shen -9.0","抖音 dou yin -8.6","微信 wei xin -7.8","支付宝 zhi fu bao -8.4",
        "快递 kuai di -8.4","外卖 wai mai -8.2","奶茶 nai cha -8.4","火锅 huo guo -8.6",
        "烧烤 shao kao -8.8","啤酒 pi jiu -8.8","咖啡 ka fei -8.6","可乐 ke le -8.8",
        "手机 shou ji -7.6","电脑 dian nao -8.2","耳机 er ji -8.8","充电器 chong dian qi -9.0",
        "下雨了 xia yu le -8.2","天晴了 tian qing le -8.6","降温了 jiang wen le -8.8",
        "热死了 re si le -8.8","冷死了 leng si le -8.8","饿死了 e si le -8.8",
        "累死了 lei si le -8.8","困死了 kun si le -9.0","忙死了 mang si le -9.0",
    };
    private void addExtra(Map<String,List<Entry>> py,Map<String,Entry> word,Set<String> syl){
        for(String row:EXTRA){
            String[] p=row.split(" ");
            double sc=Double.parseDouble(p[p.length-1]);
            String[] sy=Arrays.copyOfRange(p,1,p.length-1);
            String key=String.join("",sy);
            List<Entry> es=py.computeIfAbsent(key,k->new ArrayList<>());
            Entry found=null;
            for(Entry e:es)if(e.word.equals(p[0])){found=e;break;}
            if(found!=null){if(sc>found.score)found.score=sc;}
            else{
                Entry e=new Entry(p[0],sy,sc);
                es.add(e);
                // byWord keeps the strongest entry per word
                Entry cur=word.get(p[0]);
                if(cur==null||sc>cur.score)word.put(p[0],e);
            }
            for(String x:sy)syl.add(x);
        }
    }
    public int size(){return byWord.size();}
    public void setUserCount(Map<String,Integer> m){userCount.clear();userCount.putAll(m);}
    public void learn(String w){userCount.merge(w,1,Integer::sum);}
    public Map<String,Integer> userCounts(){return new HashMap<>(userCount);}

    private double score(Entry e,String prev){
        double s=e.score;
        Integer u=userCount.get(e.word);
        if(u!=null) s+=1.5+Math.min(6.0,1.8*Math.log1p(u)); // personal memory = top priority
        if(hotwords.contains(e.word)) s+=0.4; // online hotwords: capped, never override user habit
        if(prev!=null&&!prev.isEmpty()){
            // bigram: prev tail + this word forms a known longer word => strong collocation
            for(int k=Math.min(3,prev.length());k>=1;k--){
                String combo=prev.substring(prev.length()-k)+e.word;
                Entry c=byWord.get(combo);
                if(c!=null){ s+=2.0+0.3*k; break; }
            }
            // strongest bigram over all prev-tail lengths, capped: the
            // raw 0.7*log1p(count) weight (up to ~5.5) swamped unigram
            // frequency and flipped common words to corpus strangers
            double bestBg=0;
            for(int k=Math.min(4,prev.length());k>=1;k--){
                Double bg=bigram.get(prev.substring(prev.length()-k)+"\u0001"+e.word);
                if(bg!=null&&bg>bestBg)bestBg=bg;
            }
            s+=Math.min(3.2,bestBg);
            s+=contextRule(prev,e.word);
        }
        // prefer longer words slightly (fewer segments = more coherent)
        s+=0.4*(e.word.length()-1);
        return s;
    }
    private double contextRule(String prev,String w){
        char last=prev.charAt(prev.length()-1);
        // 的/地/得
        if(w.equals("的")){ if("我你他她它这那谁好大小新旧".indexOf(last)>=0) return 1.6; }
        if(w.equals("地")){ if("慢慢快好好轻轻悄悄渐渐".indexOf(last)>=0) return 1.8; }
        if(w.equals("得")){ if("跑走说做看听写打吃喝玩累忙".indexOf(last)>=0) return 1.8; }
        // 在/再
        if(w.equals("再")){ if("不没别要想会能请".indexOf(last)>=0) return 1.6; }
        if(w.equals("在")){ if("正现存放坐站躺".indexOf(last)>=0) return 1.2; }
        // 他/她/它 after verbs of saying etc. keep neutral; 她 boosted after 女/姐/妹/妈/姑娘
        if(w.equals("她")&&"女姐妹妈婆姨".indexOf(last)>=0) return 2.0;
        if(w.equals("它")&&"猫狗鸟鱼车书手机电脑".indexOf(last)>=0) return 1.5;
        // sentence-final particles after question words
        if(w.equals("啊")&&"么呢吧呀谁哪".indexOf(last)>=0) return 3.4;
        if(w.equals("吗")&&"么".indexOf(last)>=0) return -1.5;
        if(w.equals("呢")&&"么".indexOf(last)>=0) return 1.2;
        // common verb-object endings
        if(w.equals("菜")&&last=='买') return 2.0;
        if(w.equals("糖")&&last=='吃') return 2.0;
        if(w.equals("歌")&&last=='唱') return 2.0;
        if(w.equals("车")&&"上开坐骑".indexOf(last)>=0) return 1.8;
        if(w.equals("饭")&&"吃做".indexOf(last)>=0) return 1.6;
        if(w.equals("觉")&&last=='睡') return 2.0;
        if(w.equals("门")&&"开关出进".indexOf(last)>=0) return 1.4;
        return 0;
    }
    /** Viterbi best sentence for full pinyin string. Returns list of words. */
    public List<String> decodeBest(String py,String prev){
        if(!ready||py==null||py.isEmpty())return Collections.emptyList();
        int n=py.length();
        double[] dp=new double[n+1]; Arrays.fill(dp,-1e18); dp[0]=0;
        int[] back=new int[n+1]; String[] bw=new String[n+1]; String[] ctx=new String[n+1]; ctx[0]=prev==null?"":prev;
        for(int i=0;i<n;i++){
            if(dp[i]<=-1e17) continue;
            String curPrev = ctx[i];
            for(int j=i+1;j<=Math.min(n,i+24);j++){
                boolean[] fh=new boolean[1];
                List<Entry> es=spanEntries(py.substring(i,j),fh);
                if(es==null) continue;
                int lim=Math.min(es.size(),14);
                for(int t=0;t<lim;t++){
                    Entry e=es.get(t);
                    double sc=dp[i]+score(e,curPrev)-0.95-(e.py.length()==1?1.4:0)-(fuzzyEntries.contains(e)?3.2:0); // segment + fuzzy penalty (fuzzy must never beat an exact reading: 张三 not 赞赏)
                    if(sc>dp[j]){dp[j]=sc;back[j]=i;bw[j]=e.word;ctx[j]=(ctx[i]==null?"":ctx[i])+e.word;}
                }
            }
        }
        if(dp[n]<=-1e17) return Collections.emptyList();
        LinkedList<String> out=new LinkedList<>();
        for(int j=n;j>0;j=back[j]) out.addFirst(bw[j]);
        return out;
    }
    /** Candidate list: best sentence first, then first-word alternatives, then partial matches. */
    public List<String> candidates(String py,String prev,int limit){
        List<String> out=new ArrayList<>();
        for(Cand c:candidatesC(py,prev,limit))out.add(c.text);
        return out;
    }
    public List<Cand> candidatesC(String py,String prev,int limit){
        if(!ready||py==null||py.isEmpty())return new ArrayList<>();
        LinkedHashMap<String,Cand> cand=new LinkedHashMap<>();
        List<String> best=decodeBest(py,prev);
        if(!best.isEmpty()) cand.put(String.join("",best),new Cand(String.join("",best),py.length()));
        else if(py.length()>2){
            // whole-sentence fallback: decode the longest prefix and
            // complete the incomplete tail, so the first candidate is
            // the whole sentence (space commits it all) instead of a
            // one/two-character first word. If the tail cannot be
            // completed, the decoded head is the first candidate and
            // only the tail stays composing.
            for(int cut=py.length()-1;cut>=1;cut--){
                List<String> pre=decodeBest(py.substring(0,cut),prev);
                if(pre.isEmpty())continue;
                String head=String.join("",pre), tail=py.substring(cut);
                Entry comp=null; double compScore=-1e18; int scanned=0;
                if(byPy instanceof TreeMap){
                    for(Map.Entry<String,List<Entry>> en:((TreeMap<String,List<Entry>>)byPy).tailMap(tail).entrySet()){
                        if(!en.getKey().startsWith(tail))break;
                        Entry e=en.getValue().get(0);
                        double sc=score(e,(prev==null?"":prev)+head);
                        if(sc>compScore){compScore=sc;comp=e;}
                        if(++scanned>300)break;
                    }
                }
                if(comp!=null)cand.put(head+comp.word,new Cand(head+comp.word,py.length()));
                else cand.put(head,new Cand(head,cut));
                break;
            }
        }
        // first-word candidates (exact span prefixes that are valid words)
        List<Object[]> scored=new ArrayList<>();
        for(int j=1;j<=Math.min(py.length(),24);j++){
            List<Entry> es=byPy.get(py.substring(0,j));
            if(es==null) continue;
            boolean full=(j==py.length());
            for(int t=0;t<Math.min(es.size(),full?30:8);t++){
                Entry e=es.get(t);
                double s=score(e,prev)-0.4*(e.word.length()-1)+(full?0:-1.5-0.1*(py.length()-j)); // exact-span candidates rank by frequency, no length bonus
                scored.add(new Object[]{e.word,s,j});
            }
        }
        // prefix (incomplete syllable) matches: words whose py starts with input
        if(py.length()>=2&&byPy instanceof TreeMap){
            int added=0;
            for(Map.Entry<String,List<Entry>> en:((TreeMap<String,List<Entry>>)byPy).tailMap(py).entrySet()){
                if(!en.getKey().startsWith(py))break;
                if(en.getKey().length()>py.length()){
                    Entry e=en.getValue().get(0);
                    scored.add(new Object[]{e.word,score(e,prev)-5.0,py.length()}); // prefix completions after exact readings
                    if(++added>400) break;
                }
            }
        }
        // jianpin / initials (e.g. zwx -> words with initials z,w,x)
        if(py.length()>=2){
            List<Entry> ini=initialsIndex().get(py);
            if(ini!=null)for(int t=0;t<Math.min(ini.size(),10);t++){Entry e=ini.get(t);scored.add(new Object[]{e.word,score(e,prev)-2.2,py.length()});}
        }
        scored.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        for(Object[] o:scored){
            cand.putIfAbsent((String)o[0],new Cand((String)o[0],(Integer)o[2]));
            if(cand.size()>=limit) break;
        }
        // typo correction: ONLY when the exact pinyin does not decode
        // at all. Running it always inserted deletion variants (zhang
        // -> hang 杭) as candidate #2 and buried the common readings.
        if(py.length()>=3&&best.isEmpty()){
            for(String v:corrections(py)){
                List<String> cb=decodeBest(v,prev);
                if(!cb.isEmpty()){
                    String joined=String.join("",cb);
                    cand.putIfAbsent(joined,new Cand(joined,py.length()));
                    break;
                }
            }
        }
        // english mixed input: exact/prefix english words after Chinese candidates
        for(String w:englishCandidates(py,4))cand.putIfAbsent(w,new Cand(w,py.length()));
        List<Cand> out=new ArrayList<>(cand.values());
        return out.size()>limit+4?out.subList(0,limit+4):out;
    }
    /** 9-key: digit code -> candidates. Code from pinyin letters mapping. */
    public static String digitCode(String py){
        StringBuilder sb=new StringBuilder();
        for(char c:py.toCharArray()){
            if(c>='a'&&c<='c')sb.append('2'); else if(c<='f')sb.append('3');
            else if(c<='i')sb.append('4'); else if(c<='l')sb.append('5');
            else if(c<='o')sb.append('6'); else if(c<='s')sb.append('7');
            else if(c<='v')sb.append('8'); else sb.append('9');
        }
        return sb.toString();
    }
    private Map<String,List<Entry>> byCode;
    private synchronized void ensureByCode(){
        if(byCode!=null)return;
        byCode=new TreeMap<>();
        for(List<Entry> es:byPy.values()) for(Entry e:es)
            byCode.computeIfAbsent(digitCode(e.py),k->new ArrayList<>()).add(e);
        for(List<Entry> l:byCode.values()) l.sort((a,b)->Double.compare(b.score,a.score));
    }
    /** 9-key sentence decoding: Viterbi over digit-code segments, so a long
     *  continuous code (whole sentence typed without picking words) still
     *  yields candidates instead of an empty bar. Returns best entries. */
    private String cache9Code=null,cache9Prev=null; private List<Entry> cache9Best=null;
    public List<Entry> decodeBest9(String code,String prev){return decodeBest9(code,prev,null);}
    /** Forced syllables (start index in digit code -> syllable the user
     *  explicitly tapped in the left column). Without this, picking a
     *  same-code option (da->fa, both digit code 32) changed nothing:
     *  the digit string was identical, so decoding kept picking the
     *  original syllable and the tap looked dead (v2.3.1 field bug).
     *  A forced span must decode as exactly that syllable; no word may
     *  cross its boundaries. */
    public synchronized List<Entry> decodeBest9(String code,String prev,Map<Integer,String> forced){
        if(!ready||code==null||code.isEmpty())return Collections.emptyList();
        boolean hasForced=forced!=null&&!forced.isEmpty();
        if(!hasForced&&code.equals(cache9Code)&&(prev==null?"":prev).equals(cache9Prev)&&cache9Best!=null)return cache9Best;
        ensureByCode();
        int n=code.length();
        double[] dp=new double[n+1]; Arrays.fill(dp,-1e18); dp[0]=0;
        int[] back=new int[n+1]; Entry[] bw=new Entry[n+1]; String[] ctx=new String[n+1];
        ctx[0]=prev==null?"":prev;
        for(int i=0;i<n;i++){
            if(dp[i]<=-1e17) continue;
            for(int j=i+1;j<=Math.min(n,i+24);j++){
                if(hasForced&&!forcedSpanOk(forced,i,j))continue;
                List<Entry> es=byCode.get(code.substring(i,j));
                if(es==null) continue;
                String forcedSyl=hasForced?forced.get(i):null;
                int lim=forcedSyl!=null?es.size():Math.min(es.size(),14);
                for(int t=0;t<lim;t++){
                    Entry e=es.get(t);
                    if(forcedSyl!=null&&!(e.syl.length==1&&e.syl[0].equals(forcedSyl)))continue;
                    double sc=dp[i]+score(e,ctx[i])-0.95-(e.py.length()==1?1.4:0);
                    if(sc>dp[j]){dp[j]=sc;back[j]=i;bw[j]=e;ctx[j]=ctx[i]+e.word;}
                }
            }
        }
        if(dp[n]<=-1e17){
            if(!hasForced){cache9Code=code;cache9Prev=prev==null?"":prev;cache9Best=Collections.emptyList();}
            return Collections.emptyList();
        }
        LinkedList<Entry> out=new LinkedList<>();
        for(int j=n;j>0;j=back[j]) out.addFirst(bw[j]);
        if(!hasForced){cache9Code=code;cache9Prev=prev==null?"":prev;cache9Best=out;}
        return out;
    }
    /** Transition i->j must not cross a forced syllable span, and a
     *  transition starting at a forced span must cover exactly it. */
    private static boolean forcedSpanOk(Map<Integer,String> forced,int i,int j){
        for(Map.Entry<Integer,String> en:forced.entrySet()){
            int s=en.getKey(),e=s+en.getValue().length();
            if(i==s){if(j!=e)return false;}
            else if(i<s&&j>s)return false;
            else if(i>s&&i<e)return false;
        }
        return true;
    }
    /** Does entry e placed at code offset 0 respect forced spans inside
     *  the consumed range [0,consumed)? Spans starting at/after the
     *  consumed range stay composing and are fine. */
    private static boolean entryRespectsForced(Entry e,int consumed,Map<Integer,String> forced){
        if(forced==null||forced.isEmpty())return true;
        for(Map.Entry<Integer,String> en:forced.entrySet()){
            int s=en.getKey(),end=s+en.getValue().length();
            if(s>=consumed)continue;
            if(end>consumed)return false;
            int off=0;boolean ok=false;
            for(String sy:e.syl){if(off==s&&sy.equals(en.getValue())){ok=true;break;}off+=sy.length();}
            if(!ok)return false;
        }
        return true;
    }
    public static class NineResult{public String py="";public List<String> cands=new ArrayList<>();}
    /** One decode for both composing pinyin display and candidates.
     *  Previously bestPy9 + candidates9 each ran the full Viterbi decode
     *  (plus prefix scans), doubling per-keystroke cost on the phone. */
    public NineResult candidates9Full(String code,String prev,int limit){
        NineResult r=new NineResult();
        r.cands=candidates9(code,prev,limit);
        r.py=bestPy9(code,prev);
        return r;
    }
    public List<String> candidates9(String code,String prev,int limit){
        List<String> out=new ArrayList<>();
        for(Cand c:candidates9C(code,prev,limit))out.add(c.text);
        return out;
    }
    public List<Cand> candidates9C(String code,String prev,int limit){
        return candidates9C(code,prev,limit,null);
    }
    public List<Cand> candidates9C(String code,String prev,int limit,Map<Integer,String> forced){
        if(!ready||code==null||code.isEmpty())return new ArrayList<>();
        ensureByCode();
        LinkedHashMap<String,Cand> cand=new LinkedHashMap<>();
        // best whole-sentence decode first (long continuous 9-key input)
        List<Entry> best=decodeBest9(code,prev,forced);
        if(!best.isEmpty()){
            StringBuilder sb=new StringBuilder();
            for(Entry e:best)sb.append(e.word);
            cand.put(sb.toString(),new Cand(sb.toString(),code.length()));
        }else if(code.length()>2){
            // incomplete tail: decode longest prefix + association for the tail
            for(int cut=code.length()-1;cut>=1;cut--){
                List<Entry> pre=decodeBest9(code.substring(0,cut),prev,forced);
                if(pre.isEmpty())continue;
                StringBuilder sb=new StringBuilder();
                for(Entry e:pre)sb.append(e.word);
                String tail=code.substring(cut);
                List<Object[]> assoc=new ArrayList<>();
                for(Map.Entry<String,List<Entry>> en:((TreeMap<String,List<Entry>>)byCode).tailMap(tail).entrySet()){
                    if(!en.getKey().startsWith(tail))break;
                    if(en.getKey().length()>tail.length()){
                        Entry e=en.getValue().get(0);
                        assoc.add(new Object[]{e.word,score(e,prev+sb)});
                        if(assoc.size()>300)break;
                    }
                }
                assoc.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
                for(Object[] o:assoc){String t=sb.toString()+o[0];cand.putIfAbsent(t,new Cand(t,code.length()));if(cand.size()>=8)break;}
                // prefix-only decode: consumes just the decoded prefix,
                // the undecodable tail stays composing (never discarded)
                if(cand.isEmpty())cand.put(sb.toString(),new Cand(sb.toString(),cut));
                break;
            }
        }
        List<Object[]> scored=new ArrayList<>();
        // first-word alternatives (exact segment prefixes)
        for(int j=1;j<=Math.min(code.length(),24);j++){
            List<Entry> es=byCode.get(code.substring(0,j));
            if(es==null)continue;
            boolean full=(j==code.length());
            for(int t=0;t<Math.min(es.size(),full?60:8);t++){
                Entry e=es.get(t);
                if(!entryRespectsForced(e,j,forced))continue;
                scored.add(new Object[]{e.word,score(e,prev)-0.4*(e.word.length()-1)+(full?0:-1.5-0.1*(code.length()-j)),j});
            }
        }
        // longer words starting with code (association, short input)
        if(code.length()>=1&&best.isEmpty()){
            int added=0;
            for(Map.Entry<String,List<Entry>> en:((TreeMap<String,List<Entry>>)byCode).tailMap(code).entrySet()){
                if(!en.getKey().startsWith(code))break;
                if(en.getKey().length()>code.length()){
                    Entry e=en.getValue().get(0);
                    scored.add(new Object[]{e.word,score(e,prev)-3.5,code.length()});
                    if(++added>300) break;
                }
            }
        }
        scored.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        for(Object[] o:scored){
            cand.putIfAbsent((String)o[0],new Cand((String)o[0],(Integer)o[2]));
            if(cand.size()>=limit)break;
        }
        return new ArrayList<>(cand.values());
    }
    /** Display form of composing pinyin with syllable separators, e.g. ni'hao.
     *  DP segmentation, not greedy: a 4-6 letter syllable (ming, zhang,
     *  shuang) stays ONE segment, and a still-being-typed tail that is
     *  a syllable prefix (zhan on the way to zhang) also stays one
     *  segment instead of splitting into zha'n. Segment score favours
     *  longer, common syllables and fewer segments. */
    public String segmentDisplay(String py){
        if(py==null||py.isEmpty())return "";
        if(!ready)return py;
        int n=py.length();
        double[] dp=new double[n+1];Arrays.fill(dp,-1e18);dp[0]=0;
        int[] back=new int[n+1];
        for(int i=0;i<n;i++){
            if(dp[i]<=-1e17)continue;
            for(int j=i+1;j<=Math.min(n,i+6);j++){
                String seg=py.substring(i,j);
                double sc;
                if(syllables.contains(seg))
                    sc=dp[i]+2.0*seg.length()+Math.max(-6,sylScore(seg))*0.15-1.0;
                else if(j==n&&seg.length()>=2&&isSyllablePrefix(seg))
                    sc=dp[i]+2.0*seg.length()-2.5; // incomplete tail, kept whole
                else continue;
                if(sc>dp[j]){dp[j]=sc;back[j]=i;}
            }
        }
        if(dp[n]<=-1e17){
            // no clean segmentation: longest complete prefix + raw tail
            for(int cut=n-1;cut>=1;cut--){
                String head=segmentDisplay(py.substring(0,cut));
                if(head.indexOf('\'')>=0||syllables.contains(head))
                    return head+"'"+py.substring(cut);
            }
            return py;
        }
        LinkedList<String> parts=new LinkedList<>();
        for(int j=n;j>0;j=back[j])parts.addFirst(py.substring(back[j],j));
        return String.join("'",parts);
    }
    private boolean isSyllablePrefix(String seg){
        for(String sy:syllables)if(sy.length()>seg.length()&&sy.startsWith(seg))return true;
        return false;
    }
    /** Best-matching pinyin for a 9-key digit code (for composing display).
     *  Long codes are sentence-decoded so the display shows pinyin, never the
     *  raw digit string; an undecodable tail is shown after the decoded part. */
    public String bestPy9(String code,String prev){return bestPy9(code,prev,null);}
    public String bestPy9(String code,String prev,Map<Integer,String> forced){
        if(!ready||code==null||code.isEmpty())return "";
        ensureByCode();
        List<Entry> best=decodeBest9(code,prev,forced);
        if(!best.isEmpty()){
            List<String> syl=new ArrayList<>();
            for(Entry e:best)syl.addAll(Arrays.asList(e.syl));
            return String.join("'",syl);
        }
        for(int cut=code.length()-1;cut>=1;cut--){
            List<Entry> pre=decodeBest9(code.substring(0,cut),prev,forced);
            if(!pre.isEmpty()){
                List<String> syl=new ArrayList<>();
                for(Entry e:pre)syl.addAll(Arrays.asList(e.syl));
                // undecodable tail: show each key's first letter so the
                // composing bubble is never blank / input never looks lost
                for(int i=cut;i<code.length();){
                    String f=forced!=null?forced.get(i):null;
                    if(f!=null){syl.add(f);i+=f.length();}
                    else{syl.add(keyLetter(code.charAt(i)));i++;}
                }
                return String.join("'",syl);
            }
        }
        // nothing decodable yet (e.g. first tap on PQRS): show key letters
        List<String> syl=new ArrayList<>();
        for(int i=0;i<code.length();){
            String f=forced!=null?forced.get(i):null;
            if(f!=null){syl.add(f);i+=f.length();}
            else{syl.add(keyLetter(code.charAt(i)));i++;}
        }
        return String.join("'",syl);
    }
    private static String keyLetter(char d){
        switch(d){case '2':return "a";case '3':return "d";case '4':return "g";
        case '5':return "j";case '6':return "m";case '7':return "p";
        case '8':return "t";case '9':return "w";default:return ""+d;}
    }
    /** All plausible syllables for a tapped segment: same 9-key digit code
     *  (da/fa) plus confusable initial/final swaps (da/ta, zhe/ze, en/eng),
     *  so the user can fix a syllable by tapping instead of retyping. */
    public List<String> syllableOptions(String syl){
        LinkedHashSet<String> out=new LinkedHashSet<>();
        if(syl==null||syl.isEmpty()||!ready)return new ArrayList<>(out);
        out.add(syl);
        String code=digitCode(syl);
        List<String> same=new ArrayList<>();
        for(String sy:syllables)if(digitCode(sy).equals(code))same.add(sy);
        same.sort((a,b)->Double.compare(sylScore(b),sylScore(a)));
        out.addAll(same);
        String[][] ini={{"zh","z"},{"ch","c"},{"sh","s"},{"d","t"},{"b","p"},{"g","k"},{"n","l"},{"f","h"},{"j","q"},{"x","q"}};
        for(String[] p:ini){
            if(syl.startsWith(p[0])){String v=p[1]+syl.substring(p[0].length());if(syllables.contains(v))out.add(v);}
            if(syl.startsWith(p[1])&&!syl.startsWith(p[0])){String v=p[0]+syl.substring(p[1].length());if(syllables.contains(v))out.add(v);}
        }
        String[][] fin={{"eng","en"},{"ing","in"},{"ang","an"},{"iang","ian"},{"uang","uan"},{"ai","ei"},{"ao","ou"}};
        for(String[] p:fin){
            if(syl.endsWith(p[0])){String v=syl.substring(0,syl.length()-p[0].length())+p[1];if(syllables.contains(v))out.add(v);}
            else if(syl.endsWith(p[1])){String v=syl.substring(0,syl.length()-p[1].length())+p[0];if(syllables.contains(v))out.add(v);}
        }
        List<String> r=new ArrayList<>(out);
        return r.size()>24?r.subList(0,24):r;
    }
    /** Left-column options for the syllable currently being typed:
     *  a complete syllable gets its confusable alternatives
     *  (syllableOptions); an incomplete tail (zh, q, p...) gets
     *  syllable completions starting with it, so the column always
     *  shows tappable pinyin that matches what was just typed. */
    public List<String> syllableOptionsOrCompletions(String syl){
        if(syl==null||syl.isEmpty()||!ready)return new ArrayList<>();
        if(syllables.contains(syl))return syllableOptions(syl);
        List<String> out=new ArrayList<>();
        for(String sy:syllables)if(sy.startsWith(syl))out.add(sy);
        out.sort((a,b)->Double.compare(sylScore(b),sylScore(a)));
        if(out.isEmpty())return syllableOptions(syl);
        return out.size()>24?out.subList(0,24):out;
    }
    /** True if the syllable can stand alone as a forced segment
     *  (a lexicon entry whose only syllable is exactly this). */
    public boolean hasSyllableEntry(String sy){
        List<Entry> es=byPy.get(sy);
        if(es==null)return false;
        for(Entry e:es)if(e.syl.length==1&&e.syl[0].equals(sy))return true;
        return false;
    }
    private double sylScore(String sy){
        List<Entry> es=byPy.get(sy);
        return (es==null||es.isEmpty())?-99:es.get(0).score;
    }
    /** Association after committing a word: words starting with last char. */
    public List<String> associate(String prev,int limit){
        if(!ready)return Collections.emptyList();
        if(prev==null||prev.isEmpty()) return Collections.emptyList();
        char last=prev.charAt(prev.length()-1);
        List<Object[]> scored=new ArrayList<>();
        for(Entry e:byWord.values()){
            if(e.word.length()>1&&e.word.charAt(0)==last)
                scored.add(new Object[]{e.word.substring(1),score(e,prev)});
        }
        scored.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        LinkedHashSet<String> out=new LinkedHashSet<>();
        for(Object[] o:scored){out.add((String)o[0]); if(out.size()>=limit)break;}
        return new ArrayList<>(out);
    }
}
