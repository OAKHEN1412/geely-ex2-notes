package PKG;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.Gravity;
import android.widget.TextView;

/** Lifecycle + "player" probe. MODE (set at build time): "stop" = pauses playback in onStop (modern), "pause" = pauses in onPause (naive). */
public class ProbeActivity extends Activity {
    static final String TAG = "PROBE";
    static final String NAME = "NAME_X";
    static final String MODE = "MODE_X";
    /** "yes" = emulates a slow app (YouTube on the car): onRestart/onStart/onResume each block the main thread 700 ms after the activity was stopped */
    static final String SLOW = "SLOW_X";
    boolean restarted;
    void slow(String where) { if (SLOW.equals("yes") && restarted) { l("slow " + where); try { Thread.sleep(700); } catch (InterruptedException e) {} } }
    TextView tv; Handler h = new Handler(); int ticks; boolean playing; AudioTrack at; Thread th; volatile boolean run;
    AudioManager am; AudioManager.OnAudioFocusChangeListener fl = new AudioManager.OnAudioFocusChangeListener() {
        public void onAudioFocusChange(int c) { Log.i(TAG, NAME + " audiofocus=" + c); if (c < 0) stopPlay("focus-loss"); }
    };
    void l(String s) { Log.i(TAG, NAME + " " + s + " pid=" + android.os.Process.myPid()); }
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b); l("onCreate");
        tv = new TextView(this); tv.setTextSize(40); tv.setGravity(Gravity.CENTER); tv.setTextColor(Color.WHITE);
        tv.setBackgroundColor(NAME.equals("A") ? 0xFFB71C1C : NAME.equals("B") ? 0xFF0D47A1 : NAME.equals("D") ? 0xFFF9A825 : 0xFF1B5E20);
        setContentView(tv);
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        h.post(new Runnable() { public void run() { ticks++; tv.setText(NAME + "  mode=" + MODE + "\ntick " + ticks + "\n" + (playing ? "PLAYING" : "stopped") + "\n" + getResources().getDisplayMetrics().widthPixels + "x" + getResources().getDisplayMetrics().heightPixels); h.postDelayed(this, 500); } });
    }
    void startPlay() {
        if (playing) return;
        if (am.requestAudioFocus(fl, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) l("focus not granted");
        final int sr = 22050; int n = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        at = new AudioTrack(AudioManager.STREAM_MUSIC, sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, n, AudioTrack.MODE_STREAM);
        at.play(); run = true; playing = true;
        final double f = NAME.equals("A") ? 440 : NAME.equals("B") ? 660 : NAME.equals("D") ? 770 : 550;
        th = new Thread(new Runnable() { public void run() { short[] buf = new short[1024]; double ph = 0; while (run) { for (int i = 0; i < buf.length; i++) { buf[i] = (short) (Math.sin(ph) * 2000); ph += 2 * Math.PI * f / sr; } at.write(buf, 0, buf.length); } } });
        th.start(); l("PLAY started");
    }
    void stopPlay(String why) {
        if (!playing) return;
        run = false; playing = false; try { at.stop(); at.release(); } catch (Throwable t) {} l("PLAY stopped (" + why + ")");
    }
    @Override protected void onRestart() { super.onRestart(); restarted = true; l("onRestart"); slow("onRestart"); }
    @Override protected void onStart() { super.onStart(); l("onStart"); slow("onStart"); if (MODE.equals("stop")) startPlay(); }
    @Override protected void onResume() { super.onResume(); l("onResume"); slow("onResume"); if (MODE.equals("pause")) startPlay(); }
    @Override protected void onPause() { l("onPause"); if (MODE.equals("pause")) stopPlay("onPause"); super.onPause(); }
    @Override protected void onStop() { l("onStop"); if (MODE.equals("stop")) stopPlay("onStop"); super.onStop(); }
    @Override protected void onDestroy() { l("onDestroy changing=" + isChangingConfigurations()); stopPlay("destroy"); h.removeCallbacksAndMessages(null); super.onDestroy(); }
    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); l("onConfigurationChanged"); }
    @Override public void onMultiWindowModeChanged(boolean m, Configuration c) { super.onMultiWindowModeChanged(m, c); l("multiWindow=" + m); }
}
