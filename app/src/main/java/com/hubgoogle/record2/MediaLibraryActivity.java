package com.hubgoogle.record2;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.MediaController;
import android.widget.VideoView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.util.concurrent.Executors;

/** User-visible, on-device library. Export uses Android's document picker; no storage permission. */
public class MediaLibraryActivity extends Activity {
    private static final int EXPORT_DOCUMENT = 401;
    private static final int MAX_VISIBLE = 40;
    private static final ExportCopy.Queue EXPORTS = new ExportCopy.Queue(
            Executors.newSingleThreadExecutor(task -> new Thread(task, "Record2-export")));
    private File pendingExport;
    private LinearLayout list;
    private MediaPlayer player;
    private File playingFile;
    private String category = "audio";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            String savedCategory = state.getString("selectedCategory");
            if ("audio".equals(savedCategory) || "photos".equals(savedCategory) ||
                    "videos".equals(savedCategory)) category = savedCategory;
            String savedExportName = state.getString("pendingExportName");
            if (savedExportName != null) {
                // Match only our own media files; never restore an arbitrary file path.
                for (File file : Store.mediaFiles(this, category)) {
                    if (file.getName().equals(savedExportName)) { pendingExport = file; break; }
                }
                if (pendingExport == null) {
                    for (File file : incompleteFiles()) {
                        if (file.getName().equals(savedExportName)) { pendingExport = file; break; }
                    }
                }
            }
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(245, 248, 252));
        LinearLayout content = new LinearLayout(this);
        content.setPadding(dp(16), dp(16), dp(16), dp(28));
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);
        setContentView(scroll);

        TextView title = label("我的檔案", 26);
        content.addView(title);
        TextView description = label("錄音、照片與影片僅保存在手機。匯出會讓你自行選擇儲存位置。", 14);
        description.setPadding(0, dp(8), 0, dp(12));
        content.addView(description);

        LinearLayout tabs = new LinearLayout(this);
        Button audios = button("錄音清單");
        Button photos = button("照片清單");
        Button videos = button("影片清單");
        audios.setOnClickListener(v -> { stopPlayback(); category = "audio"; refresh(); });
        photos.setOnClickListener(v -> { stopPlayback(); category = "photos"; refresh(); });
        tabs.addView(audios, new LinearLayout.LayoutParams(0, dp(52), 1f));
        tabs.addView(photos, new LinearLayout.LayoutParams(0, dp(52), 1f));
        videos.setOnClickListener(v -> { stopPlayback(); category = "videos"; refresh(); });
        tabs.addView(videos, new LinearLayout.LayoutParams(0, dp(52), 1f));
        content.addView(tabs);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        content.addView(list);
        Button back = button("返回首頁");
        back.setOnClickListener(v -> finish());
        content.addView(back);
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    private File[] incompleteFiles() {
        if ("audio".equals(category)) return Store.incompleteAudio(this);
        if ("videos".equals(category) && !VideoRecordService.running &&
                !VideoRecordService.starting && !VideoRecordService.stopping) {
            return Store.incompleteVideos(this);
        }
        return new File[0];
    }

    private void refresh() {
        if (list == null) return;
        list.removeAllViews();
        try {
            File[] files = Store.mediaFiles(this, category);
            TextView heading = label(("audio".equals(category) ? "錄音" :
                    "photos".equals(category) ? "照片" : "影片") +
                    "：" + files.length + " 個", 18);
            heading.setPadding(0, dp(20), 0, dp(8));
            list.addView(heading);
            if (files.length == 0) {
                list.addView(label("目前沒有已完成檔案", 14));
            } else {
                int count = Math.min(files.length, MAX_VISIBLE);
                for (int index = 0; index < count; index++) addRow(files[index]);
                if (files.length > count) list.addView(label("僅顯示最近 " + count + " 個檔案", 13));
            }
            // Active partials are excluded. Interrupted files can be exported raw or deleted,
            // but they are never listed among completed playable recordings.
            File[] unfinished = incompleteFiles();
            if (unfinished.length > 0) {
                boolean audio = "audio".equals(category);
                TextView warning = label((audio ? "未完成錄音：" : "未完成影片：") + unfinished.length +
                        " 個（異常中斷，可能無法播放；可以匯出原始檔或刪除）", 15);
                warning.setPadding(0, dp(20), 0, dp(8));
                list.addView(warning);
                for (int index = 0; index < Math.min(unfinished.length, MAX_VISIBLE); index++) {
                    addIncompleteRow(unfinished[index], audio);
                }
            }
        } catch (RuntimeException ex) {
            list.addView(label("讀取檔案失敗：" + ex.getMessage(), 14));
        }
    }

    private void addIncompleteRow(File file, boolean audio) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(10), dp(10), dp(10), dp(10));
        row.addView(label(file.getName() + "（" + (file.length() / 1024) +
                " KB；尚未完成，無法保證可播放）", 13));
        LinearLayout actions = new LinearLayout(this);
        Button export = button("匯出原始檔");
        export.setOnClickListener(v -> exportFile(file));
        actions.addView(export, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button delete = button(audio ? "刪除未完成錄音" : "刪除");
        delete.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(audio ? "刪除未完成錄音？" : "刪除未完成片段？")
                .setMessage(file.getName() + "\n刪除後無法復原，請先匯出需要的資料。")
                .setNegativeButton("取消", null)
                .setPositiveButton("刪除", (d, which) -> {
                    if (exportBusy()) return;
                    if (audio && AudioRecordService.isWriting(file)) { refresh(); return; }
                    if (file.delete()) {
                        Store.event(this, audio ? "incomplete_audio_deleted" : "incomplete_video_deleted",
                                file.getName());
                        refresh();
                    } else toast(audio ? "未完成錄音刪除失敗" : "未完成影片刪除失敗");
                }).show());
        actions.addView(delete, new LinearLayout.LayoutParams(0, dp(48), 1f));
        row.addView(actions);
        list.addView(row);
    }

    private void addRow(File file) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(10), dp(10), dp(10), dp(10));
        TextView text = label(file.getName() + "  (" + (file.length() / 1024) + " KB)", 13);
        row.addView(text);
        LinearLayout actions = new LinearLayout(this);
        Button view = button("audio".equals(category) ? "播放" :
                "videos".equals(category) ? "播放影片" : "檢視");
        view.setOnClickListener(v -> {
            if ("audio".equals(category)) togglePlayback(file);
            else if ("videos".equals(category)) previewVideo(file);
            else previewImage(file);
        });
        actions.addView(view, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button export = button("匯出");
        export.setOnClickListener(v -> exportFile(file));
        actions.addView(export, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button delete = button("刪除");
        delete.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("確定刪除？")
                .setMessage(file.getName() + "\n此操作無法復原。")
                .setPositiveButton("刪除", (d, which) -> {
                    if (exportBusy()) return;
                    if (file.equals(playingFile)) stopPlayback();
                    if (file.delete()) {
                        Store.event(this, "file_deleted", file.getName());
                        refresh();
                    } else toast("檔案刪除失敗");
                })
                .setNegativeButton("取消", null).show());
        actions.addView(delete, new LinearLayout.LayoutParams(0, dp(48), 1f));
        row.addView(actions);
        list.addView(row);
        View spacer = new View(this);
        spacer.setBackgroundColor(Color.rgb(215, 225, 230));
        list.addView(spacer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
    }

    private void togglePlayback(File file) {
        if (file.equals(playingFile) && player != null) { stopPlayback(); return; }
        stopPlayback();
        try {
            player = new MediaPlayer();
            player.setDataSource(file.getAbsolutePath());
            playingFile = file;
            player.setOnPreparedListener(mp -> mp.start());
            player.setOnCompletionListener(mp -> stopPlayback());
            player.setOnErrorListener((mp, what, extra) -> { stopPlayback(); toast("音檔無法播放"); return true; });
            player.prepareAsync();
        } catch (Exception ex) { stopPlayback(); toast("音檔無法開啟：" + ex.getMessage()); }
    }

    private void stopPlayback() {
        playingFile = null;
        if (player != null) {
            try { player.setOnCompletionListener(null); player.setOnErrorListener(null); player.release(); }
            catch (RuntimeException ignored) {}
            player = null;
        }
    }

    private void previewImage(File file) {
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), options);
            if (options.outWidth <= 0 || options.outHeight <= 0) throw new IllegalStateException("不是有效圖片");
            options.inSampleSize = 1;
            while (options.outWidth / options.inSampleSize > 1024 || options.outHeight / options.inSampleSize > 1024) {
                options.inSampleSize *= 2;
            }
            options.inJustDecodeBounds = false;
            Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
            if (bitmap == null) throw new IllegalStateException("圖片解碼失敗");
            ImageView view = new ImageView(this);
            view.setImageBitmap(bitmap);
            view.setAdjustViewBounds(true);
            view.setPadding(dp(8), dp(8), dp(8), dp(8));
            new AlertDialog.Builder(this).setTitle(file.getName()).setView(view)
                    .setPositiveButton("關閉", null)
                    .setOnDismissListener(d -> bitmap.recycle()).show();
        } catch (Exception ex) { toast("無法檢視圖片：" + ex.getMessage()); }
    }

    private void previewVideo(File file) {
        if (!file.isFile()) { toast("影片檔案不存在"); refresh(); return; }
        FrameLayout container = new FrameLayout(this);
        VideoView video = new VideoView(this);
        container.addView(video, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(260)));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(file.getName())
                .setView(container).setPositiveButton("關閉", null)
                .setOnDismissListener(d -> video.stopPlayback()).create();
        try {
            dialog.show();
            video.setMediaController(new MediaController(this));
            video.setVideoPath(file.getAbsolutePath());
            video.setOnPreparedListener(mp -> video.start());
            video.setOnErrorListener((mp, what, extra) -> {
                toast("影片無法播放");
                return true;
            });
        } catch (Exception ex) {
            dialog.dismiss();
            toast("無法開啟影片：" + ex.getMessage());
        }
    }

    private boolean exportBusy() {
        if (pendingExport == null && !EXPORTS.isBusy()) return false;
        toast("正在匯出，請稍候");
        return true;
    }

    private void exportFile(File file) {
        if (exportBusy()) return;
        if (AudioRecordService.isWriting(file)) { refresh(); return; }
        if (!file.isFile()) { toast("檔案不存在"); refresh(); return; }
        pendingExport = file;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(file.getName().endsWith(".partial") ? "application/octet-stream" :
                file.getName().endsWith(".jpg") ? "image/jpeg" :
                file.getName().endsWith(".mp4") ? "video/mp4" : "audio/mp4");
        intent.putExtra(Intent.EXTRA_TITLE, file.getName());
        try { startActivityForResult(intent, EXPORT_DOCUMENT); }
        catch (Exception ex) { pendingExport = null; toast("無法開啟檔案選擇器：" + ex.getMessage()); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != EXPORT_DOCUMENT) return;
        File file = pendingExport;
        pendingExport = null;
        if (resultCode != RESULT_OK || data == null || data.getData() == null || file == null) return;
        Uri uri = data.getData();
        Context app = getApplicationContext();
        Handler ui = new Handler(Looper.getMainLooper());
        String name = file.getName();
        // Open, stream and close the picked document off the UI thread. Keep no Activity
        // reference, so rotating or leaving the library does not interrupt a selected export.
        if (EXPORTS.start(() -> new FileInputStream(file),
                () -> app.getContentResolver().openOutputStream(uri, "w"), failure -> {
                    if (failure == null) Store.event(app, "file_exported", name);
                    String message = failure == null ? "已匯出：" + name : "匯出失敗：" + failure.getMessage();
                    ui.post(() -> Toast.makeText(app, message, Toast.LENGTH_SHORT).show());
                })) toast("正在匯出：" + name);
        else toast("正在匯出，請稍候");
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("selectedCategory", category);
        if (pendingExport != null) outState.putString("pendingExportName", pendingExport.getName());
    }
    @Override protected void onPause() { stopPlayback(); super.onPause(); }
    private Button button(String text) { Button b = new Button(this); b.setText(text); b.setAllCaps(false); b.setTextSize(13); return b; }
    private TextView label(String text, int sp) { TextView t = new TextView(this); t.setText(text); t.setTextSize(sp); t.setTextColor(Color.rgb(26, 42, 70)); return t; }
    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }
    private int dp(int n) { return (int) (getResources().getDisplayMetrics().density * n + .5f); }
}
