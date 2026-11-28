package org.totalrecall.listening;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import java.util.Locale;
import java.util.Set;

/** Speaks a freshly requested sound description using an installed offline English voice. */
final class SoundAnswerVoice implements AutoCloseable {
    private final SharedPreferences prefs;
    private final Handler main=new Handler(Looper.getMainLooper());
    private TextToSpeech engine;
    private boolean initialized,usable,closed;
    private String pending;
    private long requestedAt,sequence,gate;
    private String playing="";

    SoundAnswerVoice(Context app,SharedPreferences prefs){
        this.prefs=prefs;
        try{engine=new TextToSpeech(app,status->main.post(()->initialize(status)));}
        catch(RuntimeException unavailable){initialized=true;}
    }

    private static boolean localEnglish(Voice voice){
        return voice!=null && !voice.isNetworkConnectionRequired()
            && Locale.ENGLISH.getLanguage().equals(voice.getLocale().getLanguage())
            && (voice.getFeatures()==null || !voice.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED));
    }
    private void initialize(int status){
        if(closed)return;
        initialized=true;
        try{
            if(engine!=null && status==TextToSpeech.SUCCESS){
                Voice best=engine.getDefaultVoice();
                if(!localEnglish(best)){
                    best=null;
                    Set<Voice> installed=engine.getVoices();
                    if(installed!=null)for(Voice candidate:installed)
                        if(localEnglish(candidate) && (best==null || candidate.getQuality()>best.getQuality()))best=candidate;
                }
                usable=best!=null && engine.setVoice(best)==TextToSpeech.SUCCESS;
                if(usable)usable=engine.setOnUtteranceProgressListener(new UtteranceProgressListener(){
                    @Override public void onStart(String id){started(id);}
                    @Override public void onDone(String id){ended(id);}
                    @Override public void onError(String id){ended(id);}
                    @Override public void onStop(String id,boolean interrupted){ended(id);}
                })==TextToSpeech.SUCCESS;
            }
        }catch(RuntimeException missingVoice){usable=false;}
        speakPending();
    }
    void say(String text){
        pending=text;requestedAt=SystemClock.elapsedRealtime();speakPending();
    }
    private void speakPending(){
        if(!initialized || pending==null || closed)return;
        String words=pending;pending=null;
        if(!CaptureCues.enabled(prefs,"spokenAnswers") || SystemClock.elapsedRealtime()-requestedAt>3000)return;
        if(usable){
            String id;
            synchronized(this){id="sound-"+(++sequence);playing=id;}
            Bundle options=new Bundle();
            int setting=prefs.getInt("cueLevel",2);
            options.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME,setting==0?.30f:setting==1?.62f:1f);
            try{if(engine.speak(words,TextToSpeech.QUEUE_FLUSH,options,id)==TextToSpeech.SUCCESS)return;}
            catch(RuntimeException unavailable){}
            ended(id);
        }
        LiveCapture.feedback(words+" · Local spoken voice unavailable");
    }
    private synchronized void started(String id){
        if(playing.equals(id) && gate==0)gate=CuePlaybackGate.begin(12000);
    }
    private synchronized void ended(String id){
        if(!playing.equals(id))return;
        if(gate!=0)CuePlaybackGate.end(gate);
        playing="";gate=0;
    }
    void stop(){
        pending=null;
        if(engine!=null && initialized)try{engine.stop();}catch(RuntimeException ignored){}
        synchronized(this){ended(playing);}
    }
    @Override public void close(){
        closed=true;stop();
        if(engine!=null)engine.shutdown();
    }
}
