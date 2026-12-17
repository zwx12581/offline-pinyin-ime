// Voice pipeline test (v2.7.21): silence trim, gain normalize,
// long-audio segmentation, text clean/join, personal-word correction.
//   javac -encoding UTF-8 -d /tmp/ptest src/com/zwx/ime/VoiceAudio.java data/VoiceAudioTest.java
//   java -cp /tmp/ptest VoiceAudioTest
import com.zwx.ime.*;
import java.util.*;
public class VoiceAudioTest{
  static int fail=0;
  static void check(boolean ok,String m){System.out.println((ok?"PASS ":"FAIL ")+m);if(!ok)fail++;}
  public static void main(String[] a){
    int sr=16000;
    // 1s silence + 1s tone(0.3) + 1s silence -> trimmed near tone
    float[] s=new float[sr*3];
    for(int i=sr;i<2*sr;i++)s[i]=0.3f*(float)Math.sin(2*Math.PI*440*i/sr);
    float[] t=VoiceAudio.trimSilence(s,sr);
    check(t.length>sr&&t.length<sr*17/10,"trim silence keeps speech+pad: "+t.length);
    // all silence unchanged
    check(VoiceAudio.trimSilence(new float[sr],sr).length==sr,"all-silence unchanged");
    // quiet speech peak 0.1 -> normalized up, capped, no clip
    float[] q=new float[sr];for(int i=0;i<sr;i++)q[i]=0.1f*(float)Math.sin(i);
    float[] n=VoiceAudio.normalizeGain(q);
    float peak=0;for(float v:n)peak=Math.max(peak,Math.abs(v));
    check(peak>0.35f&&peak<=1f,"quiet gain up capped 4x peak="+peak);
    // loud untouched
    float[] loud={0.9f,-0.9f};
    check(VoiceAudio.normalizeGain(loud)==loud,"loud untouched");
    // 60s with pause at 20s -> segments each <=25s(+pad), cut in pause
    float[] lng=new float[sr*60];
    Arrays.fill(lng,0.2f);
    Arrays.fill(lng,sr*19,sr*21,0f);
    List<int[]> segs=VoiceAudio.segments(lng,sr);
    boolean ok=segs.size()>=3;
    for(int[] g:segs)if(g[1]-g[0]>26*sr)ok=false;
    check(ok,"60s segmented into "+segs.size()+" parts <=~25s");
    check(Math.abs(segs.get(0)[1]-20*sr)<2*sr,"first cut near 20s pause");
    check(VoiceAudio.segments(new float[sr*10],sr).size()==1,"short audio one segment");
    // clean: tags, CJK spaces, dup punctuation
    check(VoiceAudio.cleanText("<|zh|><|HAPPY|>你 好 ，，世界 。").equals("你好，世界。"),
          "clean tags/spaces/punct");
    check(VoiceAudio.cleanText(null).equals(""),"clean null");
    // join segments
    check(VoiceAudio.joinSegments(List.of("你好。","。世界","hello","world"))
          .equals("你好。世界hello world"),"join segments");
    // personal correction: user word 郑文翔 (zheng'wen'xiang)
    Map<String,String> uw=Map.of("郑文翔","zheng'wen'xiang","权利","quan'li");
    Map<String,String> py=Map.of("正","zheng","文","wen","想","xiang",
        "全","quan","力","li","今","jin","天","tian");
    check(VoiceAudio.personalCorrect("我是正文想",uw,py::get).equals("我是郑文翔"),
          "personal name homophone corrected");
    check(VoiceAudio.personalCorrect("今天很好",uw,py::get).equals("今天很好"),
          "no false correction");
    check(VoiceAudio.personalCorrect("郑文翔来了",uw,py::get).equals("郑文翔来了"),
          "already correct untouched");
    System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
    if(fail>0)System.exit(1);
  }
}
