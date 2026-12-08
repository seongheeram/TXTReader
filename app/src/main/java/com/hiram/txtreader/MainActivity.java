package com.hiram.txtreader;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.widget.EditText;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.content.Context;
import android.database.Cursor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileOutputStream;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.PopupMenu;
import android.text.Selection;
import android.text.TextPaint;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.BackgroundColorSpan;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements TextToSpeech.OnInitListener {
    private static final int PICK_TXT = 101;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<String> chunks = new ArrayList<>();
    private final ArrayList<Integer> chunkStarts = new ArrayList<>();
    private TextToSpeech tts;
    // Absolute UTF-16 character offsets for pages, computed from the visible TextView dimensions.
    private final ArrayList<Integer> pageStarts = new ArrayList<>();
    private int currentPage = 0;
    private TextView pageLabel;
    private EditText searchInput;
    private String searchTerm = "";
    private int searchMatchStart = -1;
    private int searchMatchEnd = -1;
    private int searchResultIndex = 0;
    private int searchResultCount = 0;
    private TextView searchStatus;
    private String currentFileKey = "";
    private boolean paginationPending = false;
    private TextView title, progress, body, speedLabel, locationLabel;
    private Button timerButton;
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
        timerMode = getPreferences(0).getInt("timer_mode", 3);
        if (timerMode < 0 || timerMode > 3) timerMode = 3;
        resetTimer();
        tts = new TextToSpeech(this, this);
        // ACTION_GET_CONTENT grants only temporary access. Reopen the private snapshot
        // so the last book and its reading position survive process restarts.
        File lastBook = new File(getFilesDir(), "last_opened.txt");
        if (lastBook.isFile()) loadFile(Uri.fromFile(lastBook), false);
        else {
            String legacyUri = getPreferences(0).getString("uri", null);
            if (legacyUri != null) loadFile(Uri.parse(legacyUri), false);
        }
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
        // Compact overflow menu: only Open and Find, as requested.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(header);
        TextView heading = label("TXT 낭독기", 27, Color.rgb(25,44,70));
        heading.setTypeface(null, Typeface.BOLD);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        Button menuButton = button("⋮");
        menuButton.setContentDescription("더보기 메뉴");
        menuButton.setTextSize(25);
        header.addView(menuButton, new LinearLayout.LayoutParams(dp(56),dp(54)));
        menuButton.setOnClickListener(v -> {
            PopupMenu menu = new PopupMenu(this, menuButton);
            menu.getMenu().add(0, 1, 0, "열기");
            menu.getMenu().add(0, 2, 1, "찾기");
            menu.setOnMenuItemClickListener(item -> {
                if (item.getItemId() == 1) { pickFile(); return true; }
                if (item.getItemId() == 2) { showFindDialog(); return true; }
                return false;
            });
            menu.show();
        });
        title = label(fileName, 15, Color.DKGRAY); root.addView(title);
        progress = label("TXT 파일을 선택하면 읽기를 시작할 수 있습니다.", 13, Color.GRAY); root.addView(progress);
        LinearLayout actions = new LinearLayout(this); actions.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(actions);
        playButton = button("▶ 재생"); actions.addView(playButton, new LinearLayout.LayoutParams(0,dp(58),1));
        timerButton = button("⏱ 계속 재생"); actions.addView(timerButton, new LinearLayout.LayoutParams(0,dp(58),1));
        playButton.setOnClickListener(v -> { if (reading) pause(); else play(); });
        timerButton.setOnClickListener(v -> chooseTimer());
        Button restart = button("↺ 처음부터"); root.addView(restart);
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
            setStartPosition(pageStarts.isEmpty() ? selected : pageStarts.get(currentPage) + selected, true);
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
        // Search input and status are kept in memory but displayed only when ⋮ → 찾기 opens.
        searchInput = new EditText(this);
        searchInput.setSingleLine(true);
        searchInput.setTextSize(16);
        searchInput.setHint("단어 또는 문장 검색");
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { findSearch(false); return true; }
            return false;
        });
        searchStatus = label("검색어를 입력하면 해당 페이지로 이동합니다.",12,Color.GRAY);
        TextView sub = label("텍스트 미리보기 · 읽는 문장 자동 표시",17,Color.rgb(25,44,70)); sub.setTypeface(null,Typeface.BOLD);
        root.addView(sub);
        contentScroll = new ScrollView(this);
        contentScroll.setBackgroundColor(Color.WHITE);
        body = label("파일을 불러오면 여기에 내용이 표시됩니다.",16,Color.rgb(38,44,54));
        body.setTextIsSelectable(true); body.setPadding(dp(16),dp(16),dp(16),dp(16));
        contentScroll.addView(body);
        root.addView(contentScroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout paging = new LinearLayout(this);
        paging.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(paging);
        Button previous = button("◀ 이전");
        paging.addView(previous, new LinearLayout.LayoutParams(0,dp(48),1));
        pageLabel = label("1 / 1 페이지",14,Color.rgb(25,44,70));
        pageLabel.setGravity(Gravity.CENTER);
        paging.addView(pageLabel,new LinearLayout.LayoutParams(0,dp(48),1));
        Button next = button("다음 ▶");
        paging.addView(next,new LinearLayout.LayoutParams(0,dp(48),1));
        previous.setOnClickListener(v -> showPage(currentPage-1));
        next.setOnClickListener(v -> showPage(currentPage+1));
        // Wait until the screen has its real dimensions before calculating page boundaries.
        contentScroll.post(() -> rebuildPages(characterOffset));
    }

    private void showFindDialog() {
        if (fullText.isEmpty()) { toast("TXT 파일을 먼저 열어 주세요."); return; }
        // A fresh input is used for each dialog so it never retains a previous parent.
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setTextSize(16);
        input.setHint("단어 또는 문장");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setText(searchInput.getText());
        input.setSelectAllOnFocus(true);
        LinearLayout area = new LinearLayout(this);
        area.setOrientation(LinearLayout.VERTICAL);
        area.setPadding(dp(20),dp(8),dp(20),0);
        area.addView(input);
        TextView info = label(searchStatus.getText().toString(),12,Color.GRAY);
        area.addView(info);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("찾기")
                .setView(area)
                .setPositiveButton("검색",null)
                .setNeutralButton("다음 결과",null)
                .setNegativeButton("닫기",(d,w) -> {})
                .create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                searchInput.setText(input.getText());
                findSearch(false);
                info.setText(searchStatus.getText());
            });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                searchInput.setText(input.getText());
                findSearch(true);
                info.setText(searchStatus.getText());
            });
        });
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                searchInput.setText(input.getText());
                findSearch(false);
                info.setText(searchStatus.getText());
                return true;
            }
            return false;
        });
        dialog.show();
    }

    private void findSearch(boolean next) {
        if (fullText.isEmpty()) { toast("TXT 파일을 먼저 불러와 주세요."); return; }
        String query = searchInput.getText().toString().trim();
        if (query.isEmpty()) { toast("검색할 단어나 문장을 입력해 주세요."); return; }
        boolean sameQuery = query.equalsIgnoreCase(searchTerm);
        if (!sameQuery) {
            searchTerm = query;
            searchResultCount = countSearchMatches(query);
            searchMatchStart = -1;
            searchMatchEnd = -1;
        }
        if (searchResultCount == 0) {
            searchStatus.setText("검색 결과가 없습니다: " + query);
            toast("검색 결과가 없습니다.");
            return;
        }
        // Fresh search starts at the first match. Next result wraps around at EOF.
        int from = next && sameQuery && searchMatchStart >= 0 ? searchMatchStart + Math.max(1,query.length()) : 0;
        int match = findFrom(query,from);
        if (match < 0 && from > 0) match = findFrom(query,0);
        if (match < 0) { searchStatus.setText("검색 결과가 없습니다."); return; }
        searchMatchStart = match;
        searchMatchEnd = match + query.length();
        searchResultIndex = 1;
        int cursor=0;
        while (cursor<match) {
            int found=findFrom(query,cursor);
            if (found<0 || found>=match) break;
            searchResultIndex++;
            cursor=found+Math.max(1,query.length());
        }
        // Jumping also changes the spoken bookmark, so Play starts at the found text.
        setStartPosition(match,true);
        searchStatus.setText(String.format(Locale.KOREA,"검색 결과 %d / %d · %d페이지 · 이 위치부터 재생 가능",
                searchResultIndex,searchResultCount,currentPage+1));
        // Make the matched word visually distinct from the current spoken sentence.
        showSearchHighlight();
        searchInput.clearFocus();
        InputMethodManager keyboard=(InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE);
        if (keyboard!=null) keyboard.hideSoftInputFromWindow(searchInput.getWindowToken(),0);
    }
    private int findFrom(String query,int start) {
        int until=fullText.length()-query.length();
        for(int i=Math.max(0,start);i<=until;i++)
            if (fullText.regionMatches(true,i,query,0,query.length())) return i;
        return -1;
    }
    private int countSearchMatches(String query) {
        int count=0,from=0;
        while (from<fullText.length()) {
            int found=findFrom(query,from);
            if(found<0) break;
            count++;
            from=found+Math.max(1,query.length());
        }
        return count;
    }
    private void showSearchHighlight() {
        if (searchMatchStart<0 || pageStarts.isEmpty() || !(body.getText() instanceof Spannable)) return;
        int pageStart=pageStarts.get(currentPage);
        int pageEnd=currentPage+1<pageStarts.size()?pageStarts.get(currentPage+1):fullText.length();
        int start=Math.max(searchMatchStart,pageStart)-pageStart;
        int end=Math.min(searchMatchEnd,pageEnd)-pageStart;
        if (start<end && end<=body.length()) {
            ((Spannable)body.getText()).setSpan(
                    new BackgroundColorSpan(Color.rgb(159,221,255)),start,end,Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            final int at=start;
            body.post(() -> {
                if(body.getLayout()!=null) {
                    int line=body.getLayout().getLineForOffset(Math.min(at,body.length()));
                    contentScroll.smoothScrollTo(0,Math.max(0,body.getLayout().getLineTop(line)-dp(24)));
                }
            });
        }
    }
    private void pickFile() {
        // Explicit chooser lists installed activities that support returning a file URI.
        // An arbitrary file-manager app cannot appear unless it implements GET_CONTENT.
        Intent content = new Intent(Intent.ACTION_GET_CONTENT);
        content.addCategory(Intent.CATEGORY_OPENABLE);
        content.setType("text/plain");
        content.putExtra(Intent.EXTRA_MIME_TYPES,
                new String[]{"text/plain", "application/octet-stream", "*/*"});
        content.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent chooser = Intent.createChooser(content, "TXT 파일을 열 탐색기 선택");
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(chooser, PICK_TXT); }
        catch (ActivityNotFoundException e) {
            // SAF documents UI fallback for devices without an appropriate GET_CONTENT handler.
            Intent fallback = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            fallback.addCategory(Intent.CATEGORY_OPENABLE);
            fallback.setType("*/*");
            fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try { startActivityForResult(fallback, PICK_TXT); }
            catch (ActivityNotFoundException ignored) { toast("파일을 선택할 앱이 없습니다."); }
        }
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data) {
        super.onActivityResult(requestCode,resultCode,data);
        if (requestCode != PICK_TXT || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) { toast("파일이 선택되지 않았습니다."); return; }
        loadFile(uri,true);
    }
    private String getDisplayName(Uri uri) {
        if ("content".equals(uri.getScheme())) {
            try (Cursor cursor = getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    String name = cursor.getString(0);
                    if (name != null && !name.isEmpty()) return name;
                }
            } catch (Exception ignored) {}
        }
        String segment = uri.getLastPathSegment();
        return segment == null || segment.isEmpty() ? "선택한 TXT" : segment;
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
            searchTerm = ""; searchMatchStart = -1; searchMatchEnd = -1;
            searchResultCount = 0; searchResultIndex = 0;
            if (searchInput != null) searchInput.setText("");
            if (searchStatus != null) searchStatus.setText("검색어를 입력하면 해당 페이지로 이동합니다.");
            String sourceId = save ? uri.toString() :
                    getPreferences(0).getString("source_uri",uri.toString());
            currentFileKey = "position_" + sourceId.hashCode();
            // A never-opened TXT begins at its first character; each prior TXT has a bookmark.
            characterOffset = Math.max(0, Math.min(getPreferences(0).getInt(currentFileKey,0), fullText.length()));
            updateIndexFromOffset();
            fileName = save ? getDisplayName(uri) :
                    getPreferences(0).getString("last_file_name",getDisplayName(uri));
            title.setText(fileName);
            readingHighlight = null; highlightStart = -1; highlightEnd = -1;
            resetTimer();
            if (save) {
                // GET_CONTENT read permissions expire. Keep a private snapshot for reopening.
                try (FileOutputStream cache = new FileOutputStream(new File(getFilesDir(), "last_opened.txt"))) {
                    cache.write(raw);
                }
                getPreferences(0).edit()
                        .putString("source_uri",sourceId)
                        .putString("last_file_name",fileName)
                        .putString("uri",Uri.fromFile(new File(getFilesDir(),"last_opened.txt")).toString())
                        .apply();
            }
            rebuildPages(characterOffset);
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
                        savePosition();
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
    private void chooseTimer() {
        String[] choices = {"30분", "1시간", "1시간 30분", "계속 재생"};
        new AlertDialog.Builder(this)
            .setTitle("취침 타이머")
            .setSingleChoiceItems(choices, timerMode, (dialog, which) -> {
                timerMode = which;
                getPreferences(0).edit().putInt("timer_mode", timerMode).apply();
                resetTimer();
                dialog.dismiss();
            })
            .setNegativeButton("취소", null)
            .show();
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
        if (timerButton == null) return;
        if (timerMode == 3) {timerButton.setText("⏱ 계속 재생"); return;}
        long actualLeft = left;
        if (reading && remainingMs >= 0 && timerMode != 3)
            actualLeft = Math.max(0, remainingMs - (SystemClock.elapsedRealtime() - startedAtMs));
        // Round up so the initial timer displays 30:00 rather than 29:59.
        long secs = (Math.max(0, actualLeft) + 999) / 1000;
        timerButton.setText(String.format(Locale.KOREA,"⏱ %02d:%02d:%02d",secs/3600,(secs/60)%60,secs%60));
    }
    private void clearHighlight() {
        if (body == null || readingHighlight == null || !(body.getText() instanceof Spannable)) return;
        ((Spannable)body.getText()).removeSpan(readingHighlight);
        readingHighlight = null; highlightStart = -1; highlightEnd = -1;
    }

    // Pagination uses actual rendered font measurements rather than an arbitrary character count.
    // A page corresponds to the number of full text lines that fit inside the reader viewport.
    private void rebuildPages(int desiredOffset) {
        if (body == null || contentScroll == null || pageLabel == null) return;
        int viewportWidth = contentScroll.getWidth() - body.getPaddingLeft() - body.getPaddingRight();
        int viewportHeight = contentScroll.getHeight() - body.getPaddingTop() - body.getPaddingBottom();
        if (viewportWidth <= dp(40) || viewportHeight <= dp(40)) {
            if (!paginationPending) {
                paginationPending = true;
                contentScroll.post(() -> { paginationPending = false; rebuildPages(desiredOffset); });
            }
            return;
        }
        pageStarts.clear(); pageStarts.add(0);
        if (!fullText.isEmpty()) {
            TextPaint paint = body.getPaint();
            android.graphics.Paint.FontMetricsInt fm = paint.getFontMetricsInt();
            int lineHeight = Math.max(1, (fm.descent - fm.ascent) + dp(3));
            int maxLines = Math.max(1, viewportHeight / lineHeight);
            int pos = 0, lines = 0, length = fullText.length();
            while (pos < length) {
                int lineEnd = pos;
                while (lineEnd < length && fullText.charAt(lineEnd) != '\n') lineEnd++;
                if (lineEnd == pos) {
                    pos = Math.min(length, pos+1);
                } else {
                    int amount = paint.breakText(fullText, pos, lineEnd, true, viewportWidth, null);
                    if (amount <= 0) amount = 1;
                    int next = Math.min(lineEnd, pos+amount);
                    // Avoid splitting surrogate pairs when possible.
                    if (next < length && next > pos && Character.isHighSurrogate(fullText.charAt(next-1)) && Character.isLowSurrogate(fullText.charAt(next))) next--;
                    if (next <= pos) next = Math.min(length, pos+amount);
                    pos = next;
                    if (pos == lineEnd && pos < length && fullText.charAt(pos) == '\n') pos++;
                }
                lines++;
                if (lines >= maxLines && pos < length) {
                    pageStarts.add(pos); lines = 0;
                }
            }
        }
        currentPage = pageForOffset(Math.min(Math.max(0,desiredOffset),fullText.length()));
        renderPage();
    }
    private int pageForOffset(int offset) {
        int lo=0, hi=pageStarts.size()-1;
        while (lo<=hi) {
            int mid=(lo+hi)>>>1;
            if (pageStarts.get(mid)<=offset) lo=mid+1; else hi=mid-1;
        }
        return Math.max(0,hi);
    }
    private void showPage(int page) {
        if (pageStarts.isEmpty() || page<0 || page>=pageStarts.size()) return;
        currentPage=page;
        renderPage();
        // Turning a page is for browsing; it does NOT silently jump the audio bookmark.
    }
    private void renderPage() {
        if (pageStarts.isEmpty()) pageStarts.add(0);
        currentPage=Math.max(0,Math.min(currentPage,pageStarts.size()-1));
        int start=pageStarts.get(currentPage);
        int end=currentPage+1<pageStarts.size()?pageStarts.get(currentPage+1):fullText.length();
        clearHighlight();
        displayedText=new SpannableString(fullText.substring(start,end));
        body.setText(displayedText,TextView.BufferType.SPANNABLE);
        pageLabel.setText(String.format(Locale.KOREA,"%d / %d 페이지",currentPage+1,pageStarts.size()));
        contentScroll.scrollTo(0,0);
        if (!fullText.isEmpty() && characterOffset>=start && characterOffset<end)
            applyHighlight(characterOffset);
        showSearchHighlight();
    }
    private void highlightCurrentSentence(int offset) {
        if (body == null || fullText.isEmpty() || pageStarts.isEmpty()) return;
        offset = Math.min(Math.max(offset, 0), fullText.length()-1);
        int page=pageForOffset(offset);
        if (page!=currentPage) { currentPage=page; renderPage(); }
        else applyHighlight(offset);
    }
    private void applyHighlight(int offset) {
        if (pageStarts.isEmpty() || fullText.isEmpty()) return;
        int absoluteStart=offset, absoluteEnd=offset;
        while(absoluteStart>0 && !isSentenceBreak(fullText.charAt(absoluteStart-1))) absoluteStart--;
        while(absoluteEnd<fullText.length() && !isSentenceBreak(fullText.charAt(absoluteEnd))) absoluteEnd++;
        while(absoluteStart<absoluteEnd && Character.isWhitespace(fullText.charAt(absoluteStart))) absoluteStart++;
        if (absoluteEnd<fullText.length() && fullText.charAt(absoluteEnd)!='\n') absoluteEnd++;
        int pageStart=pageStarts.get(currentPage);
        int pageEnd=currentPage+1<pageStarts.size()?pageStarts.get(currentPage+1):fullText.length();
        int start=Math.max(0,absoluteStart-pageStart);
        int end=Math.min(pageEnd,absoluteEnd)-pageStart;
        if (start>=end || end>body.length()) return;
        if (highlightStart==start && highlightEnd==end) return;
        clearHighlight();
        if (!(body.getText() instanceof Spannable)) return;
        readingHighlight = new BackgroundColorSpan(Color.rgb(255,235,130));
        ((Spannable)body.getText()).setSpan(readingHighlight,start,end,Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        highlightStart=start;highlightEnd=end;
    }
    private boolean isSentenceBreak(char c) {
        return c == '\n' || c == '.' || c == '!' || c == '?' || c == '。' || c == '！' || c == '？';
    }
    private void play() {
        if(chunks.isEmpty()) { pickFile(); return; }
        if(!ready) { toast("음성 엔진을 준비 중입니다."); return; }
        if(index>=chunks.size()) {
            index=0; characterOffset=0; savePosition();
            if (!pageStarts.isEmpty()) { currentPage=0; renderPage(); }
        }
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
        if (!fullText.isEmpty() && characterOffset < fullText.length())
            highlightCurrentSentence(characterOffset);
        updateTimerLabel(remainingMs);
        if(tts!=null) tts.stop();
        if(playButton!=null) playButton.setText("▶ 재생");
        savePosition();
    }
    private void savePosition() {
        if (!currentFileKey.isEmpty())
            getPreferences(0).edit().putInt(currentFileKey,characterOffset).apply();
    }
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
        if (scrollToPosition && !pageStarts.isEmpty()) {
            currentPage=pageForOffset(characterOffset);
            renderPage();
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
