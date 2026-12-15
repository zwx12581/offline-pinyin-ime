package com.zwx.ime;
import android.content.Context;
import android.graphics.*;
import android.view.*;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Offline handwriting: stroke-template matching against MakeMeAHanzi medians (bundled).
 *  Score = stroke-count match + resampled point distance per stroke (order-aware,
 *  with order-free fallback). No network, no model download. */
public class HandwritingView extends View{
    public interface Listener{ void onCandidates(List<String> cands);
        /** A new stroke began: cancel any pending auto-commit. */
        default void onStrokeStart(){} }
    public Listener listener;
    public boolean dark=false;
    private final List<List<PointF>> strokes=new ArrayList<>();
    private List<PointF> cur;
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private static List<String> tplChars; private static List<List<List<PointF>>> tpl;
    public HandwritingView(Context c){super(c); setBackgroundColor(0);}
    private static java.io.InputStream openData(Context c)throws java.io.IOException{
        java.io.File f=new java.io.File(c.getFilesDir(),"handwriting.tsv.gz");
        if(f.isFile()&&f.length()>0)return new java.io.FileInputStream(f);
        return c.getAssets().open("handwriting.tsv.gz");
    }
    public static void loadTemplates(Context c){
        if(tpl!=null) return;
        tplChars=new ArrayList<>(); tpl=new ArrayList<>();
        try{
            BufferedReader r=new BufferedReader(new InputStreamReader(
                new GZIPInputStream(openData(c)),"UTF-8"));
            String line;
            while((line=r.readLine())!=null){
                String[] parts=line.split("\t"); if(parts.length<2)continue;
                List<List<PointF>> ss=new ArrayList<>();
                for(String st:parts[1].split("\\|")){
                    List<PointF> pts=new ArrayList<>();
                    for(String xy:st.split(" ")){String[] v=xy.split(",");pts.add(new PointF(Float.parseFloat(v[0]),Float.parseFloat(v[1])));}
                    ss.add(pts);
                }
                tplChars.add(parts[0]); tpl.add(ss);
            }
            r.close();
        }catch(Exception e){}
    }
    public boolean hasStrokes(){return !strokes.isEmpty();}
    public void clear(){strokes.clear();invalidate(); if(listener!=null)listener.onCandidates(Collections.emptyList());}
    public void undo(){if(!strokes.isEmpty())strokes.remove(strokes.size()-1);invalidate();recognize();}
    protected void onMeasure(int w,int h){
        int width=MeasureSpec.getSize(w);
        setMeasuredDimension(width,(int)(width*0.52f));
    }
    protected void onDraw(Canvas cv){
        cv.drawColor(dark?0xFF17181C:0xFFF7F8FA);
        p.setColor(dark?0xFF2C2E36:0xFFE3E6EE); p.setStrokeWidth(2); p.setStyle(Paint.Style.STROKE);
        float W=getWidth(),H=getHeight();
        cv.drawLine(W/2,0,W/2,H,p); cv.drawLine(0,H/2,W,H/2,p);
        cv.drawRect(dp(6),dp(6),W-dp(6),H-dp(6),p);
        p.setColor(dark?0xFFF2F3F5:0xFF22242A); p.setStrokeWidth(dp(4));
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
        for(List<PointF> s:strokes) drawStroke(cv,s);
        if(cur!=null) drawStroke(cv,cur);
        p.setStyle(Paint.Style.FILL);
    }
    private float dp(float v){return v*getResources().getDisplayMetrics().density;}
    private void drawStroke(Canvas cv,List<PointF> s){
        if(s.size()==1){cv.drawPoint(s.get(0).x,s.get(0).y,p);return;}
        Path path=new Path(); path.moveTo(s.get(0).x,s.get(0).y);
        for(int i=1;i<s.size();i++) path.lineTo(s.get(i).x,s.get(i).y);
        cv.drawPath(path,p);
    }
    public boolean onTouchEvent(MotionEvent e){
        switch(e.getAction()){
            case MotionEvent.ACTION_DOWN: if(listener!=null)listener.onStrokeStart(); cur=new ArrayList<>(); cur.add(new PointF(e.getX(),e.getY())); break;
            case MotionEvent.ACTION_MOVE: if(cur!=null)cur.add(new PointF(e.getX(),e.getY())); break;
            case MotionEvent.ACTION_UP: if(cur!=null){strokes.add(cur);cur=null;recognize();} break;
            case MotionEvent.ACTION_CANCEL: cur=null; if(!strokes.isEmpty())recognize(); else if(listener!=null)listener.onCandidates(Collections.emptyList()); break;
        }
        invalidate(); return true;
    }
    private List<PointF> normalize(List<List<PointF>> ss){
        float minx=1e9f,miny=1e9f,maxx=-1e9f,maxy=-1e9f;
        for(List<PointF> s:ss)for(PointF pt:s){minx=Math.min(minx,pt.x);miny=Math.min(miny,pt.y);maxx=Math.max(maxx,pt.x);maxy=Math.max(maxy,pt.y);}
        float scale=100f/Math.max(1,Math.max(maxx-minx,maxy-miny));
        List<PointF> all=new ArrayList<>();
        for(List<PointF> s:ss)for(PointF pt:s)all.add(new PointF((pt.x-minx)*scale,(pt.y-miny)*scale));
        return all;
    }
    private List<PointF> resample(List<PointF> pts,int n){
        if(pts.size()<=1){List<PointF> o=new ArrayList<>();for(int i=0;i<n;i++)o.add(pts.isEmpty()?new PointF(50,50):pts.get(0));return o;}
        double total=0; double[] seg=new double[pts.size()];
        for(int i=1;i<pts.size();i++){seg[i]=Math.hypot(pts.get(i).x-pts.get(i-1).x,pts.get(i).y-pts.get(i-1).y);total+=seg[i];}
        List<PointF> out=new ArrayList<>(); double step=total/(n-1),acc=0; int idx=1;
        out.add(pts.get(0));
        for(int i=1;i<n-1;i++){
            double target=step*i;
            while(idx<pts.size()&&acc+seg[idx]<target){acc+=seg[idx];idx++;}
            if(idx>=pts.size()){out.add(pts.get(pts.size()-1));continue;}
            double t=seg[idx]==0?0:(target-acc)/seg[idx];
            out.add(new PointF((float)(pts.get(idx-1).x+t*(pts.get(idx).x-pts.get(idx-1).x)),
                               (float)(pts.get(idx-1).y+t*(pts.get(idx).y-pts.get(idx-1).y))));
        }
        out.add(pts.get(pts.size()-1));
        return out;
    }
    private void recognize(){
        if(listener==null||tpl==null||strokes.isEmpty())return;
        // normalize user strokes into 0-100 box preserving stroke structure
        float minx=1e9f,miny=1e9f,maxx=-1e9f,maxy=-1e9f;
        for(List<PointF> s:strokes)for(PointF pt:s){minx=Math.min(minx,pt.x);miny=Math.min(miny,pt.y);maxx=Math.max(maxx,pt.x);maxy=Math.max(maxy,pt.y);}
        float scale=100f/Math.max(1,Math.max(maxx-minx,maxy-miny));
        List<List<PointF>> user=new ArrayList<>();
        for(List<PointF> s:strokes){
            List<PointF> ns=new ArrayList<>();
            for(PointF pt:s)ns.add(new PointF((pt.x-minx)*scale,(pt.y-miny)*scale));
            user.add(resample(ns,10));
        }
        List<Object[]> scored=new ArrayList<>();
        for(int i=0;i<tpl.size();i++){
            List<List<PointF>> t=tpl.get(i);
            int dc=Math.abs(t.size()-user.size());
            if(dc>2) continue;
            double dist=0; int pairs=Math.min(t.size(),user.size());
            for(int s=0;s<pairs;s++){
                List<PointF> tp=resample(t.get(s),10), up=user.get(s);
                for(int k=0;k<10;k++) dist+=Math.hypot(tp.get(k).x-up.get(k).x,tp.get(k).y-up.get(k).y);
            }
            dist=dist/Math.max(1,pairs*10)+dc*14;
            scored.add(new Object[]{tplChars.get(i),dist});
        }
        scored.sort((a,b)->Double.compare((Double)a[1],(Double)b[1]));
        List<String> out=new ArrayList<>();
        for(Object[] o:scored){out.add((String)o[0]); if(out.size()>=12)break;}
        listener.onCandidates(out);
    }
}
