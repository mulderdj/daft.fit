package fit.daft.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Native Android Text-to-Speech bridge for DAFT.fit's voice coach.
 * Runs offline using the device's installed TTS engine and ducks background
 * music/podcasts via transient audio focus while speaking.
 */
@CapacitorPlugin(name = "NativeTts")
public class TtsPlugin extends Plugin implements TextToSpeech.OnInitListener {

    private TextToSpeech tts;
    private volatile boolean ready = false;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;

    @Override
    public void load() {
        super.load();
        Context ctx = getContext();
        audioManager = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        initEngine();
    }

    private synchronized void initEngine() {
        if (tts != null) return;
        ready = false;
        tts = new TextToSpeech(getContext().getApplicationContext(), this);
    }

    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS || tts == null) {
            ready = false;
            return;
        }
        ready = true;
        tts.setAudioAttributes(
            new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        );
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
                requestDuckFocus();
            }

            @Override
            public void onDone(String utteranceId) {
                abandonDuckFocus();
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onError(String utteranceId) {
                abandonDuckFocus();
            }

            @Override
            public void onError(String utteranceId, int errorCode) {
                abandonDuckFocus();
            }

            @Override
            public void onStop(String utteranceId, boolean interrupted) {
                if (!interrupted) abandonDuckFocus();
            }
        });
        notifyListeners("voicesChanged", new JSObject());
    }

    @PluginMethod
    public void isAvailable(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("available", ready && tts != null);
        call.resolve(ret);
    }

    @PluginMethod
    public void getVoices(PluginCall call) {
        JSArray out = new JSArray();
        if (ready && tts != null) {
            try {
                Set<Voice> raw = tts.getVoices();
                if (raw != null) {
                    Voice def = tts.getDefaultVoice();
                    String defName = def != null ? def.getName() : "";
                    List<Voice> list = new ArrayList<>();
                    for (Voice v : raw) {
                        if (v == null || v.getLocale() == null) continue;
                        if (v.isNetworkConnectionRequired()) continue;
                        list.add(v);
                    }
                    list.sort(Comparator
                        .comparing((Voice v) -> !isEnglish(v.getLocale()))
                        .thenComparing(v -> v.getLocale().toLanguageTag())
                        .thenComparing(Voice::getName));
                    for (Voice v : list) {
                        JSObject o = new JSObject();
                        o.put("id", v.getName());
                        o.put("name", formatVoiceLabel(v));
                        o.put("lang", v.getLocale().toLanguageTag());
                        o.put("isDefault", v.getName().equals(defName));
                        out.put(o);
                    }
                }
            } catch (Exception ignored) {
                // Some OEM engines throw on getVoices() before data is downloaded.
            }
        }
        JSObject ret = new JSObject();
        ret.put("voices", out);
        call.resolve(ret);
    }

    @PluginMethod
    public void speak(PluginCall call) {
        String text = call.getString("text", "");
        if (text == null || text.trim().isEmpty() || !ready || tts == null) {
            JSObject ret = new JSObject();
            ret.put("spoken", false);
            call.resolve(ret);
            return;
        }

        String priority = call.getString("priority", "normal");
        if ("low".equals(priority) && tts.isSpeaking()) {
            JSObject ret = new JSObject();
            ret.put("spoken", false);
            call.resolve(ret);
            return;
        }

        String voiceId = call.getString("voice", "");
        // the rider's language (BCP 47, e.g. "fr-FR"): the voice when none is chosen
        String lang = call.getString("lang", "en-GB");
        Float rawVol = call.getFloat("volume", 1.0f);
        float volume = Math.max(0f, Math.min(1f, rawVol != null ? rawVol : 1.0f));

        applyVoice(voiceId, lang);

        int queueMode = "high".equals(priority)
            ? TextToSpeech.QUEUE_FLUSH
            : TextToSpeech.QUEUE_ADD;

        Bundle params = new Bundle();
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume);
        String utteranceId = UUID.randomUUID().toString();
        int res = tts.speak(text, queueMode, params, utteranceId);

        JSObject ret = new JSObject();
        ret.put("spoken", res == TextToSpeech.SUCCESS);
        call.resolve(ret);
    }

    @PluginMethod
    public void stop(PluginCall call) {
        if (tts != null) {
            try {
                tts.stop();
            } catch (Exception ignored) {
            }
        }
        abandonDuckFocus();
        call.resolve();
    }

    @Override
    protected void handleOnDestroy() {
        abandonDuckFocus();
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Exception ignored) {
            }
            tts = null;
            ready = false;
        }
        super.handleOnDestroy();
    }

    private void applyVoice(String voiceId, String lang) {
        if (tts == null) return;
        Locale want = Locale.forLanguageTag(lang == null || lang.isEmpty() ? "en-GB" : lang);
        if (voiceId != null && !voiceId.isEmpty()) {
            try {
                Set<Voice> voices = tts.getVoices();
                if (voices != null) {
                    for (Voice v : voices) {
                        if (voiceId.equals(v.getName())) {
                            tts.setVoice(v);
                            return;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        try {
            Voice def = tts.getDefaultVoice();
            if (def != null && sameLanguage(def.getLocale(), want)) {
                tts.setVoice(def);
                return;
            }
            // no default in that language: an installed voice of it, the exact region first
            Set<Voice> voices = tts.getVoices();
            Voice pick = null;
            if (voices != null) {
                for (Voice v : voices) {
                    if (v == null || v.isNetworkConnectionRequired() || !sameLanguage(v.getLocale(), want)) continue;
                    if (pick == null || (v.getLocale().equals(want) && !pick.getLocale().equals(want))) pick = v;
                }
            }
            if (pick != null) {
                tts.setVoice(pick);
                return;
            }
        } catch (Exception ignored) {
        }
        tts.setLanguage(want);
    }

    private static boolean sameLanguage(Locale a, Locale b) {
        return a != null && b != null && a.getLanguage().equalsIgnoreCase(b.getLanguage());
    }

    private static boolean isEnglish(Locale locale) {
        return locale != null && "en".equalsIgnoreCase(locale.getLanguage());
    }

    private static String formatVoiceLabel(Voice v) {
        Locale loc = v.getLocale();
        String display = loc != null ? loc.getDisplayName(Locale.ENGLISH) : "";
        String name = v.getName();
        if (display != null && !display.isEmpty() && name.contains("-")) {
            String suffix = name.substring(name.lastIndexOf('-') + 1);
            return display + " · " + suffix;
        }
        return name;
    }

    private void requestDuckFocus() {
        if (audioManager == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest == null) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .build();
            }
            audioManager.requestAudioFocus(focusRequest);
        } else {
            @SuppressWarnings("deprecation")
            int ignored = audioManager.requestAudioFocus(
                null,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            );
        }
    }

    private void abandonDuckFocus() {
        if (audioManager == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            }
        } else {
            @SuppressWarnings("deprecation")
            int ignored = audioManager.abandonAudioFocus(null);
        }
    }
}
