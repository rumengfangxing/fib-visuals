package com.fibvisuals.early;

import net.minecraftforge.fml.loading.FMLConfig;
import net.minecraftforge.fml.loading.ImmediateWindowProvider;
import net.minecraftforge.fml.loading.progress.StartupNotificationManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFWVidMode;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Constructor;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL32C.*;

/**
 * Forge 1.20.1 ImmediateWindowProvider for Stage 1 startup experience.
 * Zero net.minecraft.* dependencies — safe to load before @Mod initialization.
 * Enable in config/fml.toml by setting: earlyWindowProvider = "fibvisuals"
 */
public class FibEarlyWindowProvider implements ImmediateWindowProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger("fibvisuals/early");
    private static final int[][] GL_VERSIONS = {{4, 6}, {4, 5}, {4, 4}, {4, 3}, {4, 2}, {4, 1}, {4, 0}, {3, 3}, {3, 2}};

    private final ScrambleAnimator animator = new ScrambleAnimator();
    private final AtomicBoolean handoffDone = new AtomicBoolean(false);
    private final long startNanos = System.nanoTime();

    private long window;
    private int fbWidth = 854;
    private int fbHeight = 480;
    private String glVersion = "3.2";

    private int bgProgram;
    private int uiProgram;
    private int quadVao;
    private int quadVbo;
    private int bgUniformTime;
    private int bgUniformRes;
    private int uiUniformScreen;
    private int uiUniformUseTex;
    private EarlyTextAtlas atlasLarge;
    private EarlyTextAtlas atlasSmall;
    private float smoothProgress = 0.04f;

    private ModuleLayer gameLayer;

    @Override
    public String name() {
        return "fibvisuals";
    }

    @Override
    public Runnable initialize(String[] arguments) {
        if (!glfwInit()) {
            throw new IllegalStateException("Unable to initialize GLFW for fibvisuals early window");
        }

        int reqW = FMLConfig.getIntConfigValue(FMLConfig.ConfigValue.EARLY_WINDOW_WIDTH);
        int reqH = FMLConfig.getIntConfigValue(FMLConfig.ConfigValue.EARLY_WINDOW_HEIGHT);
        if (reqW <= 0) reqW = 854;
        if (reqH <= 0) reqH = 480;

        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_RESIZABLE, GLFW_TRUE);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);

        long created = 0L;
        for (int[] ver : GL_VERSIONS) {
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, ver[0]);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, ver[1]);
            created = glfwCreateWindow(reqW, reqH, "Fungal Infection : Blasphemy", 0L, 0L);
            if (created != 0L) {
                glVersion = ver[0] + "." + ver[1];
                break;
            }
        }
        if (created == 0L) {
            throw new IllegalStateException("Unable to create OpenGL context for fibvisuals early window");
        }
        this.window = created;

        GLFWVidMode vid = glfwGetVideoMode(glfwGetPrimaryMonitor());
        if (vid != null) {
            glfwSetWindowPos(window, (vid.width() - reqW) / 2, (vid.height() - reqH) / 2);
        }

        glfwMakeContextCurrent(window);
        glfwSwapInterval(1);
        GL.createCapabilities();

        updateFramebufferDimensions();
        glfwSetFramebufferSizeCallback(window, (win, w, h) -> {
            this.fbWidth = Math.max(1, w);
            this.fbHeight = Math.max(1, h);
        });

        initGlResources();
        glfwShowWindow(window);
        renderFrame();

        LOGGER.info("Initialized fibvisuals early window (OpenGL {})", glVersion);
        return this::periodicTick;
    }

    @Override
    public void periodicTick() {
        if (handoffDone.get() || window == 0L) {
            return;
        }
        glfwPollEvents();
        updateFramebufferDimensions();
        renderFrame();
    }

    @Override
    public void updateFramebufferSize(IntConsumer width, IntConsumer height) {
        updateFramebufferDimensions();
        width.accept(fbWidth);
        height.accept(fbHeight);
    }

    @Override
    public long setupMinecraftWindow(IntSupplier width, IntSupplier height, Supplier<String> title, LongSupplier monitor) {
        handoffDone.set(true);
        disposeGlResources();

        glfwMakeContextCurrent(window);
        int targetW = width.getAsInt();
        int targetH = height.getAsInt();
        if (targetW > 0 && targetH > 0) {
            glfwSetWindowSize(window, targetW, targetH);
        }
        String winTitle = title.get();
        if (winTitle != null && !winTitle.isEmpty()) {
            glfwSetWindowTitle(window, winTitle);
        }
        return window;
    }

    @Override
    public boolean positionWindow(Optional<Object> monitor, IntConsumer widthSetter, IntConsumer heightSetter, IntConsumer xSetter, IntConsumer ySetter) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            IntBuffer x = stack.mallocInt(1);
            IntBuffer y = stack.mallocInt(1);
            glfwGetWindowSize(window, w, h);
            glfwGetWindowPos(window, x, y);
            widthSetter.accept(w.get(0));
            heightSetter.accept(h.get(0));
            xSetter.accept(x.get(0));
            ySetter.accept(y.get(0));
            return true;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> Supplier<T> loadingOverlay(Supplier<?> mc, Supplier<?> ri, Consumer<Optional<Throwable>> ex, boolean fade) {
        return () -> {
            try {
                ClassLoader loader = gameLayer != null ? gameLayer.findLoader("fibvisuals") : getClass().getClassLoader();
                Class<?> overlayClass = Class.forName("com.fibvisuals.loading.FibLoadingOverlay", true, loader);
                Constructor<?> ctor = overlayClass.getConstructor(
                        Class.forName("net.minecraft.client.Minecraft", false, loader),
                        Class.forName("net.minecraft.server.packs.resources.ReloadInstance", false, loader),
                        Consumer.class,
                        boolean.class
                );
                return (T) ctor.newInstance(mc.get(), ri.get(), ex, fade);
            } catch (Throwable t) {
                LOGGER.warn("Falling back to vanilla LoadingOverlay because FibLoadingOverlay could not be created: {}", t.toString());
                try {
                    ClassLoader loader = gameLayer != null ? gameLayer.findLoader("minecraft") : getClass().getClassLoader();
                    Class<?> vanilla = Class.forName("net.minecraft.client.gui.screens.LoadingOverlay", true, loader);
                    Constructor<?> ctor = vanilla.getConstructor(
                            Class.forName("net.minecraft.client.Minecraft", false, loader),
                            Class.forName("net.minecraft.server.packs.resources.ReloadInstance", false, loader),
                            Consumer.class,
                            boolean.class
                    );
                    return (T) ctor.newInstance(mc.get(), ri.get(), ex, fade);
                } catch (Throwable inner) {
                    throw new IllegalStateException("Failed to create any LoadingOverlay", inner);
                }
            }
        };
    }

    @Override
    public void updateModuleReads(ModuleLayer layer) {
        this.gameLayer = layer;
    }

    @Override
    public String getGLVersion() {
        return glVersion;
    }

    private void updateFramebufferDimensions() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            glfwGetFramebufferSize(window, w, h);
            fbWidth = Math.max(1, w.get(0));
            fbHeight = Math.max(1, h.get(0));
        }
    }

    private void initGlResources() {
        String bgVert = """
                #version 150 core
                in vec2 aPos;
                out vec2 vUv;
                void main() {
                    vUv = aPos * 0.5 + 0.5;
                    gl_Position = vec4(aPos, 0.0, 1.0);
                }
                """;
        String bgFrag = """
                #version 150 core
                in vec2 vUv;
                out vec4 fragColor;
                uniform float uTime;
                uniform vec2 uRes;

                float hash(vec2 p) {
                    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
                }

                void main() {
                    vec2 uv = vUv;
                    vec3 base = vec3(0.048, 0.036, 0.044);

                    // Subtle vignette
                    vec2 d = uv - 0.5;
                    float vig = 1.0 - dot(d, d) * 0.95;
                    base *= clamp(vig, 0.45, 1.0);

                    // Film grain animated at ~24fps
                    float tFrame = floor(uTime * 24.0);
                    float grain = hash(gl_FragCoord.xy + vec2(tFrame * 17.3, tFrame * 9.1));
                    base += (grain - 0.5) * 0.038;

                    // Occasional bright film dust speck
                    vec2 cell = floor(uv * vec2(48.0, 27.0) + vec2(tFrame * 0.37, 0.0));
                    float speckChance = hash(cell + tFrame * 1.13);
                    if (speckChance > 0.9965) {
                        vec2 local = fract(uv * vec2(48.0, 27.0)) - 0.5;
                        float dist = length(local);
                        float dust = smoothstep(0.16, 0.02, dist);
                        base += vec3(0.55, 0.50, 0.48) * dust;
                    }

                    // Faint vertical film scratch
                    float scratchX = hash(vec2(tFrame * 0.25, 3.7));
                    if (scratchX > 0.72) {
                        float lineDist = abs(uv.x - fract(scratchX * 13.7));
                        float scratch = smoothstep(0.0022, 0.0, lineDist) * 0.14;
                        base += vec3(scratch);
                    }

                    // Subtle warm crimson bloom breathing in background
                    float pulse = 0.018 * (0.5 + 0.5 * sin(uTime * 1.2));
                    base += vec3(pulse, 0.0, 0.003) * exp(-dot(d, d) * 5.0);

                    fragColor = vec4(base, 1.0);
                }
                """;

        String uiVert = """
                #version 150 core
                in vec2 aPos;
                in vec2 aUv;
                in vec4 aColor;
                out vec2 vUv;
                out vec4 vColor;
                uniform vec2 uScreen;
                void main() {
                    vec2 ndc = (aPos / uScreen) * 2.0 - 1.0;
                    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
                    vUv = aUv;
                    vColor = aColor;
                }
                """;
        String uiFrag = """
                #version 150 core
                in vec2 vUv;
                in vec4 vColor;
                out vec4 fragColor;
                uniform sampler2D uTex;
                uniform int uUseTex;
                void main() {
                    if (uUseTex == 1) {
                        float a = texture(uTex, vUv).a;
                        fragColor = vec4(vColor.rgb, vColor.a * a);
                    } else {
                        fragColor = vColor;
                    }
                }
                """;

        bgProgram = linkProgram(bgVert, bgFrag, new String[]{"aPos"});
        bgUniformTime = glGetUniformLocation(bgProgram, "uTime");
        bgUniformRes = glGetUniformLocation(bgProgram, "uRes");

        uiProgram = linkProgram(uiVert, uiFrag, new String[]{"aPos", "aUv", "aColor"});
        uiUniformScreen = glGetUniformLocation(uiProgram, "uScreen");
        uiUniformUseTex = glGetUniformLocation(uiProgram, "uUseTex");

        quadVao = glGenVertexArrays();
        quadVbo = glGenBuffers();

        atlasLarge = new EarlyTextAtlas(92);
        atlasSmall = new EarlyTextAtlas(18);
    }

    private void renderFrame() {
        long now = System.nanoTime();
        float timeSec = (now - startNanos) / 1_000_000_000.0f;

        glViewport(0, 0, fbWidth, fbHeight);
        glClearColor(0.048f, 0.036f, 0.044f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);

        // 1. Film-grain animated background
        glDisable(GL_BLEND);
        glUseProgram(bgProgram);
        glUniform1f(bgUniformTime, timeSec);
        glUniform2f(bgUniformRes, fbWidth, fbHeight);

        FloatBuffer fullQuad = BufferUtils.createFloatBuffer(12);
        fullQuad.put(new float[]{-1f, -1f, 1f, -1f, 1f, 1f, -1f, -1f, 1f, 1f, -1f, 1f}).flip();
        glBindVertexArray(quadVao);
        glBindBuffer(GL_ARRAY_BUFFER, quadVbo);
        glBufferData(GL_ARRAY_BUFFER, fullQuad, GL_STREAM_DRAW);
        glEnableVertexAttribArray(0);
        glDisableVertexAttribArray(1);
        glDisableVertexAttribArray(2);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0L);
        glDrawArrays(GL_TRIANGLES, 0, 6);

        // 2. Scramble/Decrypt center typography + hairline progress bar
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glUseProgram(uiProgram);
        glUniform2f(uiUniformScreen, fbWidth, fbHeight);

        float scale = Math.max(0.55f, Math.min(1.45f, fbWidth / 1280.0f));
        List<ScrambleAnimator.GlyphFrame> frames = animator.sample(now);
        if (!frames.isEmpty()) {
            float totalW = 0f;
            float tracking = 2.0f * scale;
            for (ScrambleAnimator.GlyphFrame gf : frames) {
                EarlyTextAtlas.Glyph g = atlasLarge.glyph(gf.ch());
                totalW += (g.advance() * scale) + tracking;
            }
            float startX = (fbWidth - totalW) * 0.5f;
            float startY = (fbHeight - atlasLarge.lineHeight() * scale) * 0.48f;

            glUniform1i(uiUniformUseTex, 1);
            glBindTexture(GL_TEXTURE_2D, atlasLarge.textureId());
            float cursorX = startX;
            FloatBuffer verts = BufferUtils.createFloatBuffer(frames.size() * 6 * 8);
            for (ScrambleAnimator.GlyphFrame gf : frames) {
                EarlyTextAtlas.Glyph g = atlasLarge.glyph(gf.ch());
                float r = gf.red() ? 1.0f : 0.96f;
                float gr = gf.red() ? 0.12f : 0.95f;
                float b = gf.red() ? 0.12f : 0.95f;
                appendQuad(verts, cursorX, startY, g.width() * scale, g.height() * scale,
                        g.u0(), g.v0(), g.u1(), g.v1(), r, gr, b, gf.alpha());
                cursorX += g.advance() * scale + tracking;
            }
            verts.flip();
            drawUiBatch(verts, frames.size() * 6);
        }

        // Subtitle from StartupNotificationManager
        String statusText = readSafeStartupMessage();
        if (!statusText.isEmpty()) {
            String trimmed = statusText.length() > 64 ? statusText.substring(0, 64) + "..." : statusText;
            float subW = 0f;
            for (int i = 0; i < trimmed.length(); i++) {
                subW += atlasSmall.glyph(trimmed.charAt(i)).advance();
            }
            float sx = (fbWidth - subW) * 0.5f;
            float sy = fbHeight - 48f;
            glUniform1i(uiUniformUseTex, 1);
            glBindTexture(GL_TEXTURE_2D, atlasSmall.textureId());
            FloatBuffer subVerts = BufferUtils.createFloatBuffer(trimmed.length() * 6 * 8);
            float cx = sx;
            for (int i = 0; i < trimmed.length(); i++) {
                EarlyTextAtlas.Glyph g = atlasSmall.glyph(trimmed.charAt(i));
                appendQuad(subVerts, cx, sy, g.width(), g.height(),
                        g.u0(), g.v0(), g.u1(), g.v1(), 0.72f, 0.70f, 0.72f, 0.78f);
                cx += g.advance();
            }
            subVerts.flip();
            drawUiBatch(subVerts, trimmed.length() * 6);
        }

        // Bottom hairline crimson progress bar
        smoothProgress = Math.min(0.96f, smoothProgress + 0.0022f);
        float barH = 2.5f;
        float barY = fbHeight - barH - 18f;
        float barMargin = fbWidth * 0.14f;
        float barW = fbWidth - barMargin * 2f;
        glUniform1i(uiUniformUseTex, 0);
        FloatBuffer barVerts = BufferUtils.createFloatBuffer(12 * 8);
        appendQuad(barVerts, barMargin, barY, barW, barH, 0, 0, 0, 0, 0.35f, 0.12f, 0.14f, 0.55f);
        appendQuad(barVerts, barMargin, barY, barW * smoothProgress, barH, 0, 0, 0, 0, 1.0f, 0.12f, 0.12f, 0.95f);
        barVerts.flip();
        drawUiBatch(barVerts, 12);

        glfwSwapBuffers(window);
    }

    private String readSafeStartupMessage() {
        try {
            List<StartupNotificationManager.AgeMessage> messages = StartupNotificationManager.getMessages();
            if (messages != null && !messages.isEmpty()) {
                StartupNotificationManager.AgeMessage latest = messages.get(messages.size() - 1);
                if (latest != null && latest.message() != null) {
                    String text = latest.message().getText();
                    if (text != null && !text.isBlank()) {
                        return text.trim().toUpperCase();
                    }
                }
            }
            return "INITIALIZING MOD LOADER";
        } catch (Throwable ignored) {
            return "INITIALIZING MOD LOADER";
        }
    }

    private void drawUiBatch(FloatBuffer verts, int vertexCount) {
        glBindVertexArray(quadVao);
        glBindBuffer(GL_ARRAY_BUFFER, quadVbo);
        glBufferData(GL_ARRAY_BUFFER, verts, GL_STREAM_DRAW);
        int stride = 8 * Float.BYTES;
        glEnableVertexAttribArray(0);
        glEnableVertexAttribArray(1);
        glEnableVertexAttribArray(2);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, stride, 0L);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, stride, 2L * Float.BYTES);
        glVertexAttribPointer(2, 4, GL_FLOAT, false, stride, 4L * Float.BYTES);
        glDrawArrays(GL_TRIANGLES, 0, vertexCount);
    }

    private static void appendQuad(FloatBuffer buf, float x, float y, float w, float h,
                                   float u0, float v0, float u1, float v1,
                                   float r, float g, float b, float a) {
        buf.put(x).put(y).put(u0).put(v0).put(r).put(g).put(b).put(a);
        buf.put(x + w).put(y).put(u1).put(v0).put(r).put(g).put(b).put(a);
        buf.put(x + w).put(y + h).put(u1).put(v1).put(r).put(g).put(b).put(a);

        buf.put(x).put(y).put(u0).put(v0).put(r).put(g).put(b).put(a);
        buf.put(x + w).put(y + h).put(u1).put(v1).put(r).put(g).put(b).put(a);
        buf.put(x).put(y + h).put(u0).put(v1).put(r).put(g).put(b).put(a);
    }

    private void disposeGlResources() {
        if (atlasLarge != null) atlasLarge.dispose();
        if (atlasSmall != null) atlasSmall.dispose();
        if (quadVbo != 0) glDeleteBuffers(quadVbo);
        if (quadVao != 0) glDeleteVertexArrays(quadVao);
        if (bgProgram != 0) glDeleteProgram(bgProgram);
        if (uiProgram != 0) glDeleteProgram(uiProgram);
        atlasLarge = null;
        atlasSmall = null;
        quadVbo = 0;
        quadVao = 0;
        bgProgram = 0;
        uiProgram = 0;
    }

    private static int linkProgram(String vertSrc, String fragSrc, String[] attribs) {
        int vs = compileShader(GL_VERTEX_SHADER, vertSrc);
        int fs = compileShader(GL_FRAGMENT_SHADER, fragSrc);
        int prog = glCreateProgram();
        glAttachShader(prog, vs);
        glAttachShader(prog, fs);
        for (int i = 0; i < attribs.length; i++) {
            glBindAttribLocation(prog, i, attribs[i]);
        }
        glLinkProgram(prog);
        if (glGetProgrami(prog, GL_LINK_STATUS) == GL_FALSE) {
            String log = glGetProgramInfoLog(prog);
            glDeleteProgram(prog);
            glDeleteShader(vs);
            glDeleteShader(fs);
            throw new IllegalStateException("Shader link failed: " + log);
        }
        glDeleteShader(vs);
        glDeleteShader(fs);
        return prog;
    }

    private static int compileShader(int type, String src) {
        int shader = glCreateShader(type);
        glShaderSource(shader, src);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
            String log = glGetShaderInfoLog(shader);
            glDeleteShader(shader);
            throw new IllegalStateException("Shader compile failed: " + log);
        }
        return shader;
    }
}
