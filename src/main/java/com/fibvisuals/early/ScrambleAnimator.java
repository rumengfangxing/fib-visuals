package com.fibvisuals.early;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JDK state machine for the Stage 1 film-grain scramble/decrypt intro.
 *
 * Behavior:
 * - Organizes curated lore phrases into 3 escalating thematic beats:
 *   1) Quarantine / Collapse  2) Prosthetics / Purge  3) Blasphemy / Ritual
 * - Each launch picks 2 sentences from distinct beats in escalating order.
 * - Each sentence decrypts left-to-right (settled = crisp white, leading = bright red),
 *   then holds cleanly in pure white so the full line is readable.
 * - The final line is locked to the modpack title and stays on screen permanently
 *   until Stage 2 takes over (never loops back into endless gibberish).
 */
public final class ScrambleAnimator {
    private static final String SCRAMBLE_POOL = "ABCDEFGHJKLMNPQRSTUVWXYZ0123456789";

    private static final List<String> DEFAULT_BEAT_1 = List.of(
            "NO SAFE SECTOR",
            "QUARANTINE FAILED",
            "ARCHIVE DECRYPTED"
    );
    private static final List<String> DEFAULT_BEAT_2 = List.of(
            "REPLACE THE WEAK",
            "EXECUTE ON SIGHT",
            "SPORE DETECTED",
            "GRAFT. ADAPT. SURVIVE."
    );
    private static final List<String> DEFAULT_BEAT_3 = List.of(
            "PRAY TO NOTHING",
            "BLASPHEMY PROTOCOL",
            "SACRIFICE REQUIRED"
    );
    private static final String DEFAULT_FINAL_TITLE = "FUNGAL INFECTION : BLASPHEMY";
    private static final int DEFAULT_DRAW_COUNT = 2;

    private final List<String> sequence;
    private final long scrambleMs = 950L;
    private final long holdMs = 1500L;
    private final long gapMs = 240L;
    private final Random random = new Random();

    private volatile long startNanos;
    private int lastTickSlot = -1;
    private char[] scrambleBuffer = new char[0];

    public record GlyphFrame(char ch, boolean red, float alpha) {}

    public ScrambleAnimator() {
        Config cfg = loadConfig();
        List<String> seq = new ArrayList<>();

        if (!cfg.flatPool.isEmpty()) {
            List<String> pool = new ArrayList<>(cfg.flatPool);
            Collections.shuffle(pool, random);
            int pick = Math.max(0, Math.min(cfg.drawCount, pool.size()));
            for (int i = 0; i < pick; i++) {
                seq.add(pool.get(i));
            }
        } else {
            List<List<String>> beats = new ArrayList<>(3);
            if (!cfg.beat1.isEmpty()) beats.add(cfg.beat1);
            if (!cfg.beat2.isEmpty()) beats.add(cfg.beat2);
            if (!cfg.beat3.isEmpty()) beats.add(cfg.beat3);

            int pick = Math.max(0, Math.min(cfg.drawCount, beats.size()));
            List<Integer> beatIndices = new ArrayList<>();
            for (int i = 0; i < beats.size(); i++) {
                beatIndices.add(i);
            }
            Collections.shuffle(beatIndices, random);
            List<Integer> chosen = new ArrayList<>(beatIndices.subList(0, pick));
            // Keep ascending dramatic order (e.g. Beat 1 -> 2, 1 -> 3, or 2 -> 3)
            Collections.sort(chosen);

            for (int bi : chosen) {
                List<String> beat = beats.get(bi);
                seq.add(beat.get(random.nextInt(beat.size())));
            }
        }

        seq.add(cfg.finalTitle.isBlank() ? DEFAULT_FINAL_TITLE : cfg.finalTitle);
        this.sequence = seq;
        this.startNanos = System.nanoTime();
    }

    public void reset() {
        this.startNanos = System.nanoTime();
        this.lastTickSlot = -1;
    }

    public List<GlyphFrame> sample(long nowNanos) {
        long elapsedMs = Math.max(0L, (nowNanos - startNanos) / 1_000_000L);
        long slotDuration = scrambleMs + holdMs + gapMs;
        int lastIndex = sequence.size() - 1;

        int idx = (int) (elapsedMs / slotDuration);
        boolean isFinal = idx >= lastIndex;
        if (isFinal) {
            idx = lastIndex;
        }
        long localMs = isFinal ? (elapsedMs - lastIndex * slotDuration) : (elapsedMs % slotDuration);
        String target = sequence.get(idx);

        // Brief dark film breath between non-final phrases
        if (!isFinal && localMs >= scrambleMs + holdMs) {
            return List.of();
        }

        int len = target.length();
        if (scrambleBuffer.length != len) {
            scrambleBuffer = new char[len];
            lastTickSlot = -1;
        }

        int tickSlot = (int) (elapsedMs / 46L);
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
            int visibleCount = Math.min(len, settledCount + 2);
            for (int i = 0; i < visibleCount; i++) {
                char c = target.charAt(i);
                if (c == ' ' || c == ':' || c == '-' || c == '.') {
                    frames.add(new GlyphFrame(c, false, 1.0f));
                } else if (i < settledCount) {
                    frames.add(new GlyphFrame(c, false, 1.0f));
                } else {
                    frames.add(new GlyphFrame(scrambleBuffer[i], true, 1.0f));
                }
            }
        } else {
            float alpha = 1.0f;
            if (!isFinal) {
                float holdPos = (localMs - scrambleMs) / (float) holdMs;
                alpha = holdPos > 0.84f ? Math.max(0f, (1.0f - holdPos) / 0.16f) : 1.0f;
            }
            for (int i = 0; i < len; i++) {
                frames.add(new GlyphFrame(target.charAt(i), false, alpha));
            }
        }
        return frames;
    }

    private record Config(
            List<String> beat1,
            List<String> beat2,
            List<String> beat3,
            List<String> flatPool,
            int drawCount,
            String finalTitle
    ) {}

    private static Config loadConfig() {
        Path path = Path.of("config", "fibvisuals-early.json");
        if (!Files.isRegularFile(path)) {
            return new Config(DEFAULT_BEAT_1, DEFAULT_BEAT_2, DEFAULT_BEAT_3, List.of(), DEFAULT_DRAW_COUNT, DEFAULT_FINAL_TITLE);
        }
        try {
            String raw = Files.readString(path, StandardCharsets.UTF_8);
            List<String> flat = parseStringArray(raw, "pool");
            if (flat.isEmpty()) {
                flat = parseStringArray(raw, "words");
            }
            List<String> b1 = parseStringArray(raw, "beat1");
            List<String> b2 = parseStringArray(raw, "beat2");
            List<String> b3 = parseStringArray(raw, "beat3");
            if (b1.isEmpty()) b1 = DEFAULT_BEAT_1;
            if (b2.isEmpty()) b2 = DEFAULT_BEAT_2;
            if (b3.isEmpty()) b3 = DEFAULT_BEAT_3;

            int drawCount = DEFAULT_DRAW_COUNT;
            Matcher drawM = Pattern.compile("\"draw_count\"\\s*:\\s*(\\d+)").matcher(raw);
            if (drawM.find()) {
                drawCount = Integer.parseInt(drawM.group(1));
            }
            String finalTitle = DEFAULT_FINAL_TITLE;
            Matcher finalM = Pattern.compile("\"final_title\"\\s*:\\s*\"([^\"]+)\"").matcher(raw);
            if (finalM.find()) {
                finalTitle = finalM.group(1).trim().toUpperCase();
            }
            return new Config(b1, b2, b3, flat, drawCount, finalTitle);
        } catch (IOException | NumberFormatException ignored) {
            return new Config(DEFAULT_BEAT_1, DEFAULT_BEAT_2, DEFAULT_BEAT_3, List.of(), DEFAULT_DRAW_COUNT, DEFAULT_FINAL_TITLE);
        }
    }

    private static List<String> parseStringArray(String raw, String key) {
        Matcher arrM = Pattern.compile("\"" + key + "\"\\s*:\\s*\\[(.*?)]", Pattern.DOTALL).matcher(raw);
        if (!arrM.find()) {
            return List.of();
        }
        Matcher strM = Pattern.compile("\"([^\"]+)\"").matcher(arrM.group(1));
        List<String> out = new ArrayList<>();
        while (strM.find()) {
            String s = strM.group(1).trim().toUpperCase();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }
}
