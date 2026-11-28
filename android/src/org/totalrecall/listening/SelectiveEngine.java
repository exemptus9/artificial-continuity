package org.totalrecall.listening;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** In-memory selective audio capture. One instance represents one uninterrupted microphone session. */
public final class SelectiveEngine {
    public static final int RATE = 16000;
    public static final int BUFFER_SECONDS = 90;
    public static final String FORGE = "Forge word";
    public static final String POETRY = "Poem line";
    public static final String VERSE = "Possible verse";
    public static final String PERFORMANCE = "Performance";
    public static final String DECISION = "Project decision";
    public static final String CONNECTION = "Connection";
    public static final String MANUAL = "Manual keep";
    public static final String MISSED = "Missed moment";

    private static final int WINDOW = RATE * BUFFER_SECONDS;
    private static final int MAX_CLIP = RATE * 150;
    private static final int END_SILENCE = RATE * 3;
    private static final int MIN_TAIL = RATE * 4;
    private static final int CONTEXT = RATE * 30;
    private static final int MAX_TEXT = 3000;
    private static final int MAX_SEGMENTS = 180;
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}']+");
    private static final Set<String> COMMON = new HashSet<>(Arrays.asList(
        "about", "after", "again", "because", "being", "could", "going", "knowing", "really",
        "something", "thing", "think", "those", "want", "what", "when", "where", "which",
        "with", "would", "yeah", "your", "that", "this", "there", "them", "have", "here",
        "like", "just", "they", "some", "then", "well", "were", "will", "also", "right"
    ));

    public interface Listener {
        void onClip(Clip clip);
        void onPauseRequested();
        default void onVoice(String message,boolean wake) {}
        default void onSession(int action) {}
        default void onSpokenRequest(String request) {}
        default void onChoiceState(SaveChoice choice) {}
        default void onFlag(String reason) {}
    }

    static final String[] WAKES={"hey recall","total recall","lexi","hey lexi"};
    static final String[][] COMMANDS={
        {"Save recent audio","save that","save this","keep that","remember that","save the last minute","keep the last minute","save this idea"},
        {"Recover a missed moment","you missed one","you missed that"},
        {"Start a passage","start a passage","start a poem","start a story","start a draft"},
        {"Finish and save the passage","finish passage","finish the poem","finish the story","finish the draft"},
        {"Pause the microphone","pause recall","pause recording","stop listening","stop recording"},
        {"Start a long session","start a long session","start a special session"},
        {"Finish a long session","finish the session","finish this session"},
        {"Mark a point in a long session","mark this point","mark this line"},
        {"Save a Forge word","keep that word","save that word"},
        {"Save a poem line","keep that line","keep that rhyme","save that line","save that poem"},
        {"Save a project decision","keep that decision","save that decision"},
        {"Choose a save category","save as","save this as","save that as"},
        {"Hear current status","status","what is the status"},
        {"Hear available commands","help","what can i say"},
        {"Repeat the last receipt","repeat","repeat that"},
        {"Hear recent sounds","what do you hear"}
    };
    private static final int KEEP_WORD=8, KEEP_LINE=9, KEEP_DECISION=10, CHOOSE=11, STATUS=12, HELP=13, REPEAT=14, SOUNDS=15;
    static final String[] CHOICE_WORDS={"word","line","decision","cancel"};
    static boolean choiceWord(String words){
        for(String label:CHOICE_WORDS)if(label.equals(words))return true;
        return false;
    }
    static boolean shortChoiceReading(String label,String general){
        if(general==null || general.isEmpty())return true;
        String reading=normalize(general);
        if(choiceWord(reading))return label.equals(reading);
        if(label.equals("cancel") && reading.equals("can sell"))return true;
        if(reading.contains(" "))return false;
        switch(reading){
            case "no": case "nope": case "never": case "not": case "don't": case "dont":
            case "stop": case "wait": case "wrong": case "pause": case "abort": case "discard":return false;
            default:return true;
        }
    }
    static final Pattern WAKE=Pattern.compile("^(?:(?:hey )?(?:recall|lexi|lexie|lexy|alexi|lexy daimon)|total recall)(?: |$)");
    private static final Pattern TRAILING_REQUEST=Pattern.compile(" (hey recall|total recall|hey lexi|lexi) (.+)$");
    private static final Pattern SPOKEN_SAVE_TAIL=Pattern.compile("^(.*?)(?:^| )(?:hey |total )?(recall|lexi|lexie|lexy) (.+)$");
    private static final Pattern MENTIONED=Pattern.compile("(?:^| )(?:say|says|said|saying|quote|quoted|called|command is|command was|example is|dont|don't|do not|never)(?: (?:a|hey|total|they|were|he)){0,2}$");
    private static boolean mentionsCommand(String preceding){return MENTIONED.matcher(preceding.trim()).find();}

    private static boolean reportedAddress(String words){
        if(words==null || words.isEmpty())return false;
        String raw=normalize(words);
        java.util.regex.Matcher wake=SPOKEN_SAVE_TAIL.matcher(raw);
        if(wake.matches() && mentionsCommand(wake.group(1)))return true;
        // A standalone title in a sentence about a movie is a common collision with this wake.
        return raw.matches(".*\\b(?:film|movie|movies) (?:called |named )?(?:total )?recall(?: .*)?");
    }

    // A restricted decoder can hear an addressed ending after unknown prose. Only keep in this
    // case when an independent dictation endpoint hears the same wake and named save category.
    static String corroboratedSave(String restricted,String dictation){
        if(restricted==null || dictation==null)return null;
        java.util.regex.Matcher narrow=SPOKEN_SAVE_TAIL.matcher(restricted);
        java.util.regex.Matcher open=SPOKEN_SAVE_TAIL.matcher(normalize(dictation));
        if(!narrow.matches() || narrow.group(1).isEmpty() || !open.matches())return null;
        if(mentionsCommand(narrow.group(1)) || mentionsCommand(open.group(1)))return null;
        String wake=narrow.group(2),other=open.group(2);
        if(wake.equals("recall")!=other.equals("recall"))return null;
        int action=actionFor(narrow.group(3));
        if(action<KEEP_WORD || action>KEEP_DECISION || action!=actionFor(open.group(3)))return null;
        return wake+" "+narrow.group(3);
    }

    private static final Pattern ADDRESSED_CHOICE_TAIL=Pattern.compile("^.+ (hey recall|total recall|hey lexi|lexi) (save (?:this |that )?as)$");
    // This only asks a question. A second, separate label is still required to write audio.
    private static String corroboratedChoice(String restricted,String original){
        if(restricted==null || original==null || reportedAddress(original))return null;
        java.util.regex.Matcher match=ADDRESSED_CHOICE_TAIL.matcher(restricted);
        if(!match.matches() || CommandEndpoints.REPORTING.matcher(restricted).find())return null;
        String open=normalize(original),request=match.group(2);
        return !CommandEndpoints.REPORTING.matcher(open).find() && CHOICE_READING.matcher(open).matches() && open.endsWith(" "+request)?match.group(1)+" "+request:null;
    }

    /** Reconcile only nearby final endpoints. Prefer ordinary exact commands immediately. */
    static final class CommandEndpoints {
        private String tail,dictation;
        private long tailAt,dictationAt,reportedUntil=-1;
        // A reporting verb often precedes a quoted command but disappears from a later guess.
        // Hold that evidence only through this short utterance, even if the other decoder endpoints first.
        private static final Pattern REPORTING=Pattern.compile("(?:^(?:[a-z]+|(?:the|a|my|our|your|his|her|their|this|that) [a-z]+) (?:said|says|told|quoted)|(?:^| )(?:to say|never|not|dont|don't))(?: |$)");
        String observe(String constrained,String original,String partial,long samples){
            if(partial!=null && REPORTING.matcher(partial).find())reportedUntil=samples+4L*RATE;
            boolean reported=samples<=reportedUntil || (original!=null && REPORTING.matcher(original).find());
            if(constrained==null && original==null)return null;
            if(constrained!=null && grammarMatch(constrained)){
                boolean quoted=reported || reportedAddress(original!=null?original:partial);
                clear();return quoted?null:constrained;
            }
            if(constrained!=null){tail=constrained;tailAt=samples;}
            if(original!=null){dictation=original;dictationAt=samples;}
            if(samples-tailAt>RATE*3/2)tail=null;
            if(samples-dictationAt>RATE*3/2)dictation=null;
            String command=reported?null:corroboratedSave(tail,dictation);
            if(command==null && !reported)command=corroboratedChoice(tail,dictation);
            if(original!=null)reportedUntil=-1;
            if(command!=null)clear();
            return command;
        }
        void clear(){tail=null;dictation=null;reportedUntil=-1;}
    }
    static int actionFor(String words){
        String command=words.replaceFirst("^(?:(?:could|can|would) you |i want (?:you )?to )?(?:please )?","").replaceFirst(" (?:please|for me)$","");
        for(int i=0;i<COMMANDS.length;i++)
            for(int j=1;j<COMMANDS[i].length;j++)if(command.equals(COMMANDS[i][j]))return i;
        if(command.matches("(?:keep|save) (?:the |that )?last (?:minute|moment)"))return 0;
        if(command.matches("(?:stop|pause) (?:total recall|recall|recording|listening)"))return 4;
        return -1;
    }
    static boolean grammarMatch(String words){
        if(words==null||words.contains("[unk]"))return false;
        java.util.regex.Matcher m=WAKE.matcher(words);
        String rest=m.find()?words.substring(m.end()):words;
        return rest.isEmpty()||actionFor(rest)>=0;
    }
    static String guide(){
        StringBuilder guide=new StringBuilder("Say Hey Recall, Total Recall, or Lexi. The panel acknowledges the wake word. Chime and spoken feedback follow your sound settings. Speak the command immediately or within eight seconds.\n");
        for(String[] row:COMMANDS)guide.append("\n").append(row[0]).append(" · ").append(String.join(", ",Arrays.copyOfRange(row,1,row.length)));
        return guide.append("\n\nSay “save as”, then word, line, decision or cancel within eight seconds. The rewind ends when you ask. Word, line and decision saves keep up to the last minute, even mid-passage. In a long session they also add a marker with an eight-second lead-in. Save and missed-moment commands also work alone. Resume from the panel or notification while the microphone is off.").toString();
    }

    public static final class Clip {
        public final short[] audio;
        public final String transcript, category, reason;
        public final long startedAtMillis;
        final boolean finishedByVoice, labeledRewind, fromSpokenChoice;
        // Null for ordinary clips, empty when a deliberate marker has no nearby recognized words.
        final String cueText;

        Clip(short[] audio, String transcript, String category, String reason, long startedAtMillis) {
            this(audio,transcript,category,reason,startedAtMillis,false,null);
        }
        private Clip(short[] audio,String transcript,String category,String reason,long startedAtMillis,boolean byVoice,String cueText){
            this(audio,transcript,category,reason,startedAtMillis,byVoice,cueText,false);
        }
        private Clip(short[] audio,String transcript,String category,String reason,long startedAtMillis,boolean byVoice,String cueText,boolean fromSpokenChoice){
            this.fromSpokenChoice=fromSpokenChoice;
            this.cueText=cueText;
            this.labeledRewind=cueText!=null;
            finishedByVoice=byVoice;
            this.audio = audio;
            this.transcript = transcript;
            this.category = category;
            this.reason = reason;
            this.startedAtMillis = startedAtMillis;
        }
    }

    private final class Segment {
        final String text, normalized, learningText;
        final int source = sourceSequence;
        final long at;
        Segment(String text, long at) { this(text,at,text); }
        Segment(String text,long at,String learningText) {
            this.text = text;
            this.learningText = learningText;
            this.normalized = normalize(text);
            this.at = at;
        }
    }

    private static final class Pronunciation {
        final int syllables;
        final String rhyme;
        Pronunciation(int syllables, String rhyme) {
            this.syllables = syllables;
            this.rhyme = rhyme;
        }
    }

    private static volatile Map<String, Pronunciation> dictionary = java.util.Collections.emptyMap();

    /** Loads the pinned stress/syllable/rhyme projection from a packaged asset, once per process. */
    public static synchronized void loadPronunciations(java.io.InputStream gzip) throws java.io.IOException {
        if (!dictionary.isEmpty()) return;
        Map<String, Pronunciation> index = new HashMap<>(180000);
        Map<String, Pronunciation> shared = new HashMap<>();
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.util.zip.GZIPInputStream(gzip), java.nio.charset.StandardCharsets.US_ASCII))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int first = line.indexOf('\t'), second = line.lastIndexOf('\t');
                if (first < 1 || second <= first || second == line.length() - 1)
                    throw new java.io.IOException("Damaged pronunciation index");
                String key = line.substring(first + 1);
                Pronunciation value = shared.get(key);
                if (value == null) {
                    int count;
                    try { count = Integer.parseInt(line.substring(first+1,second)); }
                    catch (NumberFormatException ex) { throw new java.io.IOException("Invalid syllable count",ex); }
                    value = new Pronunciation(count,line.substring(second+1));
                    shared.put(key,value);
                }
                index.put(line.substring(0,first),value);
            }
        }
        if (index.size() != 124903) throw new java.io.IOException("Incomplete pronunciation index");
        dictionary = index;
    }

    public static int pronunciationCount() { return dictionary.size(); }
    private int sensitivity;
    /** -1 stricter, 0 balanced, +1 exploratory. Explicit commands always retain their meaning. */
    public synchronized void setSensitivity(int value) { sensitivity = Math.max(-1, Math.min(1, value)); }

    private static final Pattern LETTER_RUN = Pattern.compile("(?:^| )(?:[a-z] ){2,}[a-z](?: |$)");
    private static final Set<String> ROUTINE = new HashSet<>(Arrays.asList(
        "buy","buying","bought","shopping","groceries","grocery","receipt","ingredients",
        "errands","appointment","appointments","laundry","items","checklist","orders","order",
        "checkout","percent","dollars","invoice","discount","quantity","restock","pickup"));
    private static boolean routineLine(String s) {
        if (s.matches(".*\\d.*")) return true;
        for (String word : s.split(" ")) if (ROUTINE.contains(word)) return true;
        return has(s,"pick up","i need to get","i need the","on the list","we need some","do we have","i also need");
    }
    private static String endRhyme(String word) {
        if (word == null || word.length() < 2 || BOILERPLATE.contains(word)) return "";
        Pronunciation p = dictionary.get(word);
        return p == null ? "" : p.rhyme;
    }
    private static int syllables(String word) {
        Pronunciation p = dictionary.get(word);
        return p == null ? Math.max(1,word.replaceAll("[^aeiouy]+"," ").trim().split(" +").length) : p.syllables;
    }
    private static final class Line {
        final String[] words;
        final int rhythm;
        final String end;
        Line(String line) {
            words=line.split(" ");
            int total=0;
            for (String word:words) total+=syllables(word);
            rhythm=total; end=words[words.length-1];
        }
    }
    private static boolean similarLength(int a,int b) { return Math.abs(a-b)<= Math.max(2,Math.min(a,b)/3); }
    private static boolean rhymes(String a,String b) {
        if (a.equals(b) || a.endsWith(b) && a.length()-b.length()>2 && b.length()>4 || b.endsWith(a) && b.length()-a.length()>2 && a.length()>4) return false;
        String rhyme=endRhyme(a);
        return !rhyme.isEmpty() && rhyme.equals(endRhyme(b));
    }
    private static boolean alliterates(Line line) {
        Set<String> unique = new HashSet<>();
        int[] initials = new int[26];
        for (String word:line.words) {
            if (word.length()<3 || COMMON.contains(word) || BOILERPLATE.contains(word) || !unique.add(word)) continue;
            char initial=word.charAt(0);
            if (initial>='a' && initial<='z' && ++initials[initial-'a']>=3) return true;
        }
        return false;
    }
    private static boolean repeatedOpening(Line a,Line b) {
        return a.words.length>=4 && b.words.length>=4 && a.words[0].equals(b.words[0]) && a.words[1].equals(b.words[1])
            && !a.end.equals(b.end) && !COMMON.contains(a.words[0]) && !COMMON.contains(a.words[1]);
    }
    /** ASR can emit a single long breath instead of line breaks. Detect three different rhyming
        words at similar syllabic intervals, including the final word of the recognized phrase. */
    private static boolean internalVerse(Line line) {
        String[] words=line.words;
        if (words.length<10 || words.length>90) return false;
        int end=words.length-1;
        int[] beats=new int[words.length+1];
        for(int i=0;i<words.length;i++) beats[i+1]=beats[i]+syllables(words[i]);
        for(int mid=Math.max(2,end-13);mid<=end-3;mid++){
            if(!rhymes(words[mid],words[end]))continue;
            for(int first=Math.max(2,mid-13);first<=mid-3;first++){
                if(rhymes(words[first],words[end]) && rhymes(words[first],words[mid])
                    && similarLength(beats[mid+1]-beats[first+1],beats[end+1]-beats[mid+1]))return true;
            }
        }
        return false;
    }

    private Hit verse(Segment current) {
        if(routineLine(current.normalized)) return null;
        Line now=new Line(current.normalized);
        if(internalVerse(now))return new Hit(VERSE,"Three different words rhyme at similar syllabic intervals inside one utterance.",5);
        if(now.words.length<3||now.words.length>20)return null;
        List<Line> lines=new ArrayList<>();
        lines.add(now);
        java.util.Iterator<Segment> reverse=recent.descendingIterator();
        long newer=at;
        while(reverse.hasNext() && lines.size()<4){
            Segment past=reverse.next();
            if(past.source!=current.source || newer-past.at>14L*RATE || at-past.at>36L*RATE || routineLine(past.normalized))break;
            Line candidate=new Line(past.normalized);
            if(candidate.words.length<3 || candidate.words.length>20)break;
            lines.add(candidate);
            newer=past.at;
        }
        if(lines.size()>=2){
            Line prior=lines.get(1);
            if(now.words.length>=5 && prior.words.length>=5 && similarLength(now.rhythm,prior.rhythm)
                && rhymes(now.end,prior.end) && (alliterates(now)||alliterates(prior)))
                return new Hit(VERSE,"Two similarly paced lines rhyme and one also clusters initial sounds.",5);
        }
        if(lines.size()<3)return null;
        Line prev=lines.get(1), oldest=lines.get(2);
        if(!similarLength(now.rhythm,prev.rhythm)||!similarLength(prev.rhythm,oldest.rhythm))return null;
        if(rhymes(now.end,prev.end)&&rhymes(prev.end,oldest.end)&&rhymes(now.end,oldest.end))
            return new Hit(VERSE,"Three successive phrases have similar lengths and distinct rhyming endings.",5);
        if(lines.size()==4 && rhymes(now.end,oldest.end) && rhymes(prev.end,lines.get(3).end)
                && similarLength(oldest.rhythm,lines.get(3).rhythm))
            return new Hit(VERSE,"Four similarly paced phrases form an alternating end-rhyme pattern.",5);
        if(repeatedOpening(now,prev) && repeatedOpening(prev,oldest) && now.words.length>=5)
            return new Hit(VERSE,"Three similarly paced lines repeat an opening with different endings.",5);
        int soundPatterns=(alliterates(now)?1:0)+(alliterates(prev)?1:0)+(alliterates(oldest)?1:0);
        if(soundPatterns>=2 && (rhymes(now.end,prev.end)||rhymes(now.end,oldest.end)
                || repeatedOpening(now,prev) || repeatedOpening(prev,oldest) || soundPatterns==3))
            return new Hit(VERSE,"Repeated line lengths, clustered initial sounds and parallel phrasing.",4);
        return null;
    }
    private static boolean unknownCandidate(String word) {
        return !dictionary.isEmpty() && word.length()>=5 && word.length()<=35 && word.matches("[a-z]+")
            && !dictionary.containsKey(word);
    }
    private static Hit coinage(String now,String previous) {
        if(has(now,"a word i made up","word that i made up","word i just made up","a word i invented",
                "a word i coined","just coined","just invented a word","just made up a word",
                "i made up the word","i made up a word","my own word","this is my neologism","i coined the term",
                "i made that word up","i made this word up","word i just invented","word i invented","i call this word"))
            return new Hit(FORGE,"You explicitly described a word as one you invented.",7);
        boolean correction = has(now,"no i mean","no wait","no it's","i mean","actually it's","it's pronounced","i pronounce it");
        if (correction && !previous.isEmpty() && previous.split(" ").length<=6 && now.split(" ").length<=10) {
            // ASR often splits a coined word into familiar words: compare compact spoken forms.
            String before=previous.replaceFirst("^(?:a |the |it's |a word )","").replace(" ","");
            String after=now.replaceFirst("^(?:no i mean |no wait |no it's |i mean |actually it's |it's pronounced |i pronounce it )","").replace(" ","");
            int commonPrefix=0;
            while(commonPrefix<Math.min(before.length(),after.length()) && before.charAt(commonPrefix)==after.charAt(commonPrefix))commonPrefix++;
            if(Math.min(before.length(),after.length())>=7 && commonPrefix>=5 &&
                    (unknownCandidate(before)||unknownCandidate(after)))return new Hit(FORGE,"A short name or term was repeated with a pronunciation correction.",4);
        }
        if(LETTER_RUN.matcher(now).find() && (has(now+" "+previous,"word","spell","spelled","spelling","i call it","letters")
                    || previous.split(" ").length<=5 && !previous.isEmpty() && !routineLine(previous)))
            return new Hit(FORGE,"A short candidate term was followed by spoken spelling.",5);
        String[] words=now.split(" ");
        if(words.length>18)return null;
        for(String w:words) {
            if(!unknownCandidate(w))continue;
            if(has(previous,w) || java.util.Collections.frequency(Arrays.asList(words),w)>1)
                return new Hit(FORGE,"A candidate outside the local pronunciation dictionary was repeated.",4);
            for(String candidate:previous.split(" ")){
                if(!unknownCandidate(candidate) || candidate.length()<6 || w.length()<6)continue;
                if(smallEdit(candidate,w) && previous.split(" ").length<=7 && words.length<=7)
                    return new Hit(FORGE,"Two short phrases try similar spellings of a candidate term.",4);
            }
        }
        return null;
    }
    private static boolean smallEdit(String a,String b) {
        if(Math.abs(a.length()-b.length())>1)return false;
        int i=0,j=0,edits=0;
        while(i<a.length()&&j<b.length()){
            if(a.charAt(i)==b.charAt(j)){i++;j++;continue;}
            if(++edits>1)return false;
            if(a.length()>=b.length())i++;
            if(a.length()<=b.length())j++;
        }
        return edits+(a.length()-i)+(b.length()-j)==1;
    }
    private static final class Hit {
        final String category, reason;
        final int score;
        Hit(String category, String reason, int score) {
            this.category = category;
            this.reason = reason;
            this.score = score;
        }
    }

    /** An explicitly saved/reviewed example. Only a bounded lexical fingerprint survives in memory. */
    public static final class Example {
        final Set<String> terms;
        final String category;
        final boolean positive;
        final String markedWord;
        public Example(String transcript, String category, boolean positive) {
            this(transcript,category,positive,false);
        }
        Example(String transcript,String category,boolean positive,boolean deliberatelyLabeled) {
            String source = transcript == null ? "" : transcript;
            // The end of a retrospective clip is closest to the user's manual marker.
            if (source.length() > 1500) source = source.substring(source.length() - 1500);
            this.terms = learningTerms(source);
            String exact=normalize(source);
            markedWord=deliberatelyLabeled && FORGE.equals(category) && unknownCandidate(exact) ? exact : null;
            this.category = category == null ? "" : category;
            this.positive = positive;
        }
    }

    private static final Set<String> BOILERPLATE = new HashSet<>(Arrays.asList(
        "lexi", "lexie", "lexy", "recall", "missed", "minute", "moment", "last", "please",
        "keep", "save", "wanted", "mean", "means", "decided", "decision", "using", "should",
        "somebody", "someone", "maybe", "other", "very", "over", "again", "somewhere", "only",
        "kind", "back", "actually", "always", "saying", "said", "sounds", "word", "words",
        "into", "much", "actually", "first", "just", "every", "this", "does", "doing", "then",
        "need", "make", "really", "like", "will", "we're", "we'll", "let's", "know", "want"
    ));

    private static Set<String> learningTerms(String raw) {
        String[] words = normalize(raw).split(" ");
        Set<String> result = new HashSet<>();
        for (int i = words.length - 1; i >= 0 && result.size() < 48; i--) {
            String word = words[i];
            if (word.length() >= 4 && !COMMON.contains(word) && !BOILERPLATE.contains(word)) result.add(word);
        }
        return result;
    }

    private static double similarity(Set<String> query, Set<String> example) {
        if (query.size() < 2 || example.size() < 2) return 0;
        int common = 0;
        for (String word : query) if (example.contains(word)) common++;
        // Require at least two content words and meaningful coverage in the new phrase.
        // The stored example may include lead-in and hence many unrelated words.
        if (common < 2 || 2 * common < query.size()) return 0;
        return common / Math.sqrt((double) query.size() * Math.min(example.size(), query.size() * 2));
    }

    private final ArrayList<Example> examples = new ArrayList<>();
    /** Most recent examples first; repeating the same review never multiplies its influence. */
    public synchronized void setExamples(List<Example> values) {
        examples.clear();
        if (values == null) return;
        for (Example value : values) {
            if (value != null && !value.terms.isEmpty()) examples.add(value);
            if (examples.size() == 32) break;
        }
    }

    private final Listener listener;
    private final long origin;
    private final short[] ring = new short[WINDOW];
    private final ArrayDeque<Segment> recent = new ArrayDeque<>();
    private final Map<String, Integer> feedback = new HashMap<>();
    private final LinkedHashSet<String> tags = new LinkedHashSet<>();
    private final LinkedHashSet<String> reasons = new LinkedHashSet<>();
    private final List<String> keptWords = new ArrayList<>();
    private int speaker, sourceSequence;
    private boolean mediaSource, otherSpeaker, singing;
    private long attributedUntil=-1;
    synchronized void voiceEvidence(int voice, boolean media, boolean other, boolean sung) {
        if(voice!=speaker || media!=mediaSource || other!=otherSpeaker){
            sourceSequence++;
            attributedUntil=-1;
        }
        speaker=voice;
        mediaSource=media;
        otherSpeaker=other;
        singing=sung;
    }
    private long at, lastLoud, triggerAt, start, previousEnd;
    private long lastVoiceCommand = -10L * RATE;
    private boolean active, stopped, heldVoiceCommand,passage,wakeAnnounced;
    private int lastAction=-1;
    private long awakeUntil=-1, readyAt=-10L*RATE, choiceUntil=-1;
    /** Read-only metadata for a question. The held audio stays on this engine. */
    public static final class SaveChoice {
        static final SaveChoice NONE=new SaveChoice("",0);
        final String token;
        final int seconds;
        private SaveChoice(String token,int seconds){this.token=token;this.seconds=seconds;}
    }
    private SaveChoice choice=SaveChoice.NONE;
    private Clip pendingRewind;
    private int choiceCueSamples,wakeCueSamples;
    private String interim = "";
    private long interimAt = -1, scoredPartialAt = -3L * RATE;
    private int lastPartialLength;
    private String partialSuffix = "";
    private short[] selected;
    private int length;

    public SelectiveEngine(Listener listener) {
        this(listener, System.currentTimeMillis());
    }

    SelectiveEngine(Listener listener, long origin) {
        if (listener == null) throw new IllegalArgumentException("Missing clip listener");
        this.listener = listener;
        this.origin = origin;
    }

    public synchronized boolean isSelecting() { return active; }

    /** Net positive/negative feedback for this category, repopulated from the local catalog at startup. */
    public synchronized void setFeedback(String category, int score) {
        feedback.put(category, Math.max(-4, Math.min(4, score)));
    }

    public synchronized void pcm(short[] samples, int count) {pcm(samples,count,false);}
    synchronized void pcm(short[] samples,int count,boolean faintActivity) {
        if (count < 0 || count > samples.length) throw new IllegalArgumentException("Invalid PCM length");
        if (stopped || count == 0) return;
        // Check silence in short blocks regardless of the audio adapter's batch size.
        for (int offset = 0; offset < count; ) {
            int n = Math.min(320, count - offset);
            if (active) n = Math.min(n, MAX_CLIP - length);
            long energy = 0;
            for (int i = offset; i < offset + n; i++) {
                int sample = samples[i];
                energy += (long) sample * sample;
            }
            int pos = (int)(at % WINDOW);
            int first = Math.min(n, WINDOW - pos);
            System.arraycopy(samples, offset, ring, pos, first);
            if (first < n) System.arraycopy(samples, offset + first, ring, 0, n - first);
            if (active) {
                int room = Math.min(n, MAX_CLIP - length);
                System.arraycopy(samples, offset, selected, length, room);
                length += room;
            }
            at += n;
            offset += n;
            if (faintActivity || energy > (long)n*270*270) lastLoud=at;
            if (active && (length == MAX_CLIP || (passage && length>=RATE*30) || (!passage &&
                (at - triggerAt >= MIN_TAIL && at - lastLoud >= END_SILENCE)))) {
                boolean continueVerse = length == MAX_CLIP && (tags.contains(POETRY) || tags.contains(VERSE) || tags.contains(PERFORMANCE))
                    && at - triggerAt <= 30L * RATE && at - lastLoud < END_SILENCE;
                String continuation=tags.contains(POETRY)?POETRY:tags.contains(PERFORMANCE)?PERFORMANCE:VERSE;
                commit();
                if(passage && !stopped){select(POETRY,"Ongoing requested passage.",0);keptWords.clear();}
                else if (continueVerse && !stopped) {
                    select(continuation, "Continuation of the selected passage after the clip length limit.", 0);
                    keptWords.clear(); // the next final utterance is indexed in the new chunk
                }
            }
        }
        if(pendingRewind!=null){
            if(at>choiceUntil)closeChoice("Save choice expired");
            else{
                int seconds=Math.max(1,(int)((choiceUntil-at+RATE-1)/RATE));
                if(seconds!=choice.seconds)showChoice(new SaveChoice(choice.token,seconds));
            }
        }
        if(awakeUntil>=0 && at>awakeUntil){
            awakeUntil=-1;wakeAnnounced=false;
            listener.onVoice("Wake window ended · say Hey Recall again",false);
        }
        discardExpired();
    }

    /** Feed one recognizer hypothesis. Partials replace each other; finals append exactly once. */
    public synchronized void text(String words, boolean isFinal) {text(words,isFinal,true);}
    synchronized void text(String words, boolean isFinal,boolean allowAutomatic) {
        text(words,isFinal,allowAutomatic,words);
    }
    // Commands always parse the first reading. Confirmed spellings can inform only the saved cue and relevance.
    synchronized void text(String words,boolean isFinal,boolean allowAutomatic,String reading) {
        if (stopped || words == null) return;
        String body = words.trim();
        if (body.length() > MAX_TEXT) body = body.substring(body.length() - MAX_TEXT);
        if (!isFinal && !body.equals(interim)) interimAt = at;
        if (!isFinal) interim = body;
        String n = normalize(body);
        if (n.isEmpty()) {
            if (isFinal) clearInterim();
            return;
        }
        if(choicePending() && choiceWord(n)){
            if(isFinal){clearInterim();answerChoice(choice.token,n);}
            return;
        }
        if(isFinal){
            java.util.regex.Matcher tail=TRAILING_REQUEST.matcher(n);
            if(tail.find() && actionFor(tail.group(2))>=0 && !mentionsCommand(n.substring(0,tail.start()))){
                String leading=n.substring(0,tail.start());
                String spokenPrefix=leading;
                if(reading!=null){
                    String display=normalize(reading);
                    java.util.regex.Matcher marked=TRAILING_REQUEST.matcher(display);
                    if(marked.find() && actionFor(marked.group(2))==actionFor(tail.group(2)))spokenPrefix=display.substring(0,marked.start());
                }
                text(leading,true,allowAutomatic,spokenPrefix);
                n=n.substring(tail.start()+1);
            }
        }
        java.util.regex.Matcher prefix=WAKE.matcher(n);
        boolean addressed=prefix.find();
        String request=addressed?n.substring(prefix.end()):n;
        int action=actionFor(request);
        // Keep the existing generic shortcut when these two phrases are spoken without a wake.
        if(action==KEEP_LINE && !addressed && at>awakeUntil &&
            (request.contains("save that line") || request.contains("save that poem")))action=0;
        if(addressed && !wakeAnnounced && !(action>=0 && action==lastAction && at-lastVoiceCommand<RATE*2)){
            listener.onVoice("Wake heard · ready for a command",true);
            awakeUntil=at+RATE*8;wakeCueSamples=0;wakeAnnounced=true;
        }
        if(addressed && request.isEmpty()){
            if(isFinal){
                if(at-readyAt>=2L*RATE){listener.onSpokenRequest("ready");readyAt=at;}
                wakeAnnounced=false;
            }
            return;
        }
        if(action>=0 && (addressed || at<=awakeUntil || action<=1 || (action==3 && passage))){
            // Wait for an endpoint on short conversational phrases so "save that for later"
            // cannot become a save while its sentence is still being decoded.
            if(!isFinal && (!addressed || (action!=4 && !request.endsWith("last minute"))))return;
            if(action!=lastAction || at-lastVoiceCommand>=RATE*2){
                lastAction=action;lastVoiceCommand=at;
                clearInterim();
                if(action==0||action==1){
                    listener.onVoice(at==0?"No audio buffered yet":"Command heard · saving recent audio",false);
                    if(action==0)keep();else missed();
                }else if(action==2){
                    if(!passage){passage=true;select(POETRY,"You started a passage by voice.",RATE*4);}
                    listener.onVoice("Capturing passage · say finish passage to save",false);
                }else if(action==3){
                    if(passage){passage=false;commit(true);listener.onVoice("Passage ended",false);}
                    else listener.onVoice("No passage is open",false);
                }else if(action==KEEP_WORD || action==KEEP_LINE || action==KEEP_DECISION){
                    keepAs(action==KEEP_WORD?FORGE:action==KEEP_LINE?POETRY:DECISION);
                }else if(action==CHOOSE){
                    closeChoice(null);
                    pendingRewind=rewindSnapshot(true);
                    if(pendingRewind!=null){
                        choiceUntil=at+8L*RATE;choiceCueSamples=0;
                        listener.onSpokenRequest("choose");
                        showChoice(new SaveChoice(UUID.randomUUID().toString(),8));
                        listener.onVoice("Choose a save category",false);
                    }
                }else if(action==SOUNDS){
                    listener.onSpokenRequest("sounds");
                }else if(action==STATUS || action==HELP || action==REPEAT){
                    listener.onSpokenRequest(action==STATUS?"status":action==HELP?"help":"repeat");
                }else if(action>=5){listener.onSession(action);}
                else{
                    if(passage){passage=false;commit();}
                    listener.onVoice("Pause command heard",false);pause();listener.onPauseRequested();
                }
            }
            if(isFinal){wakeAnnounced=false;awakeUntil=-1;}
            heldVoiceCommand=!isFinal;return;
        }
        if(isFinal && addressed){
            listener.onVoice("Command unclear · try save that or start a passage",false);
            awakeUntil=-1;
        }
        if(isFinal)wakeAnnounced=false;
        // A fast uninterrupted passage may not endpoint for many seconds. Score a growing
        // hypothesis sparingly. Only tentative verse may be selected before the final wording.
        if (!isFinal) {
            if(!allowAutomatic)return;
            String suffix = body.substring(Math.max(0, body.length()-60));
            boolean growing = body.length() >= lastPartialLength + 15 || body.length() == MAX_TEXT && !suffix.equals(partialSuffix);
            if (at - scoredPartialAt >= 2L * RATE && growing) {
                partialSuffix = suffix;
                scoredPartialAt = at;
                lastPartialLength = body.length();
                String[] tokens = n.split(" ");
                String candidate = n;
                if (tokens.length > 70)
                    candidate = String.join(" ",Arrays.asList(tokens).subList(tokens.length - 70,tokens.length));
                Hit hint = detect(new Segment(candidate, at),false);
                if (hint != null && hint.score >= 5 && hint.category.equals(VERSE))
                    select(hint.category, hint.reason, RATE * 45);
            }
            return;
        }
        heldVoiceCommand = false;
        clearInterim();
        discardExpired();
        String wording=reading==null || reading.isEmpty()?body:reading;
        if(wording.length()>MAX_TEXT)wording=wording.substring(wording.length()-MAX_TEXT);
        Segment current = new Segment(body, at, wording);
        if (active) keptWords.add(body);
        // Remember an attribution even when capture policy excludes that utterance.
        if(attributed(current.normalized) || quotedPunctuation(current.text))attributedUntil=at+20L*RATE;
        Hit hit = allowAutomatic?detect(current,true):null;
        recent.addLast(current);
        while (recent.size() > MAX_SEGMENTS) recent.removeFirst();
        if (hit != null) select(hit.category, hit.reason, (hit.category.equals(POETRY) || hit.category.equals(VERSE) || hit.category.equals(PERFORMANCE)) ? RATE * 45 : CONTEXT);
    }

    int bufferedSeconds(){return (int)(Math.min(at,WINDOW)/RATE);}
    boolean passageOpen(){return passage;}
    public synchronized void keep() {
        if (stopped || at == 0) return;
        select(MANUAL, "You asked to keep the preceding minute.", RATE * 60);
        commit();
        if(passage)select(POETRY,"Ongoing requested passage.",0);
    }

    /** A labeled rewind makes its own clip. A passage or automatic selection keeps its boundaries. */
    synchronized void keepAs(String category) {
        if (!FORGE.equals(category) && !POETRY.equals(category) && !DECISION.equals(category))
            throw new IllegalArgumentException("Unknown rewind category");
        Clip snapshot=rewindSnapshot(false);
        if(snapshot!=null)publishRewind(snapshot,category,false);
    }

    synchronized boolean choicePending(){return pendingRewind!=null;}
    synchronized SaveChoice choiceState(){return choice;}
    private void showChoice(SaveChoice next){choice=next;listener.onChoiceState(next);}
    synchronized boolean answerChoice(String token,String answer){
        if(pendingRewind==null || stopped || at>choiceUntil || !choice.token.equals(token) || !choiceWord(answer))return false;
        if(answer.equals("cancel"))closeChoice("Choice canceled");
        else{
            Clip frozen=pendingRewind;
            pendingRewind=null;
            showChoice(SaveChoice.NONE);
            try{publishRewind(frozen,answer.equals("word")?FORGE:answer.equals("line")?POETRY:DECISION,true);}
            finally{listener.onSpokenRequest("choiceClosed");}
        }
        return true;
    }

    /** Continue recording through our prompt while giving the user time to answer it. */
    synchronized void cueAudio(int count){
        if(count<=0)return;
        if(pendingRewind!=null){
            int extend=Math.min(count,3*RATE-choiceCueSamples);
            choiceCueSamples+=extend;choiceUntil+=extend;
        }
        if(awakeUntil>=at){
            int extend=Math.min(count,3*RATE-wakeCueSamples);
            wakeCueSamples+=extend;awakeUntil+=extend;
        }
    }

    synchronized void closeChoice(String message){
        if(pendingRewind==null)return;
        Arrays.fill(pendingRewind.audio,(short)0);
        pendingRewind=null;
        showChoice(SaveChoice.NONE);
        listener.onSpokenRequest("choiceClosed");
        if(message!=null)listener.onVoice(message,false);
    }

    // The independent dictation endpoint can finalize the question just before the restricted
    // decoder confirms it. Keep the original PCM but never teach its short wake/command reading.
    private static final Pattern CHOICE_READING=Pattern.compile("^(?:(?:hey|he|they|can|total|lexi|recall)(?: [^ ]+){0,3} )?save (?:this |that )?as$");
    private Clip rewindSnapshot(boolean spokenChoice){
        if (stopped || at == 0) {
            listener.onVoice("No audio buffered yet", false);
            return null;
        }
        int count = (int)Math.min(at, 60L * RATE);
        long first = at - count;
        short[] audio = new short[count];
        copyRing(first, audio, 0, count);
        ArrayList<String> lines = new ArrayList<>();
        String cue = "";
        long cueStart = Math.max(first, at - 12L * RATE);
        for (Segment segment : recent) {
            if(spokenChoice && segment==recent.peekLast() && at-segment.at<=RATE*3/2
                    && CHOICE_READING.matcher(segment.normalized).matches())continue;
            if (segment.at >= first) lines.add(segment.text);
            if (segment.at >= cueStart) cue = segment.learningText;
        }
        String words = String.join(" ", lines);
        if (!interim.isEmpty() && interimAt >= first && !heldVoiceCommand) {
            if (!words.endsWith(interim)) words = (words + " " + interim).trim();
            if (interimAt >= cueStart) cue = interim;
        }
        return new Clip(audio,words,null,null,origin+first*1000/RATE,false,cueTail(cue));
    }

    private void publishRewind(Clip snapshot,String category,boolean spokenChoice){
        listener.onClip(new Clip(snapshot.audio,snapshot.transcript,category,"You chose to keep this as "+category+".",
            snapshot.startedAtMillis,false,snapshot.cueText,spokenChoice));
    }

    // A single uninterrupted hypothesis can be long. Keep the words nearest the mark.
    static String cueTail(String text) {
        String phrase = text.trim();
        if (phrase.length() <= 240) return phrase;
        int boundary = phrase.indexOf(' ', phrase.length() - 240);
        return boundary >= 0 ? phrase.substring(boundary + 1) : phrase.substring(phrase.length() - 240);
    }

    static boolean labeledCategory(String category) {
        return FORGE.equals(category) || POETRY.equals(category) || DECISION.equals(category);
    }

    public synchronized void missed() {
        if (stopped || at == 0) return;
        select(MISSED, "You marked a missed moment; the preceding buffer was retained.", WINDOW);
        commit();
        if(passage)select(POETRY,"Ongoing requested passage.",0);
    }

    /** Stop normally, preserving a selected clip. Never materialize the ordinary ring buffer. */
    public synchronized void finish() {
        try {
            if (active) commit();
        } finally {
            pause();
        }
    }

    /** Immediately abandon transient data; create a new engine when resuming. */
    public synchronized void pause() {
        stopped = true;
        closeChoice(null);
        active = false;
        Arrays.fill(ring, (short) 0);
        if (selected != null) Arrays.fill(selected, (short) 0);
        selected = null;
        recent.clear();
        keptWords.clear();
        clearInterim();
        tags.clear();
        reasons.clear();
        length = 0;
    }

    private void clearInterim() {
        interim = "";
        interimAt = -1;
        lastPartialLength = 0;
        partialSuffix = "";
        scoredPartialAt = at - 3L * RATE;
    }

    private void discardExpired() {
        while (!recent.isEmpty() && recent.peekFirst().at < at - WINDOW) recent.removeFirst();
        if (interimAt >= 0 && interimAt < at - WINDOW) clearInterim();
    }

    private void select(String category, String reason, int preRoll) {
        boolean manual = category.equals(MANUAL) || category.equals(MISSED);
        long earliest = Math.max(0, at - WINDOW);
        // Automatic clips never repeat the tail of the last committed clip.
        long desiredStart = Math.max(earliest, Math.max(manual ? 0 : previousEnd, at - preRoll));
        if (!active) {
            start = desiredStart;
            length = (int)(at - start);
            selected = new short[MAX_CLIP];
            copyRing(start, selected, 0, length);
            for (Segment segment : recent) if (segment.at >= start) keptWords.add(segment.text);
            active = true;
        } else if (manual && desiredStart < start) {
            int extra = (int)Math.min(start - desiredStart, MAX_CLIP - length);
            System.arraycopy(selected, 0, selected, extra, length);
            copyRing(start - extra, selected, 0, extra);
            List<String> earlier = new ArrayList<>();
            for (Segment segment : recent) if (segment.at >= start - extra && segment.at < start)
                earlier.add(segment.text);
            keptWords.addAll(0, earlier);
            start -= extra;
            length += extra;
        }
        if(!tags.contains(category) && !manual)listener.onFlag(category);
        tags.add(category);
        reasons.add(reason);
        triggerAt = at;
    }

    private void copyRing(long from, short[] to, int atTo, int count) {
        int pos = (int)(from % WINDOW);
        int first = Math.min(count, WINDOW - pos);
        System.arraycopy(ring, pos, to, atTo, first);
        if (first < count) System.arraycopy(ring, 0, to, atTo + first, count - first);
    }

    private void commit(){commit(false);}
    private void commit(boolean byVoice) {
        if (!active) return;
        // A partial can be useful if a button captured the phrase before the ASR endpoint.
        String text = String.join(" ", keptWords);
        if (!interim.isEmpty() && interimAt >= start && !heldVoiceCommand && !text.endsWith(interim))
            text = (text + " " + interim).trim();
        Clip clip = new Clip(Arrays.copyOf(selected, length), text, String.join(" + ", tags),
            String.join(" ", reasons), origin + start * 1000 / RATE,byVoice,null);
        previousEnd = start + length;
        active = false;
        selected = null;
        length = 0;
        tags.clear();
        reasons.clear();
        keptWords.clear();
        if (clip.audio.length > 0) listener.onClip(clip);
    }

    private static String normalize(String s) {
        return NON_WORD.matcher(s.toLowerCase(Locale.ROOT).replace('’', '\'')).replaceAll(" ").trim();
    }

    private static boolean has(String text, String... phrases) {
        String s = " " + text + " ";
        for (String phrase : phrases) if (s.contains(" " + phrase + " ")) return true;
        return false;
    }

    // Anchor at the speaker's own declaration. Embedded/reported/negated claims never
    // supply authorship; a draft also needs material beyond the declaration itself.
    private static final String WORK="(?:poem|song|story|verse|stanza|line|lyric|refrain|chorus|parody)";
    private static final Pattern COMPOSING=Pattern.compile("^(?:(?:okay|so|well|hey|actually) )*(?:"
        +"(?:i'm|i am) (?:writing|drafting|composing|improvising|making up) (?:a new|my own|a|my|this) "+WORK
        +"|i (?:just wrote|just made up|just came up with) (?:a new|my own|a|this) "+WORK
        +"|(?:here's|here is|this is) (?:a new line for my poem|a line for my poem|a line i just wrote|my new verse)"
        +"|a line just came to me)\\b");
    private static final Pattern ATTRIBUTION=Pattern.compile("\\b(?:sing(?:ing)? along|karaoke|cover (?:version|of)"
        +"|(?:the|that|this) (?:song|lyric|poem|line|quote|chorus) (?:goes|says|by|(?:is )?from)"
        +"|lyrics? (?:go|from)|(?:quoting|reciting) (?:the|a|some|someone|somebody)|(?:i'm|i am) (?:just )?quoting"
        +"|(?:she|he|they|someone|somebody|the singer|the poet|the songwriter) (?:said|says|sang|sings|wrote)"
        +"|(?:my|this) favorite lyrics?|not my (?:song|words|line|poem|lyrics)|i didn't write (?:this|that)"
        +"|on the radio|quote unquote|end quote|(?:the|those|these) (?:song )?lyrics)\\b");
    private static final Pattern PERFORMING=Pattern.compile("^(?:i'm|i am|we are|we're) (?:singing|rapping|reciting|performing|doing a cover)(?: |$)");
    private static boolean attributed(String words){return ATTRIBUTION.matcher(words).find();}
    private static boolean quotedPunctuation(String text){
        return text.indexOf('"')>=0 || text.indexOf('“')>=0 || text.indexOf('”')>=0;
    }
    private static boolean material(String words,boolean afterCue){
        if(words.matches("^(?:of (?:computer |source )?code|in (?:the |my )?code|(?:on|for|in) (?:a |the |my )?(?:shopping |grocery |to do )?list)(?: |$).*"))return false;
        if(afterCue && words.matches("^(?:for|about|later|tomorrow|because|if|but|when|after|during|with|inspired by|someday|some day|as soon as)(?: |$).*"))return false;
        return words.trim().split(" ").length>=4 && !routineLine(words) && !attributed(words)
            && !has(words,"i don't know","i haven't started","i haven't written","i have not started","haven't written anything",
                "wish i could","i might write","the meeting","what time","let's talk","need to go","just kidding","never mind","hold on","wait a minute");
    }

    private Hit detect(Segment current,boolean finalized) {
        String s = current.normalized;
        Segment previous = recent.peekLast();
        String earlier = previous != null && previous.source==current.source && at - previous.at <= RATE * 24 ? previous.normalized : "";
        boolean meaning = has(s, "someone who", "somebody who", "it means", "that means", "the word for",
                "a person who", "what it means", "meaning", "means", "i define", "i'd define", "my definition");
        boolean coin = has(s + " " + earlier, "new word", "made up", "i call it", "word i coined",
                "i coined", "how do you spell", "spell it", "i'd call", "i'm calling it", "what if we called");
        boolean shared = sharesDistinctiveWord(s, earlier);
        boolean repeated = repeatedDistinctiveWord(s);
        boolean definitionAfterName = meaning && !earlier.isEmpty() && earlier.split(" ").length <= 6;
        String both = earlier.isEmpty() ? s : earlier + " " + s;
        boolean analogy = has(both, "reminds me of", "connected to", "just like", "the same as",
            "the connection", "the link between", "ties into", "connects to", "they're connected", "a parallel");
        boolean explains = has(s, "because", "both", "that's why", "they share", "in the same way");
        boolean choice = has(s, "let's use", "let's go with", "i decided", "i've decided", "the decision is",
            "we'll use", "we will use", "i'm going to use", "the final version", "i want to change");
        boolean task = has(s, "project", "book", "page", "poem", "title", "subtitle", "layout", "website",
                "build", "app", "chapter", "draft", "prototype", "feature", "instructions");
        boolean edit = s.matches("(?:let's |please |we should |i'll )?(?:put|move|change|rename|keep|remove|replace|add) .+");
        List<Hit> options = new ArrayList<>();
        boolean quoted=mediaSource || at<=attributedUntil || attributed(s);
        java.util.regex.Matcher draft=COMPOSING.matcher(s);
        boolean declaration=draft.find();
        boolean priorDeclaration=previous!=null && at-previous.at<=12L*RATE && COMPOSING.matcher(earlier).matches();
        boolean composition=finalized && !quoted && !current.text.endsWith("?") && (declaration && material(s.substring(draft.end()).trim(),true)
            || !declaration && priorDeclaration && material(s,false));
        boolean performing=PERFORMING.matcher(s).find();
        Hit verse=verse(current);
        if(composition){
            options.add(otherSpeaker
                ?new Hit(VERSE,"A voice labeled Another person introduced a draft. Attribution needs review.",6)
                :new Hit(POETRY,"The speaker introduced a new draft and supplied words for it. Authorship is self-reported.",7));
        }else if(finalized && ((performing || PERFORMING.matcher(earlier).find()) && singing || verse!=null && (singing || quoted))){
            options.add(new Hit(PERFORMANCE,quoted?"A lyric or playback cue accompanies the performance. Authorship is unconfirmed.":
                "Vocal performance cues were heard. Authorship is unconfirmed.",6));
        }else if(verse!=null && !quoted && !singing){
            options.add(new Hit(VERSE,verse.reason+" Authorship is unconfirmed.",verse.score));
        }
        if(finalized && !quoted && !otherSpeaker && !performing && !singing){
            Hit invented=coinage(s,earlier);
            if(invented!=null)options.add(invented);
            if(coin || meaning)options.add(new Hit(FORGE,"Language for coining or defining a term.",
                (coin?3:0)+(meaning?2:0)+(shared || repeated || definitionAfterName?2:0)));
        }
        if (choice || (task && edit)) options.add(new Hit(DECISION, "A choice or concrete project edit.",
            (choice ? 4 : 0) + (task && edit ? 4 : 0) + (task ? 1 : 0)));
        if (analogy) options.add(new Hit(CONNECTION, "A comparison followed by an explanation.",
            2 + (explains ? 2 : 0)));
        Set<String> words = learningTerms(current.learningText);
        double bestKeep = 0, bestSkip = 0;
        Map<String,Double> categories = new HashMap<>();
        Example closest = null;
        for (Example example : examples) {
            double similarity = example.markedWord != null && words.contains(example.markedWord) ? 1.0 : similarity(words, example.terms);
            if(!earlier.isEmpty()){
                Set<String> present=new HashSet<>(words);present.retainAll(example.terms);
                if(present.size()>=2)similarity=Math.max(similarity,.88*similarity(learningTerms(previous.learningText+" "+current.learningText),example.terms));
            }
            if (example.positive) {
                if (similarity > bestKeep) { bestKeep = similarity; closest = example; }
                if (labeledCategory(example.category))
                    categories.put(example.category, Math.max(categories.getOrDefault(example.category, 0.0), similarity));
            } else bestSkip = Math.max(bestSkip, similarity);
        }
        // A tie leaves stock rules alone. Feedback changes sensitivity without suppressing manual saves.
        int reviewAdjustment = 0;
        if (bestKeep >= 0.45 && bestKeep > bestSkip + 0.08) {
            String category = "Learned interest";
            if (closest != null && labeledCategory(closest.category)) {
                double rival = 0;
                for (Map.Entry<String,Double> entry : categories.entrySet())
                    if (!entry.getKey().equals(closest.category)) rival = Math.max(rival, entry.getValue());
                if (bestKeep > rival + .08) category = POETRY.equals(closest.category)?VERSE:closest.category;
            }
            List<String> matched = new ArrayList<>();
            for (String word : normalize(current.learningText).split(" "))
                if (words.contains(word) && closest.terms.contains(word) && !matched.contains(word) && matched.size() < 3)
                    matched.add(word);
            options.add(new Hit(category, "Matched words from an earlier save: " + String.join(", ", matched) + ".", 3));
            reviewAdjustment = 1;
        } else if (bestSkip >= 0.45 && bestSkip > bestKeep + 0.08) {
            reviewAdjustment = -2;
        }
        boolean broadcast=has(s,"thanks for watching","like and subscribe","after this commercial break","this episode is sponsored by");
        if(broadcast && (bestKeep<.60 || closest!=null && closest.markedWord!=null))return null;
        Hit best = null;
        for (Hit h : options) {
            if((quoted || singing) && VERSE.equals(h.category) || (quoted || singing || otherSpeaker) && FORGE.equals(h.category))continue;
            int net = feedback.containsKey(h.category) ? feedback.get(h.category) : 0;
            int adjusted = h.score + reviewAdjustment + (net >= 2 ? 1 : net <= -2 ? -1 : 0);
            if (adjusted >= 4 - sensitivity && (best == null || adjusted > best.score))
                best = new Hit(h.category, h.reason, adjusted);
        }
        return best;
    }

    private static Set<String> distinctive(String text) {
        Set<String> set = new HashSet<>();
        for (String w : text.split(" ")) if (w.length() >= 4 && !COMMON.contains(w)) set.add(w);
        return set;
    }

    private static boolean sharesDistinctiveWord(String a, String b) {
        Set<String> words = distinctive(a);
        words.retainAll(distinctive(b));
        return !words.isEmpty();
    }

    private static boolean repeatedDistinctiveWord(String a) {
        Set<String> seen = new HashSet<>();
        for (String w : a.split(" ")) if (w.length() >= 5 && !COMMON.contains(w) && !seen.add(w)) return true;
        return false;
    }

}
