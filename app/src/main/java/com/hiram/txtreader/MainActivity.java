package com.hiram.txtreader;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.text.Selection;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.BackgroundColorSpan;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.AdapterView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Locale;

public class MainActivity extends Activity implements TextToSpeech.OnInitListener {
    private static final int PICK_TXT = 101;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<String> chunks = new ArrayList<>();
    private final ArrayList<Integer> chunkStarts = new ArrayList<>();
    private TextToSpeech tts;
    private TextView title, progress, body, speedLabel, locationLabel, timerLabel;
    private Spinner timerSpinner;
    private SpannableString displayedText;
    private BackgroundColorSpan readingHighlight;
    private int highlightStart = -1, highlightEnd = -1;
    private int timerMode = 3; // 0=30 min, 1=60 min, 2=90 min, 3=unlimited
    private long remainingMs = -1L;
    private long startedAtMs = 0L;
    private boolean timerTickScheduled = false;
    private final Runnable timerTick = new Runnable() {
        @Override public void run() {
            timerTickScheduled = false;
            if (!reading || timerMode == 3) return;
            long left = remainingMs - (SystemClock.elapsedRealtime() - startedAtMs);
            if (left <= 0L) {
                remainingMs = 0;
                stopCurrent();
                progress.setText("취침 타이머가 종료되어 낭독을 멈췄습니다.");
                toast("취침 타이머가 종료되었습니다.");
                return;
            }
            updateTimerLabel(left);
            scheduleTimerTick();
        }
    };
    private SeekBar locationSeek;
    private boolean movingLocation = false;
    private int characterOffset = 0;
    private ScrollView contentScroll;
    private Button playButton;
    private int index = 0;
    private boolean reading = false, ready = false;
    private float speed = 1.0f;
    private String fileName = "파일을 선택해 주세요";
    private String fullText = "";
    private int generation = 0;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.rgb(19, 36, 58));
        getWindow().setNavigationBarColor(Color.rgb(19, 36, 58));
        buildUi();
        tts = new TextToSpeech(this, this);
        String uri = getPreferences(0).getString("uri", null);
        if (uri != null) loadFile(Uri.parse(uri), false);
    }

    private TextView label(String text, int sp, int color) {
        TextView v = new TextView(this);
        v.setText(text); v.setTextSize(sp); v.setTextColor(color);
        v.setPadding(dp(2),dp(7),dp(2),dp(7));
        return v;
    }
    private int dp(int value) { return (int)(getResources().getDisplayMetrics().density * value + 0.5f); }
    private Button button(String text) {
        Button b = new Button(this); b.setText(text); b.setAllCaps(false);
        b.setTextSize(15); return b;
    }
    private void buildUi() {
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18),dp(18),dp(18),dp(12)); root.setBackgroundColor(Color.rgb(247,249,252));
        setContentView(root);
        TextView heading = label("TXT 낭독기", 27, Color.rgb(25,44,70));
        heading.setTypeface(null, Typeface.BOLD); root.addView(heading);
        title = label(fileName, 15, Color.DKGRAY); root.addView(title);
        Button open = button("TXT 파일 불러오기"); root.addView(open);
        open.setOnClickListener(v -> pickFile());
        progress = label("TXT 파일을 선택하면 읽기를 시작할 수 있습니다.", 13, Color.GRAY); root.addView(progress);
        LinearLayout actions = new LinearLayout(this); actions.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(actions);
        playButton = button("▶ 재생"); actions.addView(playButton, new LinearLayout.LayoutParams(0,dp(56),1));
        Button restart = button("↺ 처음부터"); actions.addView(restart, new LinearLayout.LayoutParams(0,dp(56),1));
        playButton.setOnClickListener(v -> { if (reading) pause(); else play(); });
        restart.setOnClickListener(v -> { if (fullText.isEmpty()) { toast("TXT 파일을 먼저 불러와 주세요."); return; } setStartPosition(0, true); play(); });
        locationLabel = label("시작 위치: 0%", 14, Color.rgb(25,44,70)); root.addView(locationLabel);
        locationSeek = new SeekBar(this); locationSeek.setMax(1000); root.addView(locationSeek);
        locationSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int value, boolean fromUser) {
                if (fromUser && !fullText.isEmpty()) {
                    locationLabel.setText(String.format(Locale.KOREA, "시작 위치: %.1f%%", value / 10f));
                }
            }
            public void onStartTrackingTouch(SeekBar s) { movingLocation = true; }
            public void onStopTrackingTouch(SeekBar s) {
                movingLocation = false;
                if (!fullText.isEmpty()) setStartPosition((int)((long)s.getProgress() * fullText.length() / 1000), true);
            }
        });
        Button selectStart = button("선택한 문장부터 읽기"); root.addView(selectStart);
        selectStart.setOnClickListener(v -> {
            if (fullText.isEmpty()) { toast("TXT 파일을 먼저 불러와 주세요."); return; }
            int selected = Selection.getSelectionStart(body.getText());
            if (selected < 0) { toast("아래 본문을 길게 눌러 읽기 시작할 문장을 선택해 주세요."); return; }
            setStartPosition(selected, true);
        });
        TextView instruction = label("본문을 길게 눌러 문장을 선택하거나, 위 슬라이더로 시작 위치를 지정하세요.", 12, Color.GRAY);
        root.addView(instruction);
        speedLabel = label("읽기 속도: 1.0배",14, Color.rgb(25,44,70)); root.addView(speedLabel);
        SeekBar seek = new SeekBar(this); seek.setMax(150); seek.setProgress(50); root.addView(seek);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s,int value,boolean fromUser) {
                speed = 0.5f + value / 100f;
                speedLabel.setText(String.format(Locale.KOREA,"읽기 속도: %.1f배",speed));
                if (tts != null && ready) tts.setSpeechRate(speed);
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) { if (reading) { stopCurrent(); play(); } }
        });
        TextView timerHeading = label("취침 타이머", 15, Color.rgb(25,44,70));
        timerHeading.setTypeface(null, Typeface.BOLD);
        root.addView(timerHeading);
        timerSpinner = new Spinner(this);
        String[] choices = {"30분 후 정지", "1시간 후 정지", "1시간 30분 후 정지", "계속 재생"};
        ArrayAdapter<String> timerAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, choices);
        timerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        timerSpinner.setAdapter(timerAdapter);
        root.addView(timerSpinner);
        timerLabel = label("시간 제한 없이 재생", 13, Color.DKGRAY);
        root.addView(timerLabel);
        timerSpinner.setSelection(3);
        timerSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                timerMode = pos;
                resetTimer();
                updateTimerLabel(remainingMs);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        TextView sub = label("텍스트 미리보기 · 읽는 문장 자동 표시",17,Color.rgb(25,44,70)); sub.setTypeface(null,Typeface.BOLD);
        root.addView(sub);
        contentScroll = new ScrollView(this);
        contentScroll.setBackgroundColor(Color.WHITE);
        body = label("파일을 불러오면 여기에 내용이 표시됩니다.",16,Color.rgb(38,44,54));
        body.setTextIsSelectable(true); body.setPadding(dp(16),dp(16),dp(16),dp(16));
        contentScroll.addView(body);
        root.addView(contentScroll,new LinearLayout.LayoutParams(-1,0,1));
    }

    private void pickFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(intent,PICK_TXT); }
        catch (ActivityNotFoundException e) { toast("파일 선택 앱을 찾을 수 없습니다."); }
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data) {
        super.onActivityResult(requestCode,resultCode,data);
        if (requestCode != PICK_TXT || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData(); if (uri == null) return;
        try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        catch (SecurityException ignored) {}
        loadFile(uri,true);
    }
    private void loadFile(Uri uri,boolean save) {
        try {
            byte[] raw;
            try (InputStream in = getContentResolver().openInputStream(uri); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                if (in == null) throw new Exception("파일을 열 수 없습니다.");
                byte[] buffer = new byte[8192]; int n; int total=0;
                while ((n = in.read(buffer)) != -1) {
                    total += n;
                    if (total > 15_000_000) throw new Exception("파일이 너무 큽니다. 최대 15MB까지 지원합니다.");
                    output.write(buffer,0,n);
                }
                raw=output.toByteArray();
            }
            String decoded = decode(raw);
            if (decoded.trim().isEmpty()) throw new Exception("비어 있는 파일입니다.");
            stopCurrent();
            fullText = decoded; chunks.clear(); chunkStarts.clear(); splitText(fullText);
            characterOffset = save ? 0 : Math.max(0, Math.min(getPreferences(0).getInt("offset",0), fullText.length()));
            updateIndexFromOffset();
            fileName = uri.getLastPathSegment();
            if (fileName == null) fileName="선택한 TXT";
            title.setText(fileName); displayedText = new SpannableString(fullText);
            readingHighlight = null; highlightStart = -1; highlightEnd = -1;
            body.setText(displayedText, TextView.BufferType.SPANNABLE);
            resetTimer();
            contentScroll.scrollTo(0,0);
            if (save) getPreferences(0).edit().putString("uri",uri.toString()).putInt("offset",0).apply();
            updateStatus();
        } catch (Exception e) { toast("불러오기 실패: " + e.getMessage()); }
    }
    private String decode(byte[] bytes) throws Exception {
        if (bytes.length>=3 && (bytes[0]&255)==239 && (bytes[1]&255)==187 && (bytes[2]&255)==191)
            return new String(bytes,3,bytes.length-3,StandardCharsets.UTF_8);
        if (bytes.length>=2 && (bytes[0]&255)==255 && (bytes[1]&255)==254)
            return new String(bytes,2,bytes.length-2,StandardCharsets.UTF_16LE);
        if (bytes.length>=2 && (bytes[0]&255)==254 && (bytes[1]&255)==255)
            return new String(bytes,2,bytes.length-2,StandardCharsets.UTF_16BE);
        try { return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException e) { return Charset.forName("EUC-KR").newDecoder().decode(ByteBuffer.wrap(bytes)).toString(); }
    }
    private void splitText(String text) {
        // TTS engines have text length limits. Split near punctuation/newlines and preserve all content.
        int position=0;
        while(position<text.length()) {
            int end=Math.min(position+900,text.length());
            if(end<text.length()) {
                int best=-1;
                for(int i=end-1;i>position+400;i--) {
                    char c=text.charAt(i);
                    if(c=='\n'||c=='.'||c=='!'||c=='?'||c=='。') { best=i+1; break; }
                }
                if(best!=-1) end=best;
            }
            int first=position;
            while(first<end && Character.isWhitespace(text.charAt(first))) first++;
            int last=end;
            while(last>first && Character.isWhitespace(text.charAt(last-1))) last--;
            if(first<last) { chunkStarts.add(first); chunks.add(text.substring(first,last)); }
            position=end;
        }
    }
    @Override public void onInit(int status) {
        if (status!=TextToSpeech.SUCCESS) { toast("음성 엔진을 시작하지 못했습니다."); return; }
        int result=tts.setLanguage(Locale.KOREAN);
        if(result==TextToSpeech.LANG_MISSING_DATA || result==TextToSpeech.LANG_NOT_SUPPORTED)
            toast("한국어 TTS 음성 데이터를 설치해 주세요.");
        ready = true; tts.setSpeechRate(speed);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {
                main.post(() -> {
                    int[] pair = parseUtteranceId(id);
                    if (pair == null || pair[0] != generation || pair[1] != index || !reading) return;
                    highlightCurrentSentence(characterOffset);
                });
            }
            @Override public void onRangeStart(String id, int start, int end, int frame) {
                main.post(() -> {
                    int[] pair = parseUtteranceId(id);
                    if (pair == null || pair[0] != generation || pair[1] != index || !reading) return;
                    int offset = utteranceBaseOffset + start;
                    if (offset >= 0 && offset < fullText.length()) {
                        characterOffset = offset;
                        highlightCurrentSentence(offset);
                        updateStatus();
                    }
                });
            }
            @Override public void onDone(String id) {
                int[] pair = parseUtteranceId(id);
                if (pair == null) return;
                int gen=pair[0], finished=pair[1];
                main.post(() -> {
                    if (gen!=generation || !reading || finished!=index) return;
                    index++;
                    characterOffset = index < chunkStarts.size() ? chunkStarts.get(index) : fullText.length();
                    savePosition(); updateStatus();
                    if(index>=chunks.size()) {
                        settleTimer(); reading=false; playButton.setText("▶ 다시 듣기");
                        clearHighlight(); updateTimerLabel(remainingMs);
                    }
                    else speakNext();
                });
            }
            @Override public void onError(String id) { main.post(() -> {
                int[] pair = parseUtteranceId(id);
                if (pair != null && pair[0] == generation && reading) stopCurrent();
            }); }
        });
    }
    private int utteranceBaseOffset = 0;
    private int[] parseUtteranceId(String id) {
        if (id == null) return null;
        String[] values = id.split(":");
        if (values.length != 2) return null;
        try { return new int[]{Integer.parseInt(values[0]), Integer.parseInt(values[1])}; }
        catch (NumberFormatException e) { return null; }
    }
    private long timerDurationMs() {
        switch(timerMode) {
            case 0: return 30L * 60_000L;
            case 1: return 60L * 60_000L;
            case 2: return 90L * 60_000L;
            default: return -1L;
        }
    }
    private void resetTimer() {
        main.removeCallbacks(timerTick); timerTickScheduled = false;
        remainingMs = timerDurationMs();
        startedAtMs = SystemClock.elapsedRealtime();
        if (reading && remainingMs > 0) scheduleTimerTick();
        updateTimerLabel(remainingMs);
    }
    private void settleTimer() {
        main.removeCallbacks(timerTick); timerTickScheduled = false;
        if (reading && timerMode != 3 && remainingMs >= 0)
            remainingMs = Math.max(0, remainingMs - (SystemClock.elapsedRealtime() - startedAtMs));
    }
    private void scheduleTimerTick() {
        if (!timerTickScheduled && reading && timerMode != 3) {
            timerTickScheduled = true;
            main.postDelayed(timerTick, 500L);
        }
    }
    private void updateTimerLabel(long left) {
        if (timerLabel == null) return;
        if (timerMode == 3) {timerLabel.setText("시간 제한 없이 재생"); return;}
        long secs = Math.max(0, left) / 1000;
        timerLabel.setText(String.format(Locale.KOREA,"남은 시간 %02d:%02d:%02d%s",
            secs/3600, (secs/60)%60, secs%60, reading ? " · 작동 중" : " · 일시정지"));
    }
    private void clearHighlight() {
        if (body == null || readingHighlight == null || !(body.getText() instanceof Spannable)) return;
        ((Spannable)body.getText()).removeSpan(readingHighlight);
        readingHighlight = null; highlightStart = -1; highlightEnd = -1;
    }
    private void highlightCurrentSentence(int offset) {
        if (body == null || fullText.isEmpty()) return;
        offset = Math.min(Math.max(offset, 0), fullText.length()-1);
        int start=offset, end=offset;
        // Highlight the sentence bounded by punctuation or a line break.
        while(start > 0 && !isSentenceBreak(fullText.charAt(start-1))) start--;
        while(end < fullText.length() && !isSentenceBreak(fullText.charAt(end))) end++;
        while(start < end && Character.isWhitespace(fullText.charAt(start))) start++;
        if (end < fullText.length() && fullText.charAt(end) != '\n') end++;
        if (start >= end) return;
        if (highlightStart == start && highlightEnd == end) return;
        clearHighlight();
        if (!(body.getText() instanceof Spannable)) return;
        readingHighlight = new BackgroundColorSpan(Color.rgb(255,235,130));
        ((Spannable)body.getText()).setSpan(readingHighlight,start,end,Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        highlightStart=start; highlightEnd=end;
        int target = start;
        contentScroll.post(() -> {
            if (body.getLayout() == null) return;
            int line = body.getLayout().getLineForOffset(Math.min(target, body.length()));
            int y = body.getLayout().getLineTop(line);
            int viewport = contentScroll.getHeight();
            // Keep the active sentence in the upper third of the visible text.
            int destination = Math.max(0, y - viewport / 3);
            if (Math.abs(contentScroll.getScrollY() - destination) > dp(28))
                contentScroll.smoothScrollTo(0, destination);
        });
    }
    private boolean isSentenceBreak(char c) {
        return c == '\n' || c == '.' || c == '!' || c == '?' || c == '。' || c == '！' || c == '？';
    }
    private void play() {
        if(chunks.isEmpty()) { toast("TXT 파일을 먼저 불러와 주세요."); return; }
        if(!ready) { toast("음성 엔진을 준비 중입니다."); return; }
        if(index>=chunks.size()) { index=0; characterOffset=0; }
        if (timerMode != 3 && remainingMs <= 0) resetTimer();
        reading=true;
        startedAtMs = SystemClock.elapsedRealtime();
        if (timerMode != 3) scheduleTimerTick();
        updateTimerLabel(remainingMs);
        playButton.setText("Ⅱ 일시정지"); speakNext();
    }
    private void speakNext() {
        if(!reading || index>=chunks.size()) return;
        tts.setSpeechRate(speed);
        String id=generation+":"+index;
        int relative = Math.max(0, Math.min(chunks.get(index).length(), characterOffset - chunkStarts.get(index)));
        String toSpeak = chunks.get(index).substring(relative);
        if (toSpeak.trim().isEmpty()) {
            index++;
            characterOffset = index < chunkStarts.size() ? chunkStarts.get(index) : fullText.length();
            if (index>=chunks.size()) { reading=false; playButton.setText("▶ 다시 듣기"); updateStatus(); return; }
            speakNext(); return;
        }
        utteranceBaseOffset = chunkStarts.get(index) + relative;
        highlightCurrentSentence(utteranceBaseOffset);
        int result=tts.speak(toSpeak,TextToSpeech.QUEUE_FLUSH,null,id);
        if(result==TextToSpeech.ERROR) { reading=false; playButton.setText("▶ 재생"); toast("음성 재생에 실패했습니다."); }
        updateStatus();
    }
    private void pause() { stopCurrent(); updateStatus(); }
    private void stopCurrent() {
        settleTimer();
        generation++; reading=false;
        clearHighlight();
        updateTimerLabel(remainingMs);
        if(tts!=null) tts.stop();
        if(playButton!=null) playButton.setText("▶ 재생");
        savePosition();
    }
    private void savePosition() { getPreferences(0).edit().putInt("offset",characterOffset).apply(); }
    private void updateIndexFromOffset() {
        index = 0;
        if (chunks.isEmpty()) return;
        for (int i = 0; i < chunkStarts.size(); i++) {
            if (chunkStarts.get(i) <= characterOffset) index = i;
            else break;
        }
        if (characterOffset >= fullText.length()) index = chunks.size();
    }
    private void setStartPosition(int offset, boolean scrollToPosition) {
        stopCurrent();
        characterOffset = Math.max(0, Math.min(offset, fullText.length()));
        updateIndexFromOffset();
        savePosition();
        updateStatus();
        if (scrollToPosition && body.getLayout() != null && characterOffset < fullText.length()) {
            int line = body.getLayout().getLineForOffset(characterOffset);
            contentScroll.post(() -> contentScroll.smoothScrollTo(0, Math.max(0, body.getLayout().getLineTop(line) - dp(36))));
        }
    }
    private void updateStatus() {
        if(chunks.isEmpty()) { progress.setText("TXT 파일을 선택하면 읽기를 시작할 수 있습니다."); return; }
        int percent = fullText.isEmpty() ? 0 : (int)((long)characterOffset * 1000 / fullText.length());
        if (!movingLocation) {
            locationSeek.setProgress(percent);
            locationLabel.setText(String.format(Locale.KOREA,"시작 위치: %.1f%% (%d / %d자)",percent/10f,characterOffset,fullText.length()));
        }
        progress.setText("진행: " + Math.min(index+1,chunks.size()) + " / " + chunks.size() + "구간 · " + (reading ? "읽는 중" : "대기 중"));
    }
    private void toast(String message) { Toast.makeText(this,message,Toast.LENGTH_LONG).show(); }
    @Override protected void onDestroy() { stopCurrent(); if(tts!=null) {tts.shutdown();tts=null;} super.onDestroy(); }
}
