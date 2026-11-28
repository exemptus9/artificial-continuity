package org.totalrecall.listening;

import android.content.Context;
import org.tensorflow.lite.Interpreter;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Operates on a bounded copy of raw input. Inference never holds up the recorder. */
final class SoundScene implements AutoCloseable {
    static final int WINDOW=15600;
    private final Context app;
    private final ArrayBlockingQueue<Frame> queue=new ArrayBlockingQueue<>(1);
    private final Thread worker;
    private short[] samples=new short[WINDOW];
    private int used,sequence;
    private volatile boolean closed;
    private boolean unavailable;
    private volatile int generation;

    SoundScene(Context context){
        app=context.getApplicationContext();
        worker=new Thread(this::run,"Recall sound recognition");worker.setDaemon(true);worker.start();
    }
    private static final class Frame {
        final int generation,sequence; final long time; final short[] samples;
        Frame(int g,int n,short[] pcm){generation=g;sequence=n;samples=pcm;time=LiveCapture.now();}
    }
    void feed(short[] pcm,int count){
        for(int pos=0;pos<count;){
            int copy=Math.min(count-pos,WINDOW-used);
            System.arraycopy(pcm,pos,samples,used,copy);used+=copy;pos+=copy;
            if(used==WINDOW){
                sequence++;
                if(queue.offer(new Frame(generation,sequence,samples)))samples=new short[WINDOW];
                used=0;
            }
        }
    }
    synchronized void reset(){
        generation++;used=0;queue.clear();
        if (unavailable && !closed) LiveCapture.sound("Sound recognition unavailable", Long.MAX_VALUE);
        else LiveCapture.sound("",0);
    }
    @Override public synchronized void close(){closed=true;reset();worker.interrupt();}
    static final class Model implements AutoCloseable {
        private final Interpreter interpreter;
        private final List<String> names=new ArrayList<>();
        private final List<int[]> ids=new ArrayList<>();
        private final List<float[]> thresholds = new ArrayList<>();
        private final float[] input=new float[WINDOW];
        private final float[][] output=new float[1][521];
        private final Set<String> previous = new HashSet<>();
        private final List<Situation> situations = new ArrayList<>();
        private final Deque<Set<String>> recent = new ArrayDeque<>();
        private String situation = "";

        private static final class Situation {
            final String name;
            final List<Set<String>> components = new ArrayList<>();
            Situation(String[] fields) {
                name = fields[0].substring(1);
                for (int i = 1; i < fields.length; i++) {
                    components.add(new HashSet<>(Arrays.asList(fields[i].split("\\|"))));
                }
            }
            boolean supported(Deque<Set<String>> history, Set<String> current) {
                boolean present = false;
                for (Set<String> part : components) {
                    int matches = 0;
                    for (Set<String> frame : history) {
                        if (!Collections.disjoint(part, frame)) matches++;
                    }
                    if (matches < 2) return false;
                    if (!Collections.disjoint(part, current)) present = true;
                }
                return present;
            }
        }
        Model(Context c)throws IOException{
            try(BufferedReader rows=new BufferedReader(new InputStreamReader(c.getAssets().open("listening/sound-groups.tsv"),"UTF-8"))){
                for(String line;(line=rows.readLine())!=null;){
                    String[] fields=line.split("\\t");
                    if (fields[0].startsWith("@")) {
                        situations.add(new Situation(fields));
                        continue;
                    }
                    names.add(fields[0]);
                    thresholds.add(fields.length == 4
                        ? new float[] {Float.parseFloat(fields[2]), Float.parseFloat(fields[3])}
                        : new float[] {.36f, .70f});
                    ArrayList<Integer> indexes=new ArrayList<>();
                    for(String run:fields[1].split(",")){
                        String[] ends=run.split("-");
                        for(int i=Integer.parseInt(ends[0]);i<=Integer.parseInt(ends[ends.length-1]);i++)indexes.add(i);
                    }
                    int[] index=new int[indexes.size()];for(int i=0;i<index.length;i++)index[i]=indexes.get(i);
                    ids.add(index);
                }
            }
            try(InputStream in=c.getAssets().open("offline-speech/yamnet.tflite")){
                ByteBuffer model=ByteBuffer.allocateDirect(4126810).order(ByteOrder.nativeOrder());
                byte[] chunk=new byte[16384];int n;
                while((n=in.read(chunk))!=-1)model.put(chunk,0,n);
                model.rewind();interpreter=new Interpreter(model,new Interpreter.Options().setNumThreads(1));
            }
        }
        void restart(){
            previous.clear();
            recent.clear();
            situation = "";
        }
        String recognize(short[] pcm){
            for(int i=0;i<WINDOW;i++)input[i]=pcm[i]/32768f;
            interpreter.run(input,output);
            Set<String> next=new HashSet<>();String first="",second="";float high=-1,low=-1;
            for(int g=0;g<ids.size();g++){
                String name=names.get(g);float value=0;
                for(int index:ids.get(g))value=Math.max(value,output[0][index]);
                if(value<thresholds.get(g)[0])continue;
                next.add(name);
                if(value<thresholds.get(g)[1] && !previous.contains(name))continue;
                if(value>high){second=first;low=high;first=name;high=value;}
                else if(value>low){second=name;low=value;}
            }
            previous.clear();previous.addAll(next);
            Set<String> current = new HashSet<>();
            if (!first.isEmpty()) current.add(first);
            if (!second.isEmpty()) current.add(second);
            situation = "";
            if (current.isEmpty()) {
                recent.clear();
            } else {
                if (recent.size() == 4) recent.removeFirst();
                recent.addLast(current);
                for (Situation suggestion : situations) {
                    if (suggestion.supported(recent, current)) {
                        situation = suggestion.name;
                        break;
                    }
                }
            }
            return second.isEmpty()?first:first+" + "+second;
        }
        @Override public void close(){interpreter.close();}
    }
    private void run(){
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        try(Model model=new Model(app)){
            int lastGeneration=-1,last=-1;
            while(!closed){
                Frame f=queue.poll(500,TimeUnit.MILLISECONDS);
                if(f==null || f.generation!=generation || LiveCapture.now()-f.time>2000)continue;
                if(lastGeneration!=f.generation || last+1!=f.sequence)model.restart();
                String name=model.recognize(f.samples);
                if (!model.situation.isEmpty()) name=model.situation+" ("+name+")";
                lastGeneration=f.generation;last=f.sequence;
                synchronized(this){if(!closed && generation==f.generation)LiveCapture.sound(name.isEmpty()?"No clear sound match":"Possible · "+name,f.time);}
            }
        }catch(InterruptedException ignored){Thread.currentThread().interrupt();}
        catch(IOException|RuntimeException|LinkageError failure){
            synchronized(this){
                unavailable = true;
                if(!closed)LiveCapture.sound("Sound recognition unavailable",Long.MAX_VALUE);
            }
        }
    }
}
