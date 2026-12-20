package com.fibvisuals.early;

import net.minecraftforge.fml.loading.FMLConfig;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.loading.ImmediateWindowProvider;
import net.minecraftforge.fml.loading.progress.Message;
import net.minecraftforge.fml.loading.progress.ProgressMeter;
import net.minecraftforge.fml.loading.progress.StartupNotificationManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFWVidMode;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.GraphicsEnvironment;
import java.lang.reflect.Constructor;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL32C.*;

/**
 * Forge 1.20.1 ImmediateWindowProvider for Stage 1 startup experience.
 * Packaged in fibvisuals-early-*.jar (MC-BOOTSTRAP layer).
 *
 * Windows dual-window seamless relay:
 * - Stage 1 runs in a pure Java AWT 60 FPS window (WindowsAwtSplashWindow) on its own native Win32
 *   message pump — zero GLFW/OpenGL/Ixeris contention, zero "(Not Responding)" freezes during both
 *   FML/Mixin scanning AND Minecraft.<init> / mod construction.
 * - setupMinecraftWindow() creates the real GLFW game window invisibly and keeps the AWT splash alive
 *   until FibLoadingOverlay renders its first frame and invokes revealGameWindowAndCloseSplash(),
 *   preserving maximized/multi-monitor geometry with zero desktop flash.
 * - Non-Windows platforms retain the OpenGL async render thread path.
 */
public class FibEarlyWindowProvider implements ImmediateWindowProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger("fibvisuals/early");
    private static final String REVEAL_PROP_KEY = "fibvisuals.stage2.reveal";
    private static final int[][] GL_VERSIONS = {{4, 6}, {4, 5}, {4, 4}, {4, 3}, {4, 2}, {4, 1}, {4, 0}, {3, 3}, {3, 2}};
    private static final int MAX_GLYPHS = 256;
    private static final boolean USE_WIN_AWT_RELAY =
            System.getProperty("os.name", "").toLowerCase().contains("win") && !GraphicsEnvironment.isHeadless();

    private final ScrambleAnimator animator = new ScrambleAnimator();
    private final AtomicBoolean handoffRequested = new AtomicBoolean(false);
    private final AtomicBoolean resourcesDisposed = new AtomicBoolean(false);
    private final AtomicBoolean gameWindowRevealed = new AtomicBoolean(false);
    private final AtomicInteger fbWidthRef = new AtomicInteger(854);
    private final AtomicInteger fbHeightRef = new AtomicInteger(480);
    private final CountDownLatch renderReleasedLatch = new CountDownLatch(1);
    private final long startNanos = System.nanoTime();

    private volatile long window;
    private volatile String glVersion = "3.2";
    private volatile WindowsAwtSplashWindow.StartupSnapshot cachedSnapshot =
            new WindowsAwtSplashWindow.StartupSnapshot("INITIALIZING MOD LOADER", -1.0f);

    // Windows AWT relay state
    private final AtomicReference<WindowsAwtSplashWindow> awtSplashRef = new AtomicReference<>();
    private volatile WindowsAwtSplashWindow.WindowGeometry lastKnownGeometry =
            new WindowsAwtSplashWindow.WindowGeometry(100, 100, 854, 480, false);

    // Non-Windows OpenGL fallback state
    private Thread renderThread;
    private volatile boolean workerContextInitialized = false;
    private int bgProgram;
    private int uiProgram;
    private int bgVao;
    private int bgVbo;
    private int uiVao;
    private int uiVbo;
    private int bgUniformTime;
    private int bgUniformRes;
    private int uiUniformScreen;
    private int uiUniformUseTex;
    private EarlyTextAtlas atlasLarge;
    private EarlyTextAtlas atlasSmall;
    private FloatBuffer fullQuadBuf;
    private FloatBuffer glyphVertsBuf;
    private FloatBuffer barVertsBuf;
    private float smoothProgress = 0.04f;
    private long lastFrameNanos = System.nanoTime();
    private long lastStatusPollNanos = 0L;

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

        if (USE_WIN_AWT_RELAY) {
            probeGlVersionHidden();
            Path gameDir = resolveGameDir(arguments);
            WindowsAwtSplashWindow splash = new WindowsAwtSplashWindow(
                    reqW, reqH, gameDir, animator, this::readLiveStartupSnapshot
            );
            awtSplashRef.set(splash);
            lastKnownGeometry = splash.getWindowGeometry();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                WindowsAwtSplashWindow s = awtSplashRef.getAndSet(null);
                if (s != null) s.close();
            }, "fibvisuals-splash-shutdown"));
            LOGGER.info("Initialized fibvisuals early splash (OpenGL {}) via Windows 60FPS AWT dual-window relay", glVersion);
            return this::periodicTick;
        }

        // Non-Windows fallback: native GLFW window + async GL render thread
        window = createGlfwWindow(reqW, reqH, "Fungal Infection : Blasphemy", false);
        GLFWVidMode vid = glfwGetVideoMode(glfwGetPrimaryMonitor());
        if (vid != null) {
            glfwSetWindowPos(window, (vid.width() - reqW) / 2, (vid.height() - reqH) / 2);
        }
        glfwSetFramebufferSizeCallback(window, (win, w, h) -> {
            fbWidthRef.set(Math.max(1, w));
            fbHeightRef.set(Math.max(1, h));
        });

        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        glfwSwapInterval(0);
        updateFramebufferDimensions();
        initGlResources();
        animator.reset();
        glfwShowWindow(window);
        renderFrame();
        glfwMakeContextCurrent(0L);

        renderThread = new Thread(this::renderLoop, "fibvisuals-early-render");
        renderThread.setDaemon(true);
        renderThread.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 1));
        renderThread.start();

        LOGGER.info("Initialized fibvisuals early window (OpenGL {}) with async VSync render thread", glVersion);
        return this::periodicTick;
    }

    private static Path resolveGameDir(String[] arguments) {
        if (arguments != null) {
            for (int i = 0; i < arguments.length - 1; i++) {
                if ("--gameDir".equals(arguments[i]) && arguments[i + 1] != null && !arguments[i + 1].isBlank()) {
                    return Path.of(arguments[i + 1]);
                }
            }
        }
        try {
            return FMLPaths.GAMEDIR.get();
        } catch (Throwable ignored) {
            return Path.of("").toAbsolutePath();
        }
    }

    private void probeGlVersionHidden() {
        long probe = createGlfwWindow(64, 64, "", false);
        if (probe != 0L) {
            glfwDestroyWindow(probe);
        }
    }

    private long createGlfwWindow(int reqW, int reqH, String title, boolean visible) {
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE, visible ? GLFW_TRUE : GLFW_FALSE);
        glfwWindowHint(GLFW_RESIZABLE, GLFW_TRUE);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);

        long created = 0L;
        for (int[] ver : GL_VERSIONS) {
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, ver[0]);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, ver[1]);
            created = glfwCreateWindow(reqW, reqH, title, 0L, 0L);
            if (created != 0L) {
                glVersion = ver[0] + "." + ver[1];
                break;
            }
        }
        if (created == 0L) {
            throw new IllegalStateException("Unable to create OpenGL context for fibvisuals");
        }
        return created;
    }

    @Override
    public void periodicTick() {
        if (handoffRequested.get()) {
            return;
        }
        if (!USE_WIN_AWT_RELAY && window != 0L) {
            glfwPollEvents();
            updateFramebufferDimensions();
        }
        long now = System.nanoTime();
        if (now - lastStatusPollNanos > 125_000_000L) {
            lastStatusPollNanos = now;
            cachedSnapshot = readLiveStartupSnapshot();
        }
    }

    @Override
    public void updateFramebufferSize(IntConsumer width, IntConsumer height) {
        if (window != 0L) {
            updateFramebufferDimensions();
        } else {
            WindowsAwtSplashWindow splash = awtSplashRef.get();
            if (splash != null) {
                WindowsAwtSplashWindow.WindowGeometry g = splash.getWindowGeometry();
                lastKnownGeometry = g;
                fbWidthRef.set(g.width());
                fbHeightRef.set(g.height());
            }
        }
        width.accept(fbWidthRef.get());
        height.accept(fbHeightRef.get());
    }

    @Override
    public long setupMinecraftWindow(IntSupplier width, IntSupplier height, Supplier<String> title, LongSupplier monitor) {
        handoffRequested.set(true);

        if (USE_WIN_AWT_RELAY) {
            WindowsAwtSplashWindow splashNow = awtSplashRef.get();
            WindowsAwtSplashWindow.WindowGeometry geom = splashNow != null
                    ? splashNow.getWindowGeometry()
                    : lastKnownGeometry;
            lastKnownGeometry = geom;

            int fallbackW = width.getAsInt() > 0 ? width.getAsInt() : 854;
            int fallbackH = height.getAsInt() > 0 ? height.getAsInt() : 480;
            int targetW = geom.maximized() ? fallbackW : geom.width();
            int targetH = geom.maximized() ? fallbackH : geom.height();
            String winTitle = title.get();
            if (winTitle == null || winTitle.isEmpty()) {
                winTitle = "Fungal Infection : Blasphemy";
            }

            // Create the real Minecraft GLFW window invisibly on the exact thread Forge/Ixeris expects.
            // Keep the AWT splash alive until FibLoadingOverlay's first frame reveals the GLFW window
            // (no premature 15s timeout that would flash desktop & erase maximized state on 300-mod packs).
            window = createGlfwWindow(targetW, targetH, winTitle, false);
            glfwSetWindowPos(window, geom.x(), geom.y());
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            updateFramebufferDimensions();

            // Pre-clear to matching obsidian charcoal so first revealed frame never flashes white
            glClearColor(0.031f, 0.024f, 0.031f, 1.0f);
            glClear(GL_COLOR_BUFFER_BIT);
            glfwSwapBuffers(window);

            // Register one-shot cross-layer reveal hook for FibLoadingOverlay's first rendered frame
            System.getProperties().put(REVEAL_PROP_KEY, (Runnable) this::revealGameWindowAndCloseSplash);
            return window;
        }

        // Non-Windows path
        if (renderThread != null) {
            try {
                boolean finished = renderReleasedLatch.await(1500L, TimeUnit.MILLISECONDS);
                if (!finished) {
                    LOGGER.warn("Timed out waiting for early render thread to release GL context");
                    renderThread.interrupt();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            renderThread = null;
        }

        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        if (resourcesDisposed.compareAndSet(false, true)) {
            disposeGlResources();
        }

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

    private void revealGameWindowAndCloseSplash() {
        if (!gameWindowRevealed.compareAndSet(false, true)) {
            return;
        }
        System.getProperties().remove(REVEAL_PROP_KEY);
        long win = this.window;
        WindowsAwtSplashWindow splash = awtSplashRef.getAndSet(null);
        WindowsAwtSplashWindow.WindowGeometry g = splash != null ? splash.getWindowGeometry() : lastKnownGeometry;
        if (g != null) {
            lastKnownGeometry = g;
        }

        if (win != 0L) {
            try {
                if (g != null && g.maximized()) {
                    // Place inside the exact same monitor before showing & maximizing so multi-monitor stays consistent
                    glfwSetWindowPos(win, g.x() + 40, g.y() + 40);
                    glfwShowWindow(win);
                    glfwMaximizeWindow(win);
                } else if (g != null) {
                    glfwSetWindowPos(win, g.x(), g.y());
                    glfwSetWindowSize(win, g.width(), g.height());
                    glfwShowWindow(win);
                } else {
                    glfwShowWindow(win);
                }
                // Drain OS resize/maximize events immediately so Minecraft's Window framebuffer callbacks fire right away
                glfwPollEvents();
                updateFramebufferDimensions();
                glfwFocusWindow(win);
            } catch (Throwable t) {
                LOGGER.warn("Error revealing Minecraft window: {}", t.toString());
            }
        }
        if (splash != null) {
            splash.close();
        }
    }

    @Override
    public boolean positionWindow(Optional<Object> monitor, IntConsumer widthSetter, IntConsumer heightSetter, IntConsumer xSetter, IntConsumer ySetter) {
        if (window == 0L) {
            return false;
        }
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
                ClassLoader loader = gameLayer != null ? gameLayer.findLoader("fibvisuals") : Thread.currentThread().getContextClassLoader();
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
                revealGameWindowAndCloseSplash();
                try {
                    ClassLoader loader = gameLayer != null ? gameLayer.findLoader("minecraft") : Thread.currentThread().getContextClassLoader();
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

    private void renderLoop() {
        if (window == 0L) {
            renderReleasedLatch.countDown();
            return;
        }
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            glfwSwapInterval(1);
            workerContextInitialized = true;
            lastFrameNanos = System.nanoTime();

            while (!handoffRequested.get()) {
                long frameStart = System.nanoTime();
                renderFrame();
                long elapsedMs = (System.nanoTime() - frameStart) / 1_000_000L;
                if (elapsedMs < 4L) {
                    try {
                        Thread.sleep(8L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.warn("Early render thread stopped: {}", t.toString());
        } finally {
            try {
                if (workerContextInitialized && resourcesDisposed.compareAndSet(false, true)) {
                    disposeGlResources();
                }
            } catch (Throwable ignored) {
            }
            try {
                glfwMakeContextCurrent(0L);
            } catch (Throwable ignored) {
            }
            renderReleasedLatch.countDown();
        }
    }

    private void updateFramebufferDimensions() {
        if (window == 0L) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            glfwGetFramebufferSize(window, w, h);
            fbWidthRef.set(Math.max(1, w.get(0)));
            fbHeightRef.set(Math.max(1, h.get(0)));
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
                float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123); }
                void main() {
                    vec2 uv = vUv;
                    vec3 base = vec3(0.048, 0.036, 0.044);
                    vec2 d = uv - 0.5;
                    base *= clamp(1.0 - dot(d, d) * 0.95, 0.45, 1.0);
                    float tFrame = floor(uTime * 24.0);
                    base += (hash(gl_FragCoord.xy + vec2(tFrame * 17.3, tFrame * 9.1)) - 0.5) * 0.038;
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
                        fragColor = vec4(vColor.rgb, vColor.a * texture(uTex, vUv).a);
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

        fullQuadBuf = BufferUtils.createFloatBuffer(12);
        fullQuadBuf.put(new float[]{-1f, -1f, 1f, -1f, 1f, 1f, -1f, -1f, 1f, 1f, -1f, 1f}).flip();
        glyphVertsBuf = BufferUtils.createFloatBuffer(MAX_GLYPHS * 6 * 8);
        barVertsBuf = BufferUtils.createFloatBuffer(12 * 8);

        bgVao = glGenVertexArrays();
        bgVbo = glGenBuffers();
        glBindVertexArray(bgVao);
        glBindBuffer(GL_ARRAY_BUFFER, bgVbo);
        glBufferData(GL_ARRAY_BUFFER, fullQuadBuf, GL_STATIC_DRAW);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0L);
        glBindVertexArray(0);

        uiVao = glGenVertexArrays();
        uiVbo = glGenBuffers();

        atlasLarge = new EarlyTextAtlas(92);
        atlasSmall = new EarlyTextAtlas(18);
    }

    private void renderFrame() {
        long now = System.nanoTime();
        float timeSec = (now - startNanos) / 1_000_000_000.0f;
        float dt = Math.max(0.001f, Math.min(0.1f, (now - lastFrameNanos) / 1_000_000_000.0f));
        lastFrameNanos = now;

        int fbWidth = fbWidthRef.get();
        int fbHeight = fbHeightRef.get();

        glViewport(0, 0, fbWidth, fbHeight);
        glClearColor(0.048f, 0.036f, 0.044f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);

        glDisable(GL_BLEND);
        glUseProgram(bgProgram);
        glUniform1f(bgUniformTime, timeSec);
        glUniform2f(bgUniformRes, fbWidth, fbHeight);
        glBindVertexArray(bgVao);
        glDrawArrays(GL_TRIANGLES, 0, 6);

        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glUseProgram(uiProgram);
        glUniform2f(uiUniformScreen, fbWidth, fbHeight);

        float scale = Math.max(0.55f, Math.min(1.45f, fbWidth / 1280.0f));
        List<ScrambleAnimator.GlyphFrame> frames = animator.sample(now);
        if (!frames.isEmpty()) {
            int count = Math.min(frames.size(), MAX_GLYPHS);
            float rawTotalW = 0f;
            float rawTracking = 2.0f;
            for (int i = 0; i < count; i++) {
                rawTotalW += atlasLarge.glyph(frames.get(i).ch()).advance() + rawTracking;
            }
            float maxLineW = fbWidth * 0.86f;
            float fitScale = rawTotalW * scale > maxLineW ? (maxLineW / Math.max(1f, rawTotalW)) : scale;
            float tracking = rawTracking * fitScale;
            float totalW = rawTotalW * fitScale;
            scale = fitScale;
            float startX = (fbWidth - totalW) * 0.5f;
            float startY = (fbHeight - atlasLarge.lineHeight() * scale) * 0.48f;

            glUniform1i(uiUniformUseTex, 1);
            glBindTexture(GL_TEXTURE_2D, atlasLarge.textureId());
            glyphVertsBuf.clear();
            float cursorX = startX;
            for (int i = 0; i < count; i++) {
                ScrambleAnimator.GlyphFrame gf = frames.get(i);
                EarlyTextAtlas.Glyph g = atlasLarge.glyph(gf.ch());
                float r = gf.red() ? 1.0f : 0.96f;
                float gr = gf.red() ? 0.12f : 0.95f;
                float b = gf.red() ? 0.12f : 0.95f;
                appendQuad(glyphVertsBuf, cursorX, startY, g.width() * scale, g.height() * scale,
                        g.u0(), g.v0(), g.u1(), g.v1(), r, gr, b, gf.alpha());
                cursorX += g.advance() * scale + tracking;
            }
            glyphVertsBuf.flip();
            drawUiBatch(glyphVertsBuf, count * 6);
        }

        WindowsAwtSplashWindow.StartupSnapshot snap = cachedSnapshot;
        String statusText = snap != null ? snap.statusText() : "INITIALIZING MOD LOADER";
        if (!statusText.isEmpty()) {
            int len = Math.min(statusText.length(), 64);
            float subW = 0f;
            for (int i = 0; i < len; i++) {
                subW += atlasSmall.glyph(statusText.charAt(i)).advance();
            }
            float sx = (fbWidth - subW) * 0.5f;
            float sy = fbHeight - 48f;
            glUniform1i(uiUniformUseTex, 1);
            glBindTexture(GL_TEXTURE_2D, atlasSmall.textureId());
            glyphVertsBuf.clear();
            float cx = sx;
            for (int i = 0; i < len; i++) {
                EarlyTextAtlas.Glyph g = atlasSmall.glyph(statusText.charAt(i));
                appendQuad(glyphVertsBuf, cx, sy, g.width(), g.height(),
                        g.u0(), g.v0(), g.u1(), g.v1(), 0.72f, 0.70f, 0.72f, 0.78f);
                cx += g.advance();
            }
            glyphVertsBuf.flip();
            drawUiBatch(glyphVertsBuf, len * 6);
        }

        float realProg = snap != null ? snap.progress() : -1.0f;
        float target = realProg >= 0.0f
                ? Math.max(0.05f, Math.min(0.99f, realProg))
                : Math.min(0.95f, 1.0f - (float) Math.exp(-timeSec * 0.06f));
        smoothProgress += (target - smoothProgress) * Math.min(1.0f, dt * 3.5f);
        float barH = 2.5f;
        float barY = fbHeight - barH - 18f;
        float barMargin = fbWidth * 0.14f;
        float barW = fbWidth - barMargin * 2f;
        glUniform1i(uiUniformUseTex, 0);
        barVertsBuf.clear();
        appendQuad(barVertsBuf, barMargin, barY, barW, barH, 0, 0, 0, 0, 0.35f, 0.12f, 0.14f, 0.55f);
        appendQuad(barVertsBuf, barMargin, barY, barW * smoothProgress, barH, 0, 0, 0, 0, 1.0f, 0.12f, 0.12f, 0.95f);
        barVertsBuf.flip();
        drawUiBatch(barVertsBuf, 12);

        glfwSwapBuffers(window);
    }

    /**
     * Reads live Forge 47.x progress meters and newest startup log messages directly from
     * StartupNotificationManager (thread-safe snapshot; newest bar & newest message are at index 0).
     */
    private WindowsAwtSplashWindow.StartupSnapshot readLiveStartupSnapshot() {
        String statusText = null;
        float progress = -1.0f;
        try {
            List<ProgressMeter> meters = StartupNotificationManager.getCurrentProgress();
            if (meters != null && !meters.isEmpty()) {
                ProgressMeter active = meters.get(0);
                if (active != null) {
                    int steps = active.steps();
                    int current = active.current();
                    if (steps > 0) {
                        float raw = active.progress();
                        if (!Float.isNaN(raw) && !Float.isInfinite(raw)) {
                            progress = Math.max(0.0f, Math.min(1.0f, raw));
                        }
                    }
                    Message lbl = active.label();
                    String lblText = lbl != null ? lbl.getText() : null;
                    if (lblText == null || lblText.isBlank()) {
                        lblText = active.name();
                    }
                    if (lblText != null && !lblText.isBlank() && !"EARLY".equalsIgnoreCase(lblText.trim())) {
                        statusText = steps > 0
                                ? lblText.trim().toUpperCase() + " (" + current + "/" + steps + ")"
                                : lblText.trim().toUpperCase();
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        if (statusText == null) {
            try {
                // StartupNotificationManager.getMessages() is sorted newest-first (index 0)
                List<StartupNotificationManager.AgeMessage> messages = StartupNotificationManager.getMessages();
                if (messages != null && !messages.isEmpty()) {
                    StartupNotificationManager.AgeMessage newest = messages.get(0);
                    if (newest != null && newest.message() != null) {
                        String text = newest.message().getText();
                        if (text != null && !text.isBlank()) {
                            statusText = text.trim().toUpperCase();
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (statusText == null || statusText.isBlank()) {
            statusText = handoffRequested.get() ? "INITIALIZING MINECRAFT CLIENT" : "INITIALIZING MOD LOADER";
        }
        return new WindowsAwtSplashWindow.StartupSnapshot(statusText, progress);
    }

    private void drawUiBatch(FloatBuffer verts, int vertexCount) {
        glBindVertexArray(uiVao);
        glBindBuffer(GL_ARRAY_BUFFER, uiVbo);
        glBufferData(GL_ARRAY_BUFFER, verts.remaining() * (long) Float.BYTES, GL_STREAM_DRAW);
        glBufferSubData(GL_ARRAY_BUFFER, 0L, verts);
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
        glUseProgram(0);
        glBindTexture(GL_TEXTURE_2D, 0);
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        if (atlasLarge != null) atlasLarge.dispose();
        if (atlasSmall != null) atlasSmall.dispose();
        if (bgVbo != 0) glDeleteBuffers(bgVbo);
        if (bgVao != 0) glDeleteVertexArrays(bgVao);
        if (uiVbo != 0) glDeleteBuffers(uiVbo);
        if (uiVao != 0) glDeleteVertexArrays(uiVao);
        if (bgProgram != 0) glDeleteProgram(bgProgram);
        if (uiProgram != 0) glDeleteProgram(uiProgram);
        atlasLarge = null;
        atlasSmall = null;
        bgVbo = 0;
        bgVao = 0;
        uiVbo = 0;
        uiVao = 0;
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
