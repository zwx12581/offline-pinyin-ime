// Personal phrase jianpin learning test (v2.7.11, 2026-12-16):
// every repeated committed Chinese sequence (3-12 chars whole,
// longer via substrings) becomes reachable by initials from its
// 2nd occurrence, whatever segmentation it was committed in.
// Run from repo root:
//   javac -encoding UTF-8 -d /tmp/ptest src/com/zwx/ime/Engine.java data/PhraseTest.java
//   java -Dfile.encoding=UTF-8 -cp /tmp/ptest PhraseTest app/assets/lexicon.tsv.gz std
//   java -Dfile.encoding=UTF-8 -cp /tmp/ptest PhraseTest /tmp/lex-rimeice.gz rimeice
import com.zwx.ime.*;
import java.io.*;
import java.util.*;
public class PhraseTest{
  static int fail=0;
  static void check(boolean ok,String msg){
    System.out.println((ok?"PASS ":"FAIL ")+msg); if(!ok)fail++;
  }
  static int rank(List<String> l,String w){int i=l.indexOf(w);return i<0?-1:i+1;}
  static long now=1000000L;
  /** Simulate committing segments then sentence end (punctuation). */
  static void say(Engine e,String[][] segs){
    for(String[] s:segs){now+=1000;e.noteCommittedPhrase(s[0],s[1].split(" "),now);}
    e.breakPhraseRun();
  }
  public static void main(String[] a)throws Exception{
    String label=a.length>1?a[1]:"";
    Engine e=new Engine();
    e.load(new FileInputStream(a[0]));
    e.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    System.out.println("== "+label+" size="+e.size());

    // regression baseline before learning
    check(rank(e.candidates9("64426","",30),"你好")==1,"64426 你好 #1");
    check(rank(e.candidates9("996","",30),"谢谢你")==1,"996 谢谢你 #1");
    List<String> xiang=e.candidates9("94264","",30);
    check(rank(xiang,"想")>=1&&rank(xiang,"想")<=3&&rank(xiang,"向")>=1&&rank(xiang,"向")<=3,
      "94264 想/向 front "+xiang.subList(0,Math.min(5,xiang.size())));
    List<String> tan=e.candidates9("826","",30);
    check(rank(tan,"谈")>=1&&rank(tan,"谈")<=3&&rank(tan,"弹")>=1&&rank(tan,"弹")<=8,
      "826 谈/弹 front "+tan.subList(0,Math.min(8,tan.size())));

    // 1) threshold: once = not first, twice = top3 both keyboards
    say(e,new String[][]{{"我到家了","wo dao jia le"}});
    int r1=rank(e.candidates9("9355","",30),"我到家了");
    System.out.println("我到家了 x1 9355 rank="+r1+" top3="+e.candidates9("9355","",30).subList(0,3));
    check(r1!=1,"once: 我到家了 not #1 (9355)");
    // 2) different segmentation merges: word-by-word, then char-by-char
    say(e,new String[][]{{"我到","wo dao"},{"家了","jia le"}});
    int r9=rank(e.candidates9("9355","",30),"我到家了");
    int r26=rank(e.candidates("wdjl","",30),"我到家了");
    System.out.println("我到家了 x2 (diff segmentation) 9355 rank="+r9+" wdjl rank="+r26
      +" top3="+e.candidates9("9355","",30).subList(0,3));
    check(r9>=1&&r9<=3&&r26>=1&&r26<=3,"twice merged: 我到家了 top3 both");
    say(e,new String[][]{{"我","wo"},{"到","dao"},{"家","jia"},{"了","le"}});
    check(e.phraseCounts().getOrDefault("我到家了",0)==3,"count merges across segmentations =3");
    boolean consumed=false;
    for(Engine.Cand c:e.candidates9C("9355","",30))
      if(c.text.equals("我到家了"))consumed=(c.consumed==4);
    check(consumed,"9355 我到家了 consumed=4 (no residual)");

    // 3) another phrase + polyphone reading kept （银行 hang, not xing)
    say(e,new String[][]{{"明天见","ming tian jian"}});
    say(e,new String[][]{{"明天","ming tian"},{"见","jian"}});
    int rm=rank(e.candidates9("685","",30),"明天见");
    System.out.println("明天见 685 rank="+rm+" top3="+e.candidates9("685","",30).subList(0,3));
    check(rm>=1&&rm<=3,"明天见 685 top3");
    say(e,new String[][]{{"我去银行","wo qu yin hang"}});
    say(e,new String[][]{{"我去","wo qu"},{"银行","yin hang"}});
    int rh=rank(e.candidates("wqyh","",30),"我去银行");
    int rx=rank(e.candidates("wqyx","",30),"我去银行");
    System.out.println("我去银行 wqyh rank="+rh+" wqyx rank="+rx);
    check(rh>=1&&rh<=3&&rx!=1,"polyphone: hang reading learned, xing not");

    // 4) long habitual sentence 10 chars, whole-phrase initials
    String[][] lon={{"我现在在路上了马上到","wo xian zai zai lu shang le ma shang dao"}};
    say(e,lon);
    say(e,new String[][]{{"我现在","wo xian zai"},{"在路上","zai lu shang"},{"了","le"},{"马上到","ma shang dao"}});
    String code="9999575673"; // w x z z l s l m s d
    int rl=rank(e.candidates9(code,"",30),"我现在在路上了马上到");
    int rl26=rank(e.candidates("wxzzlslmsd","",30),"我现在在路上了马上到");
    System.out.println("long 我现在在路上了马上到 9key rank="+rl+" 26 rank="+rl26
      +" top3="+e.candidates9(code,"",30).subList(0,Math.min(3,e.candidates9(code,"",30).size())));
    check(rl>=1&&rl<=3&&rl26>=1&&rl26<=3,"10-char sentence jianpin top3 both");

    // 5) >12 chars: repeated substring chunk learned
    String[][] xl={{"今天晚上我们一起去吃饭吧好吗",
      "jin tian wan shang wo men yi qi qu chi fan ba hao ma"}};
    say(e,xl);say(e,xl);
    int rc=rank(e.candidates9("9697723","",30),"我们一起去吃饭"); // w m y q q c f
    System.out.println(">12 chunk 我们一起去吃饭 9697723 rank="+rc
      +" count="+e.phraseCounts().getOrDefault("我们一起去吃饭",0));
    check(rc>=1&&rc<=3,">12 sentence substring chunk top3");

    // 6) punctuation break: cross-sentence concat never learned
    Engine e2=new Engine();e2.load(new FileInputStream(a[0]));
    for(int i=0;i<3;i++){
      say(e2,new String[][]{{"我到","wo dao"}});   // sentence 1 ends
      say(e2,new String[][]{{"家了","jia le"}});   // sentence 2
    }
    check(!e2.phraseCounts().containsKey("我到家了"),
      "cross-sentence 我到+家了 not learned");
    // gap >30s also breaks
    now+=1000;e2.noteCommittedPhrase("明天",new String[]{"ming","tian"},now);
    now+=60000;e2.noteCommittedPhrase("见",new String[]{"jian"},now);
    e2.breakPhraseRun();
    check(!e2.phraseCounts().containsKey("明天见"),">30s gap breaks run");

    // 7) persistence round-trip (counts+readings -> fresh engine)
    Engine e3=new Engine();e3.load(new FileInputStream(a[0]));
    e3.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    e3.setPhrases(e.phraseCounts(),e.phrasePinyin());
    int rp=rank(e3.candidates9("9355","",30),"我到家了");
    int rpl=rank(e3.candidates9(code,"",30),"我现在在路上了马上到");
    System.out.println("after reload 我到家了 rank="+rp+" long rank="+rpl);
    check(rp>=1&&rp<=3&&rpl>=1&&rpl<=3,"persistence round-trip top3");

    // 8) cap: flooding one-off phrases evicts lowest, keeps frequent
    Engine e4=new Engine();e4.load(new FileInputStream(a[0]));
    say(e4,new String[][]{{"我到家了","wo dao jia le"}});
    say(e4,new String[][]{{"我到家了","wo dao jia le"}});
    say(e4,new String[][]{{"我到家了","wo dao jia le"}});
    String chars="的一是在不了有和人这中大为上个国我以要他时来用们生到作地于出就分对成会可主发年动同工也能下过子说产种面而方后多定行学法所民得经十三之进着等部度家电力里如水化高自二理起小物现实加量都两体制机当使点从业本去把性好应开它合还因由其些然前外天政四日那社义事平形相全表间样与关各重新线内数正心反你明看原又么利比或但质气第向道命此变条只没结解问意建月公无系军很情者最立代想已通并提直题党程展五果料象员革位入常文总次品式活设及管特件长求老头基资边流路级少图山统接知较将组见计别她手角期根论运农指几九区强放决西被干做必战先回则任取据处队南给色光门即保治北造百规热领七海口东导器压志世金增争济阶油思术极交受联什认六共权收证改清己美再采转更单风切打白教速花带安场身车例真务具万每目至达走积示议声报斗完类八离华名确才科张信马节话米整空元况今集温传土许步群广石记需段研界拉林律叫且究观越织装影算低持音众书布复容儿须际商非验连断深难近矿千周委素技备半办青省列习响约支般史感劳便团往酸历市克何除消构府称太准精值号率族维划选标写存候毛亲快效斯院查江型眼王按格养易置派层片始却专状育厂京识适属圆包火住调满县局照参红细引听该铁价严龙飞";
    int made=0;
    outer:
    for(int i=0;i<chars.length();i++)for(int j=0;j<chars.length();j++){
      String w=""+chars.charAt(i)+chars.charAt(j)+"了";
      if(w.equals("我到家了"))continue;
      String[] syl=e4.syllablesOf(w);if(syl==null)continue;
      say(e4,new String[][]{{w,String.join(" ",syl)}});
      if(++made>=2600)break outer;
    }
    System.out.println("cap: phrases="+e4.phraseCounts().size()
      +" 我到家了 count="+e4.phraseCounts().getOrDefault("我到家了",0));
    check(e4.phraseCounts().size()<=2000
      &&e4.phraseCounts().getOrDefault("我到家了",0)==3,
      "cap 2000, frequent phrase kept");

    // 8b) prefix prediction: first initials keys predict whole phrase
    // （我到家了 learned x3 above; add same-prefix phrase x2)
    say(e,new String[][]{{"我到了吗","wo dao le ma"}});
    say(e,new String[][]{{"我到了","wo dao le"},{"吗","ma"}});
    for(String pc:new String[]{"93","935"}){
      List<String> l=e.candidates9(pc,"",30);
      System.out.println("prefix "+pc+" 我到家了 rank="+rank(l,"我到家了")
        +" top4="+l.subList(0,Math.min(4,l.size())));
      check(rank(l,"我到家了")>=1&&rank(l,"我到家了")<=3,"prefix "+pc+" phrase top3");
    }
    for(String py:new String[]{"wd","wdj"}){
      List<String> l=e.candidates(py,"",30);
      System.out.println("prefix "+py+" 我到家了 rank="+rank(l,"我到家了")
        +" top4="+l.subList(0,Math.min(4,l.size())));
      check(rank(l,"我到家了")>=1&&rank(l,"我到家了")<=3,"prefix "+py+" phrase top3");
    }
    // same prefix: more frequent （我到家了 x3) before 我到了吗 x2
    List<String> wd=e.candidates("wd","",30);
    check(rank(wd,"我到家了")>=1&&rank(wd,"我到了吗")>rank(wd,"我到家了"),
      "same-prefix frequency order wd");
    // full-pinyin prefix: wodao (26) and its 9-key code 96326
    List<String> fp=e.candidates("wodao","",30);
    List<String> fp9=e.candidates9("96326","",30);
    System.out.println("fullpy wodao rank="+rank(fp,"我到家了")+" top3="+fp.subList(0,3)
      +" | 9key 96326 rank="+rank(fp9,"我到家了")+" top3="+fp9.subList(0,3));
    check(rank(fp,"我到")==1&&rank(fp,"我到家了")==2&&rank(fp,"我到家了。")==3,"wodao exact#1 bare#2 punct#3 (v2.7.14)");
    check(rank(fp9,"我到")==1&&rank(fp9,"我到家了")==2&&rank(fp9,"我到家了。")==3,"96326 exact#1 bare#2 punct#3 (v2.7.14)");
    // full-pinyin prefix tiers, both keyboards, vs jianpin prefix
    String[][] tiers={{"wo","96"},{"wodao","96326"},{"wodaojia","96326542"}};
    for(String[] t:tiers){
      List<String> l26=e.candidates(t[0],"",30);
      List<String> l9=e.candidates9(t[1],"",30);
      System.out.println("fullpy "+t[0]+" rank="+rank(l26,"我到家了")
        +" top3="+l26.subList(0,3)+" | 9key "+t[1]+" rank="+rank(l9,"我到家了")
        +" top3="+l9.subList(0,3));
      if(t[0].equals("wo"))
        check(rank(l26,"我到家了")>=1&&rank(l26,"我到家了")<=4
           &&rank(l9,"我到家了")>=1&&rank(l9,"我到家了")<=4,
           "wo/96 phrase front-visible");
      else
        check(rank(l26,t[0].equals("wodao")?"我到":"我到家")==1
           &&rank(l9,t[0].equals("wodao")?"我到":"我到家")==1
           &&rank(l26,"我到家了")==2&&rank(l26,"我到家了。")==3,
           t[0]+"/"+t[1]+" phrase #1");
    }
    // association completion after committing phrase head
    List<String> assoc=e.associate("我到",10);
    System.out.println("associate 我到 -> "+assoc.subList(0,Math.min(4,assoc.size())));
    check(rank(assoc,"家了")==1,"associate completes 家了 #1");
    // single key predicts too, but decode/single char stays #1
    List<String> one=e.candidates9("9","",30);
    System.out.println("single key 9 top4="+one.subList(0,4));
    check(rank(one,"我到家了")>=1&&rank(one,"我到家了")<=3,
      "single key 9 phrase front");

    // 8c) three same-prefix phrases, frequency order on all routes
    Engine e5=new Engine();e5.load(new FileInputStream(a[0]));
    e5.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    for(int i=0;i<5;i++)say(e5,new String[][]{{"我到家了","wo dao jia le"}});
    for(int i=0;i<3;i++)say(e5,new String[][]{{"我到公司了","wo dao gong si le"}});
    for(int i=0;i<2;i++)say(e5,new String[][]{{"我到了","wo dao le"}});
    String[] want={"我到家了","我到公司了","我到了"};
    String[][] routes={{"9key 9","9"},{"9key 93","93"},{"9key wo=96","96"},
      {"9key wodao=96326","96326"}};
    for(String[] r:routes){
      List<String> l=e5.candidates9(r[1],"",30);
      int a1=rank(l,want[0]),a2=rank(l,want[1]),a3=rank(l,want[2]);
      System.out.println(r[0]+" ranks="+a1+"/"+a2+"/"+a3+" top5="+l.subList(0,Math.min(5,l.size())));
      check(a1>=1&&a1<=3&&a1<a2&&a2<a3,r[0]+" exact first, phrases freq order");
    }
    for(String py:new String[]{"w","wd","wo","wodao"}){
      List<String> l=e5.candidates(py,"",30);
      int a1=rank(l,want[0]),a2=rank(l,want[1]),a3=rank(l,want[2]);
      System.out.println("26key "+py+" ranks="+a1+"/"+a2+"/"+a3+" top5="+l.subList(0,Math.min(5,l.size())));
      check(a1>=1&&a1<=3&&a1<a2&&a2<a3,"26key "+py+" exact first, phrases freq order");
    }

    // 8d) unified ordering: phrase vs word by personal count
    Engine e6=new Engine();e6.load(new FileInputStream(a[0]));
    e6.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    for(int i=0;i<20;i++)say(e6,new String[][]{{"我到家了","wo dao jia le"}});
    for(int i=0;i<5;i++)e6.learn("我");
    List<String> u1=e6.candidates("wo","",30),u2=e6.candidates9("96","",30);
    System.out.println("phrase20 vs 我5 wo="+u1.subList(0,3)+" 96="+u2.subList(0,3));
    check(rank(u1,"我")==1&&rank(u2,"我")==1
       &&rank(u1,"我到家了")==2&&rank(u2,"我到家了")==2
       &&rank(u1,"我到家了。")==3&&rank(u2,"我到家了。")==3,
      "exact 我#1 bare#2 punct#3 both keyboards (v2.7.14)");
    Engine e7=new Engine();e7.load(new FileInputStream(a[0]));
    e7.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    for(int i=0;i<20;i++)say(e7,new String[][]{{"我到家了","wo dao jia le"}});
    for(int i=0;i<30;i++)e7.learn("我");
    List<String> u3=e7.candidates("wo","",30),u4=e7.candidates9("96","",30);
    System.out.println("phrase20 vs 我30 wo="+u3.subList(0,3)+" 96="+u4.subList(0,3));
    check(rank(u3,"我")==1&&rank(u3,"我到家了")==2
       &&rank(u4,"我")==1&&rank(u4,"我到家了")==2,
      "unified: 我30 before phrase20 both keyboards");
    // personal word interleaves by count: 我的10 between phrases
    for(int i=0;i<10;i++)e6.learn("我的");
    for(int i=0;i<3;i++)say(e6,new String[][]{{"我到公司了","wo dao gong si le"}});
    List<String> u5=e6.candidates("wd","",30);
    System.out.println("wd unified="+u5.subList(0,Math.min(5,u5.size())));
    check(rank(u5,"我到")==1&&rank(u5,"我到家了")==2&&rank(u5,"我到家了。")==3&&rank(u5,"我到公司了")>rank(u5,"我到家了。"),
      "unified: phrase20 > 我的10 > phrase3");

    // 9) regression after learning
    check(rank(e.candidates9("64426","",30),"你好")==1,"after: 64426 你好 #1");
    check(rank(e.candidates9("996","",30),"谢谢你")==1,"after: 996 谢谢你 #1");
    List<String> t2=e.candidates9("826","",30);
    check(rank(t2,"谈")>=1&&rank(t2,"谈")<=3,"after: 826 谈 front");

    System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
    if(fail>0)System.exit(1);
  }
}
