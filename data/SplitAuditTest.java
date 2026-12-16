// Syllable-split audit (v2.7.13, 2026-12-16): user typed 额度 on
// 9-key (338) and the bubble showed de't with left column de/te
// while the first candidate was 恶毒 (e'du). Sequential typing
// preserved the previous bubble boundary (33 -> de) and the
// tail-aware display overrode the complete decode e'du.
// This audit simulates sequential typing for EVERY 2-4 digit
// 9-key code and checks:
//  A) bubble ends in an incomplete tail segment while a complete
//     decode exists whose multi-syllable word crosses the old
//     boundary (word evidence: complete coverage must win).
//     Incomplete tails with NO word evidence (ming't while typing
//     明天） are counted separately and are intentional.
//  B) bubble segments disagree with the first candidate's actual
//     reading (same syllable count, full consumption; jianpin
//     initials bubbles like x'x'n are consistent by construction).
//  C) 26-key: common words typed letter by letter, bubble must
//     end as the word's real syllables.
// Run from repo root:
//   javac -encoding UTF-8 -d /tmp/ptest src/com/zwx/ime/Engine.java data/SplitAuditTest.java
//   java -Dfile.encoding=UTF-8 -cp /tmp/ptest SplitAuditTest app/assets/lexicon.tsv.gz std
//   java -Dfile.encoding=UTF-8 -cp /tmp/ptest SplitAuditTest /tmp/lex-rimeice.gz rimeice
import com.zwx.ime.*;
import java.io.*;
import java.util.*;
public class SplitAuditTest{
  static int fail=0;
  static void check(boolean ok,String msg){
    System.out.println((ok?"PASS ":"FAIL ")+msg); if(!ok)fail++;
  }
  static int rank(List<String> l,String w){int i=l.indexOf(w);return i<0?-1:i+1;}
  public static void main(String[] a)throws Exception{
    String label=a.length>1?a[1]:"";
    Engine e=new Engine();
    e.load(new FileInputStream(a[0]));
    e.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    System.out.println("== "+label+" size="+e.size());

    // the reported case, typed sequentially 3 -> 33 -> 338
    String prev=null,bubble338=null;
    for(String code:new String[]{"3","33","338"}){
      bubble338=e.bestPy9(code,"",null,prev); prev=bubble338;
    }
    List<String> c338=e.candidates9("338","",30);
    System.out.println("338 bubble="+bubble338+" top5="+c338.subList(0,Math.min(5,c338.size()))
      +" 额度rank="+rank(c338,"额度"));
    check("e'du".equals(bubble338),"338 bubble e'du got "+bubble338);
    check(rank(c338,"额度")>=1&&rank(c338,"额度")<=5,"338 额度 in top5 rank="+rank(c338,"额度"));
    List<String> cedu=e.candidates("edu","",30);
    System.out.println("edu bubble="+e.segmentDisplay("edu")+" top5="+cedu.subList(0,Math.min(5,cedu.size()))
      +" 额度rank="+rank(cedu,"额度"));
    check(rank(cedu,"额度")>=1&&rank(cedu,"额度")<=5,"edu 额度 in top5 rank="+rank(cedu,"额度"));

    // intentional incomplete tail must survive: 明天 typed ming + t
    prev=null; String mingBubble=null;
    for(String code:new String[]{"6","64","646","6464","64648"}){
      mingBubble=e.bestPy9(code,"",null,prev); prev=mingBubble;
    }
    System.out.println("64648 (ming't) bubble="+mingBubble);
    check("ming't".equals(mingBubble),"ming't tail kept got "+mingBubble);

    // ---- exhaustive 9-key audit, codes length 2-4, sequential ----
    int total=0,violA=0,tailNoWord=0,violB=0,checkedB=0,ambB=0,tailB=0;
    List<String> exA=new ArrayList<>(),exB=new ArrayList<>();
    for(int len=2;len<=4;len++){
      int combos=(int)Math.pow(8,len);
      for(int idx=0;idx<combos;idx++){
        StringBuilder sb=new StringBuilder(); int x=idx;
        for(int i=0;i<len;i++){sb.append((char)('2'+x%8));x/=8;}
        String code=sb.toString(); total++;
        String p=null,bubble=null;
        for(int i=1;i<=len;i++){bubble=e.bestPy9(code.substring(0,i),"",null,p);p=bubble;}
        String[] segs=bubble.split("'");
        boolean incompleteTail=!Engine.isLegalSyllable(segs[segs.length-1]);
        List<Engine.Entry> dec=e.decodeBest9(code,"");
        int covered=0; for(Engine.Entry en:dec)covered+=en.py.length();
        boolean completeDecode=!dec.isEmpty()&&covered==len;
        if(incompleteTail&&completeDecode){
          // word evidence crossing the boundary before the tail?
          int tailStart=len-segs[segs.length-1].length();
          boolean wordCross=false; int off=0;
          for(Engine.Entry en:dec){
            int end=off+en.py.length();
            if(en.syl.length>=2&&off<tailStart&&end>tailStart)wordCross=true;
            off=end;
          }
          if(wordCross){violA++; if(exA.size()<8)exA.add(code+"="+bubble);}
          else tailNoWord++;
        }
        // B: bubble vs first candidate reading. Asserted form:
        // first candidate IS the whole decode (its actual reading
        // is the decode syllables, polyphones included) and the
        // bubble must show exactly that. Jianpin/initials first
        // candidates are a different interpretation of the keys
        // and counted separately (ambB), not asserted.
        List<Engine.Cand> cands=e.candidates9C(code,"",30,null);
        if(!cands.isEmpty()&&cands.get(0).consumed>=len&&completeDecode){
          String core=Engine.stripSentencePunct(cands.get(0).text);
          StringBuilder dt=new StringBuilder(); List<String> dsyl=new ArrayList<>();
          for(Engine.Entry en:dec){dt.append(en.word);dsyl.addAll(Arrays.asList(en.syl));}
          boolean initialsForm=true;
          for(String sg:segs)if(sg.length()!=1)initialsForm=false;
          if(core.equals(dt.toString())&&!initialsForm){
            checkedB++;
            if(!bubble.equals(String.join("'",dsyl))){
              // incomplete-tail bubble = still typing a long
              // syllable + new initial (ming't class): intentional,
              // counted separately; all-legal bubble disagreeing
              // with the decode first candidate is the violation.
              if(!Engine.isLegalSyllable(segs[segs.length-1]))tailB++;
              else{violB++; if(exB.size()<8)exB.add(code+" bubble="+bubble+" first="+core+" "+String.join("'",dsyl));}
            }
          }else if(!initialsForm){
            String[] syl=e.syllablesOf(core);
            if(syl!=null&&syl.length==segs.length&&!bubble.equals(String.join("'",syl)))ambB++;
          }
        }
      }
    }
    System.out.println("9key audit codes="+total+" violA(incomplete tail vs word-evidence complete decode)="+violA
      +" tailNoWord(intentional)="+tailNoWord+" violB(bubble!=decode first cand)="+violB+"/"+checkedB+" ambB(jianpin first)="+ambB+" tailB(ming't class)="+tailB);
    System.out.println("exA="+exA); System.out.println("exB="+exB);
    check(violA==0,"audit A zero");
    check(violB==0,"audit B zero");

    // ---- 26-key common words typed letter by letter ----
    String[][] words={{"额度","edu"},{"你好","nihao"},{"明天","mingtian"},{"中国","zhongguo"},
      {"平安","pingan"},{"晚安","wanan"},{"喜欢","xihuan"},{"天气","tianqi"},{"朋友","pengyou"},
      {"谢谢","xiexie"},{"手机","shouji"},{"工作","gongzuo"},{"学习","xuexi"},{"时间","shijian"},
      {"现在","xianzai"},{"知道","zhidao"},{"可以","keyi"},{"没有","meiyou"},{"什么","shenme"},
      {"怎么","zenme"},{"我们","women"},{"他们","tamen"},{"今天","jintian"},{"银行","yinhang"},
      {"长大","zhangda"},{"重要","zhongyao"},{"问题","wenti"},{"学生","xuesheng"},{"老师","laoshi"},
      {"电脑","diannao"},{"吃饭","chifan"},{"回家","huijia"},{"路上","lushang"},{"小心","xiaoxin"}};
    int bad26=0;
    for(String[] w:words){
      String p=null,b=null;
      for(int i=1;i<=w[1].length();i++){b=e.segmentDisplay(w[1].substring(0,i),p);p=b;}
      String[] syl=e.syllablesOf(w[0]);
      String want=syl==null?"":String.join("'",syl);
      if(!b.equals(want)){bad26++;System.out.println("26key "+w[0]+" "+w[1]+" bubble="+b+" want="+want);}
    }
    System.out.println("26key common words="+words.length+" bad="+bad26);
    check(bad26==0,"26key bubble = word syllables");
    int bad9=0;
    for(String[] w:words){
      String code=Engine.digitCode(w[1]);
      String p=null,b=null;
      for(int i=1;i<=code.length();i++){b=e.bestPy9(code.substring(0,i),"",null,p);p=b;}
      String[] syl=e.syllablesOf(w[0]);
      String want=syl==null?"":String.join("'",syl);
      if(!b.equals(want)){
        // same-code ambiguity （谢谢/这些 943943): bubble matching
        // the decode first candidate is consistent, not a split bug
        List<String> ds=new ArrayList<>();
        for(Engine.Entry en:e.decodeBest9(code,""))ds.addAll(Arrays.asList(en.syl));
        if(b.equals(String.join("'",ds)))
          System.out.println("9key "+w[0]+" "+code+" bubble="+b+" (same-code ambiguity, consistent)");
        else{bad9++;System.out.println("9key "+w[0]+" "+code+" bubble="+b+" want="+want);}
      }
    }
    System.out.println("9key common words="+words.length+" bad="+bad9);
    check(bad9==0,"9key bubble = word syllables");

    System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
    if(fail>0)System.exit(1);
  }
}
