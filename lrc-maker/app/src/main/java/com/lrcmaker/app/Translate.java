package com.lrcmaker.app;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Japanese to English with Google's on-device translator. After a one-time 50 MB download it needs no connection. */
public class Translate {
    public static List<String> english(List<String> lines, Decoder.Stop stop, Maker.Stage st) throws IOException {
        Translator t = Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.JAPANESE).setTargetLanguage(TranslateLanguage.ENGLISH).build());
        try {
            st.onStage("Getting the translator ready (50 MB, once)", -1);
            get(t.downloadModelIfNeeded(), stop, 600);
            List<String> out = new ArrayList<>();
            Map<String, String> seen = new HashMap<>();       // choruses come back
            for (int i = 0; i < lines.size(); i++) {
                String s = lines.get(i), e = seen.get(s);
                if (e == null) {
                    e = get(t.translate(s), stop, 60);
                    e = e == null ? "" : e.replaceAll("\\s+", " ").trim();
                    seen.put(s, e);
                }
                out.add(e);
                st.onStage("Translating", (i + 1) * 100 / lines.size());
            }
            return out;
        } finally { t.close(); }
    }

    private static <T> T get(Task<T> task, Decoder.Stop stop, int seconds) throws IOException {
        for (int i = 0; i < seconds * 2; i++) {
            if (stop.stopped()) throw new IOException("stopped");
            try { return Tasks.await(task, 500, TimeUnit.MILLISECONDS); }
            catch (TimeoutException e) { /* look at the stop button, then wait on */ }
            catch (ExecutionException e) { throw new IOException(e.getCause() == null ? "it failed" : e.getCause().getMessage()); }
            catch (InterruptedException e) { throw new IOException("stopped"); }
        }
        throw new IOException("no answer, check the connection");
    }
}
