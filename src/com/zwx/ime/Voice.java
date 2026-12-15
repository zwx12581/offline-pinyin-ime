package com.zwx.ime;
import android.content.Context;
import android.media.*;
import com.k2fsa.sherpa.onnx.*;
import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Offline voice: sherpa-onnx + SenseVoice-Small int8, model bundled in assets,
 *  extracted to internal storage on first use. No network. */
public class Voice{
    public interface Callback{ void onText(String t); void onError(String e); }
    private final Context ctx;
    private OfflineRecognizer rec;
    private AudioRecord ar;
    private Thread thread;
    private final AtomicBoolean recording=new AtomicBoolean(false);
    public Voice(Context c){ctx=c.getApplicationContext();}
    private File extract(String asset,String name)throws IOException{
        File f=new File(ctx.getFilesDir(),name);
        if(f.exists()&&f.length()>0)return f;
        try(InputStream in=ctx.getAssets().open(asset);OutputStream out=new FileOutputStream(f)){
            byte[] buf=new byte[1<<16];int n;while((n=in.read(buf))>0)out.write(buf,0,n);
        }
        return f;
    }
    private synchronized OfflineRecognizer recognizer()throws IOException{
        if(rec!=null)return rec;
        File model=extract("sensevoice.int8.onnx","sensevoice.int8.onnx");
        File tokens=extract("tokens.txt","tokens.txt");
        OfflineSenseVoiceModelConfig sv=new OfflineSenseVoiceModelConfig.Builder()
            .setModel(model.getAbsolutePath()).setLanguage("zh").setInverseTextNormalization(true).build();
        OfflineModelConfig mc=new OfflineModelConfig.Builder()
            .setSenseVoice(sv).setTokens(tokens.getAbsolutePath()).setNumThreads(4).setProvider("cpu").build();
        OfflineRecognizerConfig cfg=new OfflineRecognizerConfig.Builder()
            .setOfflineModelConfig(mc).setDecodingMethod("greedy_search").build();
        rec=new OfflineRecognizer(cfg);
        return rec;
    }
    public boolean isRecording(){return recording.get();}
    public void start(Callback cb){
        if(recording.get())return;
        int sr=16000;
        int min=AudioRecord.getMinBufferSize(sr,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
        try{
            ar=new AudioRecord(MediaRecorder.AudioSource.MIC,sr,AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,Math.max(min,sr*2));
        }catch(SecurityException e){cb.onError("没有录音权限，请在设置里开启");return;}
        if(ar.getState()!=AudioRecord.STATE_INITIALIZED){cb.onError("麦克风初始化失败");return;}
        recording.set(true);
        ar.startRecording();
        thread=new Thread(()->{
            ByteArrayOutputStream bos=new ByteArrayOutputStream();
            byte[] buf=new byte[3200];
            while(recording.get()){
                int n=ar.read(buf,0,buf.length);
                if(n>0)bos.write(buf,0,n);
            }
            try{ar.stop();ar.release();}catch(Exception ignored){}
            byte[] pcm=bos.toByteArray();
            if(pcm.length<sr){cb.onError("说话太短");return;}
            float[] samples=new float[pcm.length/2];
            for(int i=0;i<samples.length;i++){
                int v=(pcm[2*i]&0xff)|(pcm[2*i+1]<<8);
                samples[i]=v/32768f;
            }
            try{
                OfflineRecognizer r=recognizer();
                OfflineStream s=r.createStream();
                s.acceptWaveform(samples,sr);
                r.decode(s);
                String text=r.getResult(s).getText();
                s.release();
                cb.onText(text==null?"":text.trim());
            }catch(Exception e){cb.onError("识别失败："+e.getMessage());}
        });
        thread.start();
    }
    public void stop(){recording.set(false);}
}
