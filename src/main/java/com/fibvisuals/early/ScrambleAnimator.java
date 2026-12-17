package com.fibvisuals.early;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JDK state machine for the Stage 1 film-grain scramble/decrypt intro.
 * Settled glyphs render white; active scrambling glyphs render bright red.
 */
public final class ScrambleAnimator {
    private static final String SCRAMBLE_POOL = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789#$%&*!?";
    private static final List<String> DEFAULT_WORDS = List.of(
            "QUARANTINE",
            "DECRYPT",
            "PROTOCOL",
            "FUNGAL",
            "BLASPHEMY"
    );

    private final List<String> words;
    private final long scrambleMs;
    private final long holdMs;
    private final long gapMs;
    private final Random random = new Random();

    private long cycleStartNanos;
    private int lastTickSlot = -1;
    private char[] scrambleBuffer = new char[0];

    public record GlyphFrame(char ch, boolean red, float alpha) {}

    public ScrambleAnimator() {
        List<String> loaded = loadOverrideWords();
        this.words = loaded.isEmpty() ? DEFAULT_WORDS : loaded;
        this.scrambleMs = 760L;
        this.holdMs = 680L;
        this.gapMs = 200L;
        this.cycleStartNanos = System.nanoTime();
    }

    public List<GlyphFrame> sample(long nowNanos) {
        long elapsedMs = Math.max(0L, (nowNanos - cycleStartNanos) / 1_000_000L);
        long wordDuration = scrambleMs + holdMs + gapMs;
        long totalCycle = wordDuration * words.size();
        long cyclePos = elapsedMs % Math.max(1L, totalCycle);

        int wordIndex = (int) (cyclePos / wordDuration);
        long localMs = cyclePos % wordDuration;
        String target = words.get(wordIndex);

        if (localMs >= scrambleMs + holdMs) {
            return List.of();
        }

        int len = target.length();
        if (scrambleBuffer.length != len) {
            scrambleBuffer = new char[len];
            lastTickSlot = -1;
        }

        int tickSlot = (int) (elapsedMs / 48L);
        if (tickSlot != lastTickSlot) {
            lastTickSlot = tickSlot;
            for (int i = 0; i < len; i++) {
                scrambleBuffer[i] = SCRAMBLE_POOL.charAt(random.nextInt(SCRAMBLE_POOL.length()));
            }
        }

        List<GlyphFrame> frames = new ArrayList<>(len);
        if (localMs < scrambleMs) {
            float progress = localMs / (float) scrambleMs;
            int settledCount = (int) Math.floor(progress * len);
            // Mirror the video: show settled white chars + 1..3 red scrambling chars ahead
            int visibleCount = Math.min(len, settledCount + 2);
            if (localMs < 140L) {
                visibleCount = Math.min(len, Math.max(2, visibleCount));
            }
            for (int i = 0; i < visibleCount; i++) {
                char c = target.charAt(i);
                if (c == ' ') {
                    frames.add(new GlyphFrame(' ', false, 1.0f));
                } else if (i < settledCount) {
                    frames.add(new GlyphFrame(c, false, 1.0f));
                } else {
                    frames.add(new GlyphFrame(scrambleBuffer[i], true, 1.0f));
                }
            }
        } else {
            float holdPos = (localMs - scrambleMs) / (float) holdMs;
            float alpha = holdPos > 0.80f ? Math.max(0f, (1.0f - holdPos) / 0.20f) : 1.0f;
            for (int i = 0; i < len; i++) {
                frames.add(new GlyphFrame(target.charAt(i), false, alpha));
            }
        }
        return frames;
    }

    private static List<String> loadOverrideWords() {
        Path path = Path.of("config", "fibvisuals-early.json");
        if (!Files.isRegularFile(path)) {
            return List.of();
        }
        try {
            String raw = Files.readString(path, StandardCharsets.UTF_8);
            Matcher arrayMatcher = Pattern.compile("\"words\"\\s*:\\s*\\[(.*?)]", Pattern.DOTALL).matcher(raw);
            if (!arrayMatcher.find()) {
                return List.of();
            }
            Matcher strMatcher = Pattern.compile("\"([^\"]+)\"").matcher(arrayMatcher.group(1));
            List<String> out = new ArrayList<>();
            while (strMatcher.find()) {
                String w = strMatcher.group(1).trim().toUpperCase();
                if (!w.isEmpty()) {
                    out.add(w);
                }
            }
            return out;
        } catch (IOException ignored) {
            return List.of();
        }
    }
}
