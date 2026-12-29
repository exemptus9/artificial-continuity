package org.totalrecall.listening;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Append-only, explicitly confirmed personal speech corrections.
 * This stores examples; it does not train model weights or alter source transcripts.
 */
final class CorrectionMemory {
    private static final String PREFS="recall-speech";
    private static final String KEY="confirmedCorrections";
    private static final int LIMIT=300;
    private static final Pattern SAFE=Pattern.compile("[\\p{L}][\\p{L}'’-]*(?: [\\p{L}][\\p{L}'’-]*){0,3}");
    static final class Entry {
        final String heard, intended, sourceId;
        final long confirmedAt;
        Entry(String h,String i,String s,long t){heard=h;intended=i;sourceId=s;confirmedAt=t;}
    }
    private CorrectionMemory(){}

    static boolean validPhrase(String value){
        if(value==null)return false;
        String v=value.trim();
        return v.length()<=80 && SAFE.matcher(v).matches();
    }

    /** Call only after the user explicitly chooses and confirms a correction. */
    static synchronized void recordConfirmed(Context context,String heard,String intended,String sourceId){
        if(!validPhrase(heard)||!validPhrase(intended)||heard.trim().equalsIgnoreCase(intended.trim()))
            throw new IllegalArgumentException("Choose two distinct short word phrases");
        if(sourceId==null||sourceId.trim().isEmpty()||sourceId.length()>160)
            throw new IllegalArgumentException("A source reference is required");
        SharedPreferences p=context.getApplicationContext().getSharedPreferences(PREFS,Context.MODE_PRIVATE);
        JSONArray rows;
        try{rows=new JSONArray(p.getString(KEY,"[]"));}
        catch(JSONException bad){rows=new JSONArray();}
        // Idempotency: a repeated confirmation for the same source and pair is not a new lesson.
        for(int i=0;i<rows.length();i++){
            JSONObject prior=rows.optJSONObject(i);if(prior==null)continue;
            if(sourceId.equals(prior.optString("sourceId","")) &&
                heard.trim().equals(prior.optString("heard","")) &&
                intended.trim().equals(prior.optString("intended","")))return;
        }
        // Keep the full confirmation history bounded. Never silently overwrite a prior example.
        if(rows.length()>=LIMIT)throw new IllegalStateException("Correction memory is full; review or export it before adding more.");
        JSONObject row=new JSONObject();
        try{
            row.put("heard",heard.trim());row.put("intended",intended.trim());
            row.put("sourceId",sourceId.trim());row.put("confirmedAt",System.currentTimeMillis());
            rows.put(row);
        }catch(JSONException impossible){throw new IllegalStateException("Could not encode correction",impossible);}
        if(!p.edit().putString(KEY,rows.toString()).commit())throw new IllegalStateException("Could not save confirmed correction");
    }

    static List<Entry> entries(Context context){
        SharedPreferences p=context.getApplicationContext().getSharedPreferences(PREFS,Context.MODE_PRIVATE);
        return entries(p);
    }

    static List<Entry> entries(SharedPreferences p){
        ArrayList<Entry> out=new ArrayList<>();
        try{
            JSONArray rows=new JSONArray(p.getString(KEY,"[]"));
            for(int n=0;n<rows.length();n++){
                JSONObject row=rows.optJSONObject(n);if(row==null)continue;
                String heard=row.optString("heard",""),intended=row.optString("intended","");
                if(!validPhrase(heard)||!validPhrase(intended))continue;
                out.add(new Entry(heard,intended,row.optString("sourceId",""),row.optLong("confirmedAt",0)));
            }
        }catch(JSONException bad){throw new IllegalStateException("Could not read correction memory",bad);}
        return out;
    }
}
