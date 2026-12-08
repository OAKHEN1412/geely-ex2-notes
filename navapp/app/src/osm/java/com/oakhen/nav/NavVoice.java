package com.oakhen.nav;

import android.content.Context;
import android.speech.tts.TextToSpeech;

import java.util.Locale;

/** TextToSpeech wrapper: Thai voice, English fallback if Thai data is missing. */
public final class NavVoice {
    public interface Listener {
        void onThaiMissing(boolean englishAvailable);
    }

    private TextToSpeech tts;
    private boolean ready;
    private boolean thai;
    private boolean muted;
    private final Listener listener;

    public NavVoice(Context ctx, Listener listener) {
        this.listener = listener;
        tts = new TextToSpeech(ctx.getApplicationContext(), status -> {
            if (status != TextToSpeech.SUCCESS) { ready = false; listener.onThaiMissing(false); return; }
            int r = tts.setLanguage(new Locale("th", "TH"));
            thai = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED;
            if (!thai) {
                int e = tts.setLanguage(Locale.ENGLISH);
                ready = e != TextToSpeech.LANG_MISSING_DATA && e != TextToSpeech.LANG_NOT_SUPPORTED;
                listener.onThaiMissing(ready);
            } else {
                ready = true;
            }
        });
    }

    public void setMuted(boolean m) {
        muted = m;
        if (m && tts != null) tts.stop();
    }

    public boolean isThai() { return thai; }

    /** Speaks the cue in Thai, or English when no Thai voice exists. */
    public void speak(ThaiText.Cue c) {
        if (muted || !ready) return;
        String text = thai ? ThaiText.speak(c) : ThaiText.speakEnglish(c);
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nav");
    }

    public void speakThai(String thaiText, String english) {
        if (muted || !ready) return;
        tts.speak(thai ? thaiText : english, TextToSpeech.QUEUE_FLUSH, null, "nav");
    }

    public void shutdown() {
        if (tts != null) { tts.stop(); tts.shutdown(); tts = null; }
    }
}
