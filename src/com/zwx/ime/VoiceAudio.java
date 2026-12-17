package com.zwx.ime;
import java.util.*;
import java.util.function.Function;

/** Offline voice pipeline helpers (v2.7.21): pure, desktop-testable.
 *  SenseVoice-Small int8 via sherpa-onnx, language forced zh + ITN
 *  (already set in Voice). What was missing: silence trimming (long
 *  leading/trailing silence and room noise hurt endpointing), gain
 *  normalization (quiet speech far from the mic decodes badly), and
 *  segmentation (one decode for a very long utterance degrades;
 *  SenseVoice is happiest under ~30s). Post-processing cleans model
 *  tags / spacing / punctuation and applies the user's own created
 *  words as a homophone correction. No audio ever leaves the phone. */
public final class VoiceAudio{
    private VoiceAudio(){}

    /** Trim leading/trailing silence: 20ms frames, threshold from the
     *  noise floor (10th percentile frame RMS) with an absolute floor,
     *  200ms padding kept so first/last syllables are never clipped. */
    public static float[] trimSilence(float[] s,int sr){
        int frame=Math.max(1,sr/50);
        int nf=s.length/frame;
        if(nf<10)return s;
        double[] rms=new double[nf];
        for(int i=0;i<nf;i++){
            double acc=0;
            for(int j=0;j<frame;j++){double v=s[i*frame+j];acc+=v*v;}
            rms[i]=Math.sqrt(acc/frame);
        }
        double[] sorted=rms.clone();Arrays.sort(sorted);
        double floor=sorted[Math.max(0,nf/10)];
        double peak=sorted[nf-1];
        double thr=Math.max(0.004,Math.min(floor*3,peak*0.08));
        int first=-1,last=-1;
        for(int i=0;i<nf;i++)if(rms[i]>thr){if(first<0)first=i;last=i;}
        if(first<0)return s; // all silence: let recognizer say so
        int pad=10; // 200ms
        int a=Math.max(0,(first-pad))*frame;
        int b=Math.min(s.length,(last+1+pad)*frame);
        if(a==0&&b==s.length)return s;
        return Arrays.copyOfRange(s,a,b);
    }

    /** Peak-normalize quiet speech toward 0.95, gain capped at 4x so
     *  room noise is not blown up; loud/clipping input untouched. */
    public static float[] normalizeGain(float[] s){
        float peak=0;
        for(float v:s)peak=Math.max(peak,Math.abs(v));
        if(peak<0.02f||peak>=0.7f)return s;
        float g=Math.min(4f,0.95f/peak);
        float[] out=new float[s.length];
        for(int i=0;i<s.length;i++)out[i]=Math.max(-1f,Math.min(1f,s[i]*g));
        return out;
    }

    /** Split >25s audio at the quietest 100ms near each 20s mark so
     *  each decode stays in SenseVoice's accurate range and cuts land
     *  in pauses, not mid-syllable. Returns [start,end) ranges. */
    public static List<int[]> segments(float[] s,int sr){
        List<int[]> out=new ArrayList<>();
        int maxLen=25*sr,target=20*sr;
        int start=0;
        while(s.length-start>maxLen){
            int lo=start+target-3*sr,hi=start+target+3*sr,win=sr/10;
            int best=start+target;double bestE=Double.MAX_VALUE;
            for(int p=lo;p+win<=hi;p+=win/2){
                double e=0;
                for(int j=p;j<p+win;j++)e+=(double)s[j]*s[j];
                if(e<bestE){bestE=e;best=p+win/2;}
            }
            out.add(new int[]{start,best});
            start=best;
        }
        out.add(new int[]{start,s.length});
        return out;
    }

    /** Clean recognizer text: strip SenseVoice event/language tags if
     *  they leak, drop spaces between CJK chars, collapse repeated
     *  punctuation, trim. Content words are never removed. */
    public static String cleanText(String t){
        if(t==null)return "";
        t=t.replaceAll("<\\|[^|]*\\|>","");
        t=t.replaceAll("(?<=[\\u4e00-\\u9fff])\\s+(?=[\\u4e00-\\u9fff])","");
        t=t.replaceAll("\\s+([，。！？、；：])","$1");
        t=t.replaceAll("([，。！？、；：])\\s+","$1");
        t=t.replaceAll("([，。！？、；：])\\1+","$1");
        t=t.replaceAll("\\s+"," ").trim();
        return t;
    }

    /** Join segment transcripts: no space between CJK, single space
     *  otherwise; drop a duplicated boundary punctuation. */
    public static String joinSegments(List<String> parts){
        StringBuilder sb=new StringBuilder();
        for(String p:parts){
            p=cleanText(p);
            if(p.isEmpty())continue;
            if(sb.length()>0){
                char prev=sb.charAt(sb.length()-1),cur=p.charAt(0);
                if(prev==cur&&"，。！？、；：,.!?".indexOf(prev)>=0)
                    p=p.substring(1);
                else if(!(isCjk(prev)||isCjk(cur)||"，。！？、；：,.!?".indexOf(cur)>=0))
                    sb.append(' ');
            }
            sb.append(p);
        }
        return sb.toString();
    }
    private static boolean isCjk(char c){return c>=0x4e00&&c<=0x9fff;}

    /** Personal-word homophone correction: if the transcript holds a
     *  same-length span whose pinyin exactly matches a word the user
     *  personally created (names etc.), prefer the user's word.
     *  Longest words first, each applied at most once, spans already
     *  equal to the word untouched. Conservative by design: only
     *  user-created words, exact pinyin match required. */
    public static String personalCorrect(String text,
            Map<String,String> userWordPy,Function<String,String> pinyinOf){
        if(text==null||text.isEmpty()||userWordPy==null||userWordPy.isEmpty())
            return text;
        List<String> words=new ArrayList<>(userWordPy.keySet());
        words.sort((a,b)->b.length()-a.length());
        for(String w:words){
            if(w.length()<2||text.contains(w))continue;
            String want=userWordPy.get(w);
            if(want==null)continue;
            want=want.replace("'","");
            for(int i=0;i+w.length()<=text.length();i++){
                String span=text.substring(i,i+w.length());
                StringBuilder py=new StringBuilder();boolean ok=true;
                for(int j=0;j<span.length();j++){
                    String p=pinyinOf.apply(span.substring(j,j+1));
                    if(p==null){ok=false;break;}
                    py.append(p.replace("'",""));
                }
                if(ok&&py.toString().equals(want)){
                    text=text.substring(0,i)+w+text.substring(i+w.length());
                    break;
                }
            }
        }
        return text;
    }
}
