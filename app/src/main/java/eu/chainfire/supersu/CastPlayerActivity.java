package eu.chainfire.supersu;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.VideoView;

/**
 * Fullscreen hardware-accelerated video player for DLNA and Web WLAN casting.
 * Supports D-pad play/pause, seek +/-15s, volume up/down, and DLNA remote commands.
 */
public class CastPlayerActivity extends Activity {

    private VideoView videoView;
    private TextView osdText;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String currentTitle = "WLAN 投屏";
    private boolean receiverRegistered = false;

    private final Runnable hideOsdTask = new Runnable() {
        @Override
        public void run() {
            if (osdText != null) {
                osdText.setVisibility(View.GONE);
            }
        }
    };

    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            if (videoView != null) {
                try {
                    boolean playing = videoView.isPlaying();
                    long pos = Math.max(0, videoView.getCurrentPosition());
                    long dur = Math.max(0, videoView.getDuration());
                    TvManagerService.updatePlayerState(playing ? "PLAYING" : "PAUSED_PLAYBACK", pos, dur);
                } catch (Exception ignored) {
                }
            }
            handler.postDelayed(this, 1000);
        }
    };

    private final BroadcastReceiver cmdReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || videoView == null || isFinishing()) return;
            String cmd = intent.getStringExtra(TvManagerService.EXTRA_CMD);
            if ("PAUSE".equals(cmd)) {
                if (videoView.isPlaying()) {
                    videoView.pause();
                    showOsd("已暂停  " + formatStatus());
                }
            } else if ("RESUME".equals(cmd)) {
                if (!videoView.isPlaying()) {
                    videoView.start();
                    showOsd("继续播放  " + formatStatus());
                }
            } else if ("STOP".equals(cmd)) {
                finish();
            } else if ("SEEK".equals(cmd)) {
                long ms = intent.getLongExtra(TvManagerService.EXTRA_SEEK_MS, 0);
                videoView.seekTo((int) ms);
                showOsd("跳转至 " + DlnaCastServer.formatMsToHms(ms));
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        videoView = new VideoView(this);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        root.addView(videoView, vlp);

        UiTheme.Palette p = UiTheme.getPalette(this);
        float density = getResources().getDisplayMetrics().density;
        osdText = new TextView(this);
        osdText.setTextColor(p.textPrimary);
        osdText.setTextSize(17.5f);
        osdText.setBackground(UiTheme.createOsdCapsuleDrawable(p, density));
        int padH = Math.round(24 * density);
        int padV = Math.round(12 * density);
        osdText.setPadding(padH, padV, padH, padV);
        FrameLayout.LayoutParams olp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        olp.bottomMargin = Math.round(36 * density);
        root.addView(osdText, olp);

        setContentView(root);

        videoView.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
                }
                String resTag = (mp.getVideoWidth() > 0 && mp.getVideoHeight() > 0)
                        ? (" [" + mp.getVideoWidth() + "×" + mp.getVideoHeight() + " 硬解]") : "";
                mp.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                    @Override
                    public boolean onInfo(MediaPlayer player, int what, int extra) {
                        if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                            showOsd("网络流缓冲中...  " + formatStatus());
                        } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                            showOsd("恢复流畅播放  " + formatStatus());
                        }
                        return false;
                    }
                });
                mp.start();
                showOsd("正在播放: " + currentTitle + resTag + "  (确认:暂停  左右:快进退)");
            }
        });
        videoView.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                TvManagerService.updatePlayerState("STOPPED", 0, 0);
                showOsd("播放结束");
            }
        });
        videoView.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                showOsd("播放失败 (code=" + what + "," + extra + ")，请确认视频格式或链接有效");
                TvManagerService.updatePlayerState("STOPPED", 0, 0);
                return true;
            }
        });

        IntentFilter cmdFilter = new IntentFilter(TvManagerService.ACTION_PLAYER_CMD);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(cmdReceiver, cmdFilter, 0x4);
        } else {
            registerReceiver(cmdReceiver, cmdFilter);
        }
        receiverRegistered = true;
        handler.post(progressTick);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String url = intent.getStringExtra(TvManagerService.EXTRA_URL);
        String title = intent.getStringExtra(TvManagerService.EXTRA_TITLE);
        if (title != null && !title.isEmpty()) {
            currentTitle = title;
        }
        if (url != null && !url.isEmpty()) {
            showOsd("正在缓冲: " + currentTitle);
            java.util.Map<String, String> headers = new java.util.HashMap<>();
            headers.put("User-Agent", "Mozilla/5.0 (Linux; Android 9; CM311-1s) AppleWebKit/537.36");
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                videoView.setVideoURI(Uri.parse(url), headers);
            } else {
                videoView.setVideoURI(Uri.parse(url));
            }
            videoView.start();
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (videoView.isPlaying()) {
                videoView.pause();
                showOsd("已暂停  " + formatStatus());
            } else {
                videoView.start();
                showOsd("播放中  " + formatStatus());
            }
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int dur = videoView.getDuration();
            int next = dur > 0 ? Math.min(dur, videoView.getCurrentPosition() + 15000) : (videoView.getCurrentPosition() + 15000);
            videoView.seekTo(next);
            showOsd("快进 +15s  " + DlnaCastServer.formatMsToHms(next));
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            int prev = Math.max(0, videoView.getCurrentPosition() - 15000);
            videoView.seekTo(prev);
            showOsd("快退 -15s  " + DlnaCastServer.formatMsToHms(prev));
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        keyCode == KeyEvent.KEYCODE_DPAD_UP ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                        AudioManager.FLAG_SHOW_UI);
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private String formatStatus() {
        return DlnaCastServer.formatMsToHms(videoView.getCurrentPosition())
                + " / " + DlnaCastServer.formatMsToHms(videoView.getDuration());
    }

    private void showOsd(String text) {
        osdText.setText(text);
        osdText.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideOsdTask);
        handler.postDelayed(hideOsdTask, 4000);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(progressTick);
        handler.removeCallbacks(hideOsdTask);
        if (receiverRegistered) {
            try {
                unregisterReceiver(cmdReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
        TvManagerService.updatePlayerState("STOPPED", 0, 0);
        if (videoView != null) {
            videoView.stopPlayback();
        }
        super.onDestroy();
    }
}
