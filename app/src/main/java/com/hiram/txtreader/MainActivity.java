package com.hiram.txtreader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.speech.tts.UtteranceProgressListener;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.text.Layout;
import android.util.TypedValue;
import android.view.WindowInsets;
import android.view.WindowManager;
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
import java.util.Collections;
import java.util.Comparator;
import java.util.Set;
import java.util.Locale;

public class MainActivity extends Activity implements TextToSpeech.OnInitListener {
    private static final int PICK_TXT = 101;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<String> chunks = new ArrayList<>();
    private final ArrayList<Integer> chunkStarts = new ArrayList<>();
    private TextToSpeech tts;
    private String chosenVoiceName = "";
    private String selectedEnginePackage = ""; // empty means Android system default
    private int ttsInitGeneration = 0;
    private boolean showVoicesAfterEngineChange = false;
    // Absolute UTF-16 character offsets for pages, computed from the visible TextView dimensions.
    private final ArrayList<Integer> pageStarts = new ArrayList<>();
    private int currentPage = 0;
    private float readerFontSp = 17f;
    private ScaleGestureDetector pinchDetector;
    private boolean pinchActive = false;
    // Separate the screen bookmark from the audio playback bookmark.
    private boolean restoringVisiblePosition = false;
    private int savedViewOffset = 0;
    private int savedViewScrollY = 0;
    private int reflowAnchor = 0;
    private int reflowLineOffset = 0;
    private boolean restoreScrollAfterReflow = false;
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
    private Button timerButton, speedButton;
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
        // Keep Android's status bar (clock/battery) and system navigation visible.
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setStatusBarColor(Color.rgb(19, 36, 58));
        getWindow().setNavigationBarColor(Color.rgb(19, 36, 58));
        getWindow().getDecorView().setSystemUiVisibility(0);
        // Android 15+ (target 35) enforces edge-to-edge. We reserve physical space
        // for BOTH system bars explicitly so the bottom controls never get covered.
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        readerFontSp = Math.max(12f, Math.min(36f, getPreferences(0).getFloat("reader_font_sp", 17f)));
        speed = getPreferences(0).getFloat("reading_speed", 1.0f);
        selectedEnginePackage = getPreferences(0).getString("selected_tts_engine", "");
        chosenVoiceName = getPreferences(0).getString(voicePreferenceKey(selectedEnginePackage), "");
        if (speed != 1.0f && speed != 1.2f && speed != 1.4f && speed != 1.6f && speed != 2.0f) speed = 1.0f;
        buildUi();
        timerMode = getPreferences(0).getInt("timer_mode", 3);
        if (timerMode < 0 || timerMode > 3) timerMode = 3;
        resetTimer();
        initializeEngine(selectedEnginePackage);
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
        final int ink = Color.rgb(29, 43, 63);
        final int pale = Color.rgb(248, 249, 251);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(10), dp(14), dp(12));
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(dp(14) + bars.left, dp(10) + bars.top,
                        dp(14) + bars.right, dp(12) + bars.bottom);
                return insets;
            });
        }
        root.setBackgroundColor(pale);
        setContentView(root);

        // Reader-first layout: small header, full-height book, three bottom controls.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(52)));
        TextView heading = label("TXT 낭독기", 23, ink);
        heading.setTypeface(null, Typeface.BOLD);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        Button menuButton = button("⋮");
        menuButton.setTextSize(25);
        menuButton.setContentDescription("열기 또는 찾기");
        header.addView(menuButton, new LinearLayout.LayoutParams(dp(49), dp(48)));
        menuButton.setOnClickListener(v -> {
            PopupMenu menu = new PopupMenu(this, menuButton);
            menu.getMenu().add(0, 1, 0, "열기");
            menu.getMenu().add(0, 2, 1, "찾기");
            menu.getMenu().add(0, 3, 2, "음성 설정");
            menu.setOnMenuItemClickListener(item -> {
                if (item.getItemId() == 1) { pickFile(); return true; }
                if (item.getItemId() == 2) { showFindDialog(); return true; }
                if (item.getItemId() == 3) { showVoiceSettings(); return true; }
                return false;
            });
            menu.show();
        });

        title = label("TXT 파일을 열어 주세요", 13, Color.DKGRAY);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        root.addView(title);

        // Keep these status controls available for existing bookmark logic,
        // but do not clutter the reader surface with the old progress/seekbars.
        progress = label("", 12, Color.GRAY);
        progress.setVisibility(View.GONE);
        locationLabel = label("", 12, Color.GRAY);
        locationLabel.setVisibility(View.GONE);
        locationSeek = new SeekBar(this);
        locationSeek.setMax(1000);
        locationSeek.setVisibility(View.GONE);

        searchInput = new EditText(this);
        searchInput.setSingleLine(true);
        searchInput.setHint("단어 또는 문장 검색");
        searchStatus = label("검색어를 입력하면 해당 페이지로 이동합니다.", 12, Color.GRAY);

        // Vertical motion scrolls WITHIN the page. A deliberate horizontal gesture
        // turns to the previous/next page without stealing ordinary vertical scrolling.
        contentScroll = new ScrollView(this) {
            private float downX, downY;
            private boolean tracking;
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                // Pinch gestures exclusively change font size; single-finger gestures
                // retain ordinary scrolling, selection and horizontal page turning.
                if (event.getPointerCount() >= 2 || pinchActive) {
                    pinchDetector.onTouchEvent(event);
                    if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
                        tracking = false;
                        pinchActive = true;
                    }
                    if (event.getActionMasked() == MotionEvent.ACTION_UP ||
                        event.getActionMasked() == MotionEvent.ACTION_CANCEL) pinchActive = false;
                    return true;
                }
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX(); downY = event.getY(); tracking = true;
                        break;
                    case MotionEvent.ACTION_CANCEL:
                        tracking = false;
                        break;
                    case MotionEvent.ACTION_UP:
                        if (tracking && event.getPointerCount() == 1) {
                            float dx = event.getX() - downX;
                            float dy = event.getY() - downY;
                            tracking = false;
                            if (Math.abs(dx) > dp(72) && Math.abs(dx) > Math.abs(dy) * 1.35f) {
                                showPage(currentPage + (dx < 0 ? 1 : -1));
                                event.setAction(MotionEvent.ACTION_CANCEL);
                                super.dispatchTouchEvent(event);
                                return true;
                            }
                        }
                        break;
                }
                return super.dispatchTouchEvent(event);
            }
        };
        contentScroll.setOnScrollChangeListener((View v, int x, int y, int oldX, int oldY) -> {
            if (!restoringVisiblePosition && !restoreScrollAfterReflow && !fullText.isEmpty()) {
                currentPage = pageForOffset(visibleTextOffset());
                updatePageLabel();
                saveVisiblePosition();
            }
        });
        contentScroll.setFillViewport(true);
        contentScroll.setBackgroundColor(Color.WHITE);
        body = label("오른쪽 위 ⋮ → 열기에서 TXT 파일을 선택해 주세요.", 17, ink);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, readerFontSp);
        pinchDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private float gestureFont;
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                // Save the first visible character, not the voice bookmark or page number.
                reflowAnchor = visibleTextOffset();
                reflowLineOffset = visibleLineOffset();
                gestureFont = readerFontSp;
                return true;
            }
            @Override public boolean onScale(ScaleGestureDetector detector) {
                gestureFont = Math.max(12f, Math.min(36f, gestureFont * detector.getScaleFactor()));
                // Visual feedback while the fingers are moving. Repaginate only once
                // at gesture end to avoid repeated expensive layouts.
                body.setTextSize(TypedValue.COMPLEX_UNIT_SP, gestureFont);
                return true;
            }
            @Override public void onScaleEnd(ScaleGestureDetector detector) {
                if (Math.abs(gestureFont - readerFontSp) < 0.3f) return;
                readerFontSp = Math.round(gestureFont * 2f) / 2f;
                getPreferences(0).edit().putFloat("reader_font_sp", readerFontSp).apply();
                body.setTextSize(TypedValue.COMPLEX_UNIT_SP, readerFontSp);
                restoreScrollAfterReflow = true;
                contentScroll.post(() -> rebuildPages(reflowAnchor));
            }
        });
        body.setLineSpacing(dp(5), 1.1f);
        body.setTextIsSelectable(true);
        body.setPadding(dp(17), dp(18), dp(17), dp(18));
        contentScroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        // Recalculate page anchors using the actual rendered document layout.
        // Keep the full document in this TextView; page buttons only jump to anchors.
        body.addOnLayoutChangeListener((v,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom) -> {
            if ((right-left != oldRight-oldLeft) && !fullText.isEmpty() && !paginationPending) {
                final int anchor = visibleTextOffset();
                contentScroll.post(() -> rebuildPages(anchor));
            }
        });
        LinearLayout.LayoutParams bookParams = new LinearLayout.LayoutParams(-1, 0, 1);
        bookParams.topMargin = dp(8);
        root.addView(contentScroll, bookParams);

        LinearLayout paging = new LinearLayout(this);
        paging.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(paging, new LinearLayout.LayoutParams(-1, dp(48)));
        Button previous = button("‹ 이전");
        paging.addView(previous, new LinearLayout.LayoutParams(0, dp(46), 1));
        pageLabel = label("1 / 1", 13, ink);
        pageLabel.setGravity(Gravity.CENTER);
        paging.addView(pageLabel, new LinearLayout.LayoutParams(0, dp(46), 1));
        Button next = button("다음 ›");
        paging.addView(next, new LinearLayout.LayoutParams(0, dp(46), 1));
        previous.setOnClickListener(v -> showPage(currentPage - 1));
        next.setOnClickListener(v -> showPage(currentPage + 1));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(actions, new LinearLayout.LayoutParams(-1, dp(62)));
        playButton = button("▶ 재생");
        speedButton = button(formatSpeed(speed));
        timerButton = button("⏱ 계속 재생");
        // Three equally reachable controls: play | speed | timer.
        LinearLayout.LayoutParams playParams = new LinearLayout.LayoutParams(0, -1, 1.0f);
        playParams.rightMargin = dp(3);
        actions.addView(playButton, playParams);
        LinearLayout.LayoutParams speedParams = new LinearLayout.LayoutParams(0, -1, 0.85f);
        speedParams.leftMargin = dp(3);
        speedParams.rightMargin = dp(3);
        actions.addView(speedButton, speedParams);
        LinearLayout.LayoutParams timerParams = new LinearLayout.LayoutParams(0, -1, 1.4f);
        timerParams.leftMargin = dp(3);
        actions.addView(timerButton, timerParams);
        speedButton.setTextSize(13);
        timerButton.setTextSize(12);
        playButton.setTextSize(13);
        playButton.setOnClickListener(v -> { if (reading) pause(); else play(); });
        speedButton.setOnClickListener(v -> chooseSpeed());
        timerButton.setOnClickListener(v -> chooseTimer());

        // Display text selection remains possible: long-press a phrase, then press play.
        // The selected offset is used only if the user actively selected a range.
        contentScroll.post(() -> rebuildPages(characterOffset));
    }

    private String formatSpeed(float value) {
        return String.format(Locale.KOREA, "%.1f배", value);
    }

    private void chooseSpeed() {
        final float[] rates = {1.0f, 1.2f, 1.4f, 1.6f, 2.0f};
        final String[] labels = {"1배", "1.2배", "1.4배", "1.6배", "2배"};
        int selected = 0;
        for (int i = 0; i < rates.length; i++) {
            if (Math.abs(speed - rates[i]) < 0.01f) { selected = i; break; }
        }
        new AlertDialog.Builder(this)
            .setTitle("읽기 속도")
            .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                boolean wasReading = reading;
                if (wasReading) stopCurrent();
                speed = rates[which];
                getPreferences(0).edit().putFloat("reading_speed", speed).apply();
                speedButton.setText(labels[which]);
                if (tts != null && ready) tts.setSpeechRate(speed);
                dialog.dismiss();
                // Restart the current utterance from the last tracked offset so
                // the new speed applies immediately, not at the next chunk.
                if (wasReading) {
                    updateIndexFromOffset();
                    play();
                }
            })
            .setNegativeButton("취소", null)
            .show();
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
        if (searchMatchStart < 0 || !(body.getText() instanceof Spannable)) return;
        int start = Math.max(0, searchMatchStart);
        int end = Math.min(body.length(), searchMatchEnd);
        if (start >= end) return;
        ((Spannable) body.getText()).setSpan(
                new BackgroundColorSpan(Color.rgb(159, 221, 255)), start, end,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        scrollToOffset(start, true);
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
            savedViewOffset = Math.max(0, Math.min(
                getPreferences(0).getInt(currentFileKey + "_view_offset", characterOffset),
                Math.max(0, fullText.length() - 1)));
            savedViewScrollY = Math.max(0, getPreferences(0).getInt(currentFileKey + "_view_scroll", 0));
            restoringVisiblePosition = true;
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
            rebuildPages(savedViewOffset);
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
    private String voicePreferenceKey(String enginePackage) {
        return enginePackage == null || enginePackage.isEmpty()
                ? "selected_tts_voice" : "tts_voice_" + enginePackage;
    }

    // Each engine gets its own TextToSpeech instance. Engine discovery and audio
    // synthesis are provided by Android; no proprietary voice files are bundled.
    private void initializeEngine(String requestedPackage) {
        stopCurrent();
        ready = false;
        int token = ++ttsInitGeneration;
        if (tts != null) {
            tts.shutdown();
            tts = null;
        }
        TextToSpeech.OnInitListener listener = status -> main.post(() -> {
            if (token != ttsInitGeneration || isFinishing() || isDestroyed()) return;
            if (status != TextToSpeech.SUCCESS) {
                if (requestedPackage != null && !requestedPackage.isEmpty()) {
                    toast("선택한 음성 엔진을 시작할 수 없어 기본 엔진으로 돌아갑니다.");
                    selectedEnginePackage = "";
                    chosenVoiceName = getPreferences(0).getString(voicePreferenceKey(""), "");
                    getPreferences(0).edit().remove("selected_tts_engine").apply();
                    initializeEngine("");
                } else {
                    toast("TTS 초기화 실패: 기기 TTS 음성 데이터와 기본 엔진을 확인해 주세요.");
                }
                return;
            }
            selectedEnginePackage = requestedPackage == null ? "" : requestedPackage;
            chosenVoiceName = getPreferences(0).getString(voicePreferenceKey(selectedEnginePackage), "");
            getPreferences(0).edit().putString("selected_tts_engine", selectedEnginePackage).apply();
            onInit(status);
            if (showVoicesAfterEngineChange && ready) {
                showVoicesAfterEngineChange = false;
                showVoicePicker();
            }
        });
        try {
            if (requestedPackage == null || requestedPackage.isEmpty())
                tts = new TextToSpeech(this, listener);
            else tts = new TextToSpeech(this, listener, requestedPackage);
        } catch (RuntimeException e) {
            if (requestedPackage != null && !requestedPackage.isEmpty()) {
                toast("선택한 엔진을 열 수 없어 기본 엔진을 사용합니다.");
                selectedEnginePackage = "";
                initializeEngine("");
            } else toast("음성 엔진 초기화에 실패했습니다.");
        }
    }

    private void openSystemTtsSettings() {
        try { startActivity(new Intent("com.android.settings.TTS_SETTINGS")); }
        catch (ActivityNotFoundException ex) {
            try { startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS)); }
            catch (ActivityNotFoundException ignored) { toast("휴대폰 설정에서 '텍스트 읽어주기'를 검색해 주세요."); }
        }
    }

    private void showVoiceSettings() {
        String active = selectedEnginePackage.isEmpty() ? "휴대폰 기본 음성 엔진" : selectedEnginePackage;
        new AlertDialog.Builder(this)
                .setTitle("음성 설정")
                .setMessage("현재 엔진: " + active + "\n선택한 음성: "
                        + (chosenVoiceName.isEmpty() ? "기본 한국어 음성" : chosenVoiceName))
                .setItems(new String[]{"음성 엔진 선택", "한국어 음성 선택 · 미리 듣기", "휴대폰 TTS 설정 열기"}, (d, which) -> {
                    if (which == 0) showEnginePicker();
                    else if (which == 1) showVoicePicker();
                    else openSystemTtsSettings();
                })
                .setNegativeButton("닫기", null).show();
    }

    private void showEnginePicker() {
        if (tts == null) {
            toast("TTS 엔진을 시작하지 못했습니다. 휴대폰의 TTS 설정을 확인해 주세요.");
            openSystemTtsSettings();
            return;
        }
        List<TextToSpeech.EngineInfo> installed;
        try { installed = tts.getEngines(); }
        catch (Exception ex) { toast("설치된 음성 엔진 목록을 불러올 수 없습니다."); return; }
        ArrayList<TextToSpeech.EngineInfo> engines = new ArrayList<>();
        if (installed != null) engines.addAll(installed);
        Collections.sort(engines, (a, b) -> String.valueOf(a.label).compareToIgnoreCase(String.valueOf(b.label)));
        String[] entries = new String[engines.size() + 1];
        entries[0] = "휴대폰 기본 음성 엔진";
        int selected = 0;
        for (int i = 0; i < engines.size(); i++) {
            TextToSpeech.EngineInfo info = engines.get(i);
            entries[i + 1] = info.label + " (" + info.name + ")";
            if (info.name.equals(selectedEnginePackage)) selected = i + 1;
        }
        final int[] choice = {selected};
        new AlertDialog.Builder(this)
                .setTitle("설치된 TTS 엔진")
                .setSingleChoiceItems(entries, selected, (dialog, which) -> choice[0] = which)
                .setPositiveButton("선택", (dialog, which) -> {
                    String chosenEngine = choice[0] == 0 ? "" : engines.get(choice[0] - 1).name;
                    if (chosenEngine.equals(selectedEnginePackage)) {
                        showVoicePicker();
                        return;
                    }
                    showVoicesAfterEngineChange = true;
                    // Stop the current book, but retain its saved audio bookmark and visible page.
                    initializeEngine(chosenEngine);
                })
                .setNegativeButton("취소", null).show();
    }

    // Select only Korean voices exposed by the currently installed Android TTS engine.
    // The application does not redistribute proprietary voice data.
    private ArrayList<Voice> installedKoreanVoices() {
        ArrayList<Voice> result = new ArrayList<>();
        if (tts == null || !ready) return result;
        Set<Voice> all;
        try { all = tts.getVoices(); }
        catch (Exception ex) { toast("선택한 TTS 엔진에서 음성 목록을 조회할 수 없습니다."); return result; }
        if (all == null) return result;
        for (Voice v : all) {
            if (v != null && v.getLocale() != null
                    && "ko".equalsIgnoreCase(v.getLocale().getLanguage())) result.add(v);
        }
        Collections.sort(result, Comparator.comparing(Voice::getName, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    private Voice getVoiceByName(String name) {
        if (name == null || name.isEmpty()) return null;
        for (Voice voice : installedKoreanVoices()) {
            if (name.equals(voice.getName())) return voice;
        }
        return null;
    }

    private void applySavedVoice() {
        if (!ready || tts == null || chosenVoiceName.isEmpty()) return;
        Voice voice = getVoiceByName(chosenVoiceName);
        if (voice != null) {
            if (tts.setVoice(voice) != TextToSpeech.SUCCESS)
                toast("저장한 음성을 적용할 수 없습니다. 음성 설정에서 다시 선택해 주세요.");
        }
        else {
            chosenVoiceName = "";
            getPreferences(0).edit().remove(voicePreferenceKey(selectedEnginePackage)).apply();
        }
    }

    private String voiceLabel(Voice voice) {
        String label = voice.getName();
        String lang = voice.getLocale().toLanguageTag();
        return label + " (" + lang + ")"
                + (voice.isNetworkConnectionRequired() ? " · 인터넷 필요" : " · 오프라인 가능");
    }

    private void showVoicePicker() {
        if (!ready || tts == null) {
            toast("음성 엔진을 준비 중입니다.");
            return;
        }
        ArrayList<Voice> voices = installedKoreanVoices();
        if (voices.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("한국어 음성이 없습니다")
                    .setMessage("휴대폰 설정의 텍스트 읽어주기(TTS)에서 한국어 음성을 설치하거나 음성 엔진을 변경해 주세요.")
                    .setPositiveButton("TTS 설정 열기", (d, w) -> openSystemTtsSettings())
                    .setNegativeButton("닫기", null)
                    .show();
            return;
        }
        String[] labels = new String[voices.size()];
        int initial = 0;
        for (int i = 0; i < voices.size(); i++) {
            labels[i] = voiceLabel(voices.get(i));
            if (voices.get(i).getName().equals(chosenVoiceName)) initial = i;
        }
        int[] chosen = {initial};
        Voice previous = tts.getVoice();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("한국어 음성 선택")
                .setSingleChoiceItems(labels, initial, (d, which) -> chosen[0] = which)
                .setPositiveButton("이 음성 사용", (d, w) -> {
                    // Stop sample speech without overwriting the visible page position.
                    tts.stop();
                    Voice selected = voices.get(chosen[0]);
                    int result = tts.setVoice(selected);
                    if (result == TextToSpeech.SUCCESS) {
                        chosenVoiceName = selected.getName();
                        getPreferences(0).edit().putString(voicePreferenceKey(selectedEnginePackage), chosenVoiceName).apply();
                        tts.setSpeechRate(speed);
                        toast("음성을 변경했습니다.");
                    } else {
                        if (previous != null) tts.setVoice(previous);
                        toast("이 음성을 사용할 수 없습니다. 다른 음성을 선택해 주세요.");
                    }
                })
                .setNeutralButton("미리 듣기", null)
                .setNegativeButton("취소", (d, w) -> {
                    tts.stop();
                    if (previous != null) tts.setVoice(previous);
                    tts.setSpeechRate(speed);
                })
                .create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                // Preview should not share the book utterance ID or advance its bookmark.
                if (reading) stopCurrent();
                Voice preview = voices.get(chosen[0]);
                if (tts.setVoice(preview) != TextToSpeech.SUCCESS) {
                    toast("이 음성으로 미리 듣기 할 수 없습니다.");
                    return;
                }
                tts.setSpeechRate(speed);
                int result = tts.speak("안녕하세요. TXT 낭독기 음성 미리 듣기입니다.",
                        TextToSpeech.QUEUE_FLUSH, null, "voice_preview");
                if (result == TextToSpeech.ERROR) toast("미리 듣기를 시작하지 못했습니다.");
            });
        });
        dialog.setOnCancelListener(d -> {
            tts.stop();
            if (previous != null) tts.setVoice(previous);
            tts.setSpeechRate(speed);
        });
        dialog.show();
    }

    @Override public void onInit(int status) {
        if (status!=TextToSpeech.SUCCESS) { toast("음성 엔진을 시작하지 못했습니다."); return; }
        int result=tts.setLanguage(Locale.KOREAN);
        if(result==TextToSpeech.LANG_MISSING_DATA || result==TextToSpeech.LANG_NOT_SUPPORTED)
            toast("한국어 TTS 음성 데이터를 설치해 주세요.");
        ready = true; tts.setSpeechRate(speed);
        applySavedVoice();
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

    // The entire TXT remains a single vertically scrollable document.
    // Page anchors are only navigation landmarks, spaced by one reader viewport.
    // This keeps uninterrupted scrolling AND previous/next page buttons.
    private void rebuildPages(int desiredOffset) {
        if (body == null || contentScroll == null || pageLabel == null) return;
        if (!fullText.contentEquals(body.getText())) {
            clearHighlight();
            displayedText = new SpannableString(fullText);
            body.setText(displayedText, TextView.BufferType.SPANNABLE);
            // TextView Layout still refers to the previous book until Android lays out
            // the new text. Re-enter after layout rather than using stale offsets.
            contentScroll.post(() -> rebuildPages(desiredOffset));
            return;
        }
        if (contentScroll.getHeight() <= dp(40) || body.getLayout() == null) {
            if (!paginationPending) {
                paginationPending = true;
                contentScroll.post(() -> {paginationPending = false; rebuildPages(desiredOffset);});
            }
            return;
        }
        Layout layout = body.getLayout();
        int availableHeight = Math.max(dp(60), contentScroll.getHeight() - body.getPaddingTop() - body.getPaddingBottom());
        pageStarts.clear();
        pageStarts.add(0);
        int nextY = availableHeight;
        int lastOffset = 0;
        for (int line = 0; line < layout.getLineCount(); line++) {
            int lineTop = layout.getLineTop(line);
            if (lineTop >= nextY) {
                int offset = layout.getLineStart(line);
                if (offset > lastOffset && offset < fullText.length()) {
                    pageStarts.add(offset);
                    lastOffset = offset;
                }
                nextY = lineTop + availableHeight;
            }
        }
        if (restoringVisiblePosition) {
            final int target = savedViewOffset;
            restoringVisiblePosition = false;
            scrollToOffset(target, false);
        } else if (restoreScrollAfterReflow) {
            restoreScrollAfterReflow = false;
            scrollToOffset(reflowAnchor, false);
        } else {
            scrollToOffset(desiredOffset, false);
        }
        currentPage = pageForOffset(visibleTextOffset());
        updatePageLabel();
        if (characterOffset >= 0 && characterOffset < fullText.length()) applyHighlight(characterOffset);
        if (searchMatchStart >= 0) showSearchHighlight();
    }
    private int pageForOffset(int offset) {
        int lo = 0, hi = pageStarts.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (pageStarts.get(mid) <= offset) lo = mid + 1;
            else hi = mid - 1;
        }
        return Math.max(0, hi);
    }
    private void updatePageLabel() {
        if (pageLabel != null) pageLabel.setText(String.format(Locale.KOREA,
                "%d / %d", currentPage + 1, Math.max(1, pageStarts.size())));
    }
    private void scrollToOffset(int offset, boolean smooth) {
        if (body == null || contentScroll == null) return;
        final int target = Math.max(0, Math.min(offset, fullText.length()));
        contentScroll.post(() -> {
            Layout layout = body.getLayout();
            if (layout == null) return;
            int line = layout.getLineForOffset(Math.max(0, Math.min(target, body.length())));
            int y = Math.max(0, layout.getLineTop(line) + body.getPaddingTop());
            if (smooth) contentScroll.smoothScrollTo(0, y);
            else contentScroll.scrollTo(0, y);
            currentPage = pageForOffset(target);
            updatePageLabel();
        });
    }
    private int visibleTextOffset() {
        if (body == null || body.getLayout() == null || contentScroll == null) return 0;
        Layout layout = body.getLayout();
        int y = Math.max(0, contentScroll.getScrollY() - body.getPaddingTop());
        int line = layout.getLineForVertical(Math.min(y, Math.max(0, layout.getHeight() - 1)));
        return Math.min(fullText.length(), layout.getLineStart(line));
    }
    private int visibleLineOffset() {
        if (body == null || body.getLayout() == null) return 0;
        Layout layout = body.getLayout();
        int y = Math.max(0, contentScroll.getScrollY() - body.getPaddingTop());
        int line = layout.getLineForVertical(Math.min(y, Math.max(0, layout.getHeight() - 1)));
        return y - layout.getLineTop(line);
    }
    private void showPage(int page) {
        if (pageStarts.isEmpty() || page < 0 || page >= pageStarts.size()) return;
        currentPage = page;
        updatePageLabel();
        scrollToOffset(pageStarts.get(page), false);
        // Browsing pages never changes the saved TTS bookmark.
    }
    private void renderPage() {
        // Kept as a navigation helper for older calls; never truncate the document.
        if (pageStarts.isEmpty()) return;
        scrollToOffset(pageStarts.get(Math.max(0, Math.min(currentPage, pageStarts.size()-1))), false);
    }
    private void highlightCurrentSentence(int offset) {
        if (body == null || fullText.isEmpty()) return;
        offset = Math.max(0, Math.min(offset, fullText.length() - 1));
        applyHighlight(offset);
        // Follow audio only while reading, not when manually browsing or reopening.
        if (reading) {
            int top = contentScroll.getScrollY();
            Layout layout = body.getLayout();
            if (layout != null) {
                int y = layout.getLineTop(layout.getLineForOffset(offset)) + body.getPaddingTop();
                if (y < top || y > top + contentScroll.getHeight() - dp(60))
                    scrollToOffset(offset, false);
            }
        }
    }
    private void applyHighlight(int offset) {
        if (fullText.isEmpty() || !(body.getText() instanceof Spannable)) return;
        int start = offset, end = offset;
        while (start > 0 && !isSentenceBreak(fullText.charAt(start-1))) start--;
        while (end < fullText.length() && !isSentenceBreak(fullText.charAt(end))) end++;
        while (start < end && Character.isWhitespace(fullText.charAt(start))) start++;
        if (end < fullText.length() && fullText.charAt(end) != '\n') end++;
        if (start >= end || end > body.length()) return;
        if (highlightStart == start && highlightEnd == end) return;
        clearHighlight();
        readingHighlight = new BackgroundColorSpan(Color.rgb(255,235,130));
        ((Spannable) body.getText()).setSpan(readingHighlight, start, end,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        highlightStart = start;
        highlightEnd = end;
    }
    private boolean isSentenceBreak(char c) {
        return c == '\n' || c == '.' || c == '!' || c == '?' || c == '。' || c == '！' || c == '？';
    }
    private void play() {
        if(chunks.isEmpty()) { pickFile(); return; }
        // A selected phrase overrides the saved bookmark. Otherwise resume normally.
        if (body != null && body.getText() instanceof Spannable) {
            int selection = Selection.getSelectionStart(body.getText());
            int selectionEnd = Selection.getSelectionEnd(body.getText());
            if (selection >= 0 && selectionEnd >= 0 && selection != selectionEnd && !pageStarts.isEmpty()) {
                characterOffset = Math.min(fullText.length(), Math.min(selection, selectionEnd));
                updateIndexFromOffset();
                savePosition();
            }
        }
        if(!ready) { toast("음성 엔진을 준비 중입니다."); return; }
        if(index>=chunks.size()) {
            index=0; characterOffset=0; savePosition();
            // Starting the audio again does not reset the visible browsing position.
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
            applyHighlight(characterOffset);
        updateTimerLabel(remainingMs);
        if(tts!=null) tts.stop();
        if(playButton!=null) playButton.setText("▶ 재생");
        savePosition();
    }
    private void saveVisiblePosition() {
        if (currentFileKey.isEmpty() || fullText.isEmpty() || pageStarts.isEmpty() || contentScroll == null) return;
        getPreferences(0).edit()
            .putInt(currentFileKey + "_view_offset", visibleTextOffset())
            .putInt(currentFileKey + "_view_scroll", contentScroll.getScrollY())
            .apply();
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
            scrollToOffset(characterOffset, false);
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
    @Override protected void onStop() {
        saveVisiblePosition();
        super.onStop();
    }
    @Override protected void onDestroy() { ++ttsInitGeneration; stopCurrent(); if(tts!=null) {tts.shutdown();tts=null;} super.onDestroy(); }
}
