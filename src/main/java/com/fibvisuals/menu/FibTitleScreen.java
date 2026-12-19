package com.fibvisuals.menu;

import com.fibvisuals.client.ClientVisualHooks;
import com.fibvisuals.scene.MenuSceneRenderer;
import com.fibvisuals.theme.FibThemeConfig;
import com.fibvisuals.theme.WallpaperRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.OptionsScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraftforge.client.gui.ModListScreen;

import java.util.ArrayList;
import java.util.List;

/**
 * Stage 3 seamless tactical terminal main menu.
 * Shares WallpaperRenderer continuously with FibLoadingOverlay for zero-cut entry.
 */
public class FibTitleScreen extends Screen {
    private static final int BTN_WIDTH = 176;
    private static final int BTN_HEIGHT = 24;
    private static final int BTN_GAP = 6;

    private final List<NavButton> navButtons = new ArrayList<>();
    private boolean noticesExpanded = true;
    private int noticeToggleX, noticeToggleY, noticeToggleW, noticeToggleH;
    private int classicToggleX, classicToggleY, classicToggleW, classicToggleH;
    private int sceneToggleX, sceneToggleY, sceneToggleW, sceneToggleH;

    private static final class NavButton {
        final String labelKey;
        final Runnable action;
        int x, y, w, h;
        float hoverAnim = 0.0f;

        NavButton(String labelKey, Runnable action) {
            this.labelKey = labelKey;
            this.action = action;
        }

        boolean isHovered(double mx, double my) {
            return mx >= x && mx <= x + w && my >= y && my <= y + h;
        }
    }

    public FibTitleScreen() {
        super(Component.literal("Fungal Infection : Blasphemy"));
    }

    @Override
    protected void init() {
        super.init();
        FibThemeConfig.get().ensureLoaded(minecraft);

        navButtons.clear();
        navButtons.add(new NavButton("fibvisuals.menu.singleplayer", () -> setScreen(new SelectWorldScreen(this))));
        navButtons.add(new NavButton("fibvisuals.menu.multiplayer", () -> setScreen(new JoinMultiplayerScreen(this))));
        navButtons.add(new NavButton("fibvisuals.menu.mods", () -> setScreen(new ModListScreen(this))));
        navButtons.add(new NavButton("fibvisuals.menu.options", () -> setScreen(new OptionsScreen(this, minecraft.options))));
        navButtons.add(new NavButton("fibvisuals.menu.quit", () -> minecraft.stop()));

        int startX = Math.max(24, (int) (width * 0.065f));
        int blockH = navButtons.size() * (BTN_HEIGHT + BTN_GAP);
        int startY = Math.max(90, (height - blockH) / 2 + 24);
        for (int i = 0; i < navButtons.size(); i++) {
            NavButton b = navButtons.get(i);
            b.x = startX;
            b.y = startY + i * (BTN_HEIGHT + BTN_GAP);
            b.w = BTN_WIDTH;
            b.h = BTN_HEIGHT;
        }

        // Top-right toggle for notices panel
        noticeToggleW = 112;
        noticeToggleH = 18;
        noticeToggleX = width - noticeToggleW - 22;
        noticeToggleY = 18;

        // Bottom-right fallback toggle to vanilla TitleScreen
        classicToggleW = 72;
        classicToggleH = 16;
        classicToggleX = width - classicToggleW - 22;
        classicToggleY = height - 24;

        // Bottom-right 3D scene switcher button
        sceneToggleW = 116;
        sceneToggleH = 16;
        sceneToggleX = classicToggleX - sceneToggleW - 8;
        sceneToggleY = height - 24;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        FibThemeConfig theme = FibThemeConfig.get();
        int accent = theme.getAccentColor();

        // Live 3D camp scene (with automatic fallback to 2D WallpaperRenderer)
        boolean rendered3d = theme.isEnable3dMenuScene()
                && MenuSceneRenderer.get().render(g, width, height, mouseX, mouseY);
        if (!rendered3d) {
            WallpaperRenderer.get().render(g, width, height, mouseX, mouseY, 1.0f);
        }

        Font font = this.font;
        int leftX = Math.max(24, (int) (width * 0.065f));
        int headerY = Math.max(28, (int) (height * 0.14f));

        // Brand wordmark
        float titleScale = Math.max(1.35f, Math.min(2.1f, width / 420.0f));
        g.pose().pushPose();
        g.pose().translate(leftX, headerY, 0.0f);
        g.pose().scale(titleScale, titleScale, 1.0f);
        g.drawString(font, theme.getBrandTitle(), 0, 0, 0xFFF5F2F3, false);
        g.pose().popPose();

        int subY = headerY + (int) (12 * titleScale) + 2;
        g.fill(leftX, subY - 2, leftX + 28, subY, accent);
        g.drawString(font, theme.getBrandSubtitle(), leftX + 34, subY - 5, accent, false);

        // Tactical left nav buttons
        for (NavButton btn : navButtons) {
            boolean hovered = btn.isHovered(mouseX, mouseY);
            float target = hovered ? 1.0f : 0.0f;
            btn.hoverAnim += (target - btn.hoverAnim) * 0.22f;

            int slideX = Math.round(btn.hoverAnim * 8.0f);
            int bgAlpha = Math.round(115 + btn.hoverAnim * 70);
            int bgCol = (bgAlpha << 24) | 0x160F12;
            g.fill(btn.x + slideX, btn.y, btn.x + btn.w + slideX, btn.y + btn.h, bgCol);

            // Left crimson accent bar
            int barW = 2 + Math.round(btn.hoverAnim * 2);
            int barCol = WallpaperRenderer.withAlpha(accent, 0.45f + 0.55f * btn.hoverAnim);
            g.fill(btn.x + slideX, btn.y, btn.x + slideX + barW, btn.y + btn.h, barCol);

            // Subtle outline on hover
            if (btn.hoverAnim > 0.05f) {
                int edge = WallpaperRenderer.withAlpha(accent, btn.hoverAnim * 0.45f);
                g.fill(btn.x + slideX, btn.y, btn.x + btn.w + slideX, btn.y + 1, edge);
                g.fill(btn.x + slideX, btn.y + btn.h - 1, btn.x + btn.w + slideX, btn.y + btn.h, edge);
            }

            String label = Component.translatable(btn.labelKey).getString();
            int textCol = hovered ? 0xFFFFFFFF : 0xFFD9D1D4;
            g.drawString(font, label, btn.x + slideX + 12, btn.y + (btn.h - 8) / 2, textCol, false);
        }

        // Right-side Quarantine Feed toggle & collapsible panel
        boolean toggleHover = mouseX >= noticeToggleX && mouseX <= noticeToggleX + noticeToggleW
                && mouseY >= noticeToggleY && mouseY <= noticeToggleY + noticeToggleH;
        g.fill(noticeToggleX, noticeToggleY, noticeToggleX + noticeToggleW, noticeToggleY + noticeToggleH,
                toggleHover ? 0xCC2A1116 : 0x99140E11);
        g.fill(noticeToggleX, noticeToggleY + noticeToggleH - 1, noticeToggleX + noticeToggleW, noticeToggleY + noticeToggleH, accent);
        String feedTitle = Component.translatable("fibvisuals.menu.notices").getString();
        String arrow = noticesExpanded ? " [-]" : " [+]";
        g.drawString(font, feedTitle + arrow, noticeToggleX + 6, noticeToggleY + 5, 0xFFF2ECEE, false);

        if (noticesExpanded && width >= 460) {
            renderNoticesPanel(g, font, theme, accent);
        }

        // Bottom DLC extension badge strip
        renderDlcBar(g, font, theme);

        // 3D Scene switcher toggle
        if (theme.isEnable3dMenuScene() && MenuSceneRenderer.get().getSceneCount() > 1) {
            boolean sceneHover = mouseX >= sceneToggleX && mouseX <= sceneToggleX + sceneToggleW
                    && mouseY >= sceneToggleY && mouseY <= sceneToggleY + sceneToggleH;
            g.fill(sceneToggleX, sceneToggleY, sceneToggleX + sceneToggleW, sceneToggleY + sceneToggleH,
                    sceneHover ? 0xBB2A1116 : 0x77120C0F);
            g.fill(sceneToggleX, sceneToggleY + sceneToggleH - 1, sceneToggleX + sceneToggleW, sceneToggleY + sceneToggleH,
                    sceneHover ? accent : 0x66FF1F1F);
            String sceneLabel = "场景: " + MenuSceneRenderer.get().getActiveScene().displayName();
            g.drawString(font, sceneLabel, sceneToggleX + (sceneToggleW - font.width(sceneLabel)) / 2,
                    sceneToggleY + 4, sceneHover ? 0xFFFFFFFF : 0xFFD9D1D4, false);
        }

        // Classic vanilla UI toggle
        boolean classicHover = mouseX >= classicToggleX && mouseX <= classicToggleX + classicToggleW
                && mouseY >= classicToggleY && mouseY <= classicToggleY + classicToggleH;
        g.fill(classicToggleX, classicToggleY, classicToggleX + classicToggleW, classicToggleY + classicToggleH,
                classicHover ? 0xAA2A1116 : 0x66120C0F);
        String classicLabel = Component.translatable("fibvisuals.menu.vanilla_toggle").getString();
        g.drawString(font, classicLabel, classicToggleX + (classicToggleW - font.width(classicLabel)) / 2,
                classicToggleY + 4, classicHover ? 0xFFFFFFFF : 0xFFAFA7AA, false);

        super.render(g, mouseX, mouseY, partialTick);
    }

    private void renderNoticesPanel(GuiGraphics g, Font font, FibThemeConfig theme, int accent) {
        int panelW = Math.min(230, (int) (width * 0.34f));
        int panelX = width - panelW - 22;
        int panelY = noticeToggleY + noticeToggleH + 6;
        int curY = panelY;

        List<FibThemeConfig.NoticeEntry> notices = theme.getNotices();
        int maxCount = Math.min(3, notices.size());
        for (int i = 0; i < maxCount; i++) {
            FibThemeConfig.NoticeEntry n = notices.get(i);
            var bodyLines = font.split(Component.literal(n.body()), panelW - 16);
            int cardH = 26 + bodyLines.size() * 10;

            g.fill(panelX, curY, panelX + panelW, curY + cardH, 0x99120C0F);
            g.fill(panelX, curY, panelX + 2, curY + cardH, accent);
            g.drawString(font, "[" + n.tag() + "] " + n.title(), panelX + 8, curY + 7, 0xFFF2ECEE, false);
            int ly = curY + 19;
            for (var line : bodyLines) {
                g.drawString(font, line, panelX + 8, ly, 0xFFB8AFB3, false);
                ly += 10;
            }
            curY += cardH + 6;
        }
    }

    private void renderDlcBar(GuiGraphics g, Font font, FibThemeConfig theme) {
        int x = Math.max(24, (int) (width * 0.065f));
        int y = height - 22;
        List<FibThemeConfig.DlcBadge> badges = theme.getDlcBadges();
        if (badges.isEmpty()) {
            g.drawString(font, Component.translatable("fibvisuals.menu.dlc_empty").getString(), x, y, 0xFF8C8286, false);
            return;
        }
        for (FibThemeConfig.DlcBadge b : badges) {
            String text = b.name() + " v" + b.version();
            int bw = font.width(text) + 12;
            g.fill(x, y - 3, x + bw, y + 11, 0x991A1014);
            g.fill(x, y + 10, x + bw, y + 11, b.accentRgb());
            g.drawString(font, text, x + 6, y, 0xFFEDE6E9, false);
            x += bw + 6;
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            for (NavButton nav : navButtons) {
                if (nav.isHovered(mouseX, mouseY)) {
                    playClick();
                    nav.action.run();
                    return true;
                }
            }
            if (mouseX >= noticeToggleX && mouseX <= noticeToggleX + noticeToggleW
                    && mouseY >= noticeToggleY && mouseY <= noticeToggleY + noticeToggleH) {
                playClick();
                noticesExpanded = !noticesExpanded;
                return true;
            }
            if (FibThemeConfig.get().isEnable3dMenuScene()
                    && MenuSceneRenderer.get().getSceneCount() > 1
                    && mouseX >= sceneToggleX && mouseX <= sceneToggleX + sceneToggleW
                    && mouseY >= sceneToggleY && mouseY <= sceneToggleY + sceneToggleH) {
                playClick();
                MenuSceneRenderer.get().cycleScene(minecraft);
                return true;
            }
            if (mouseX >= classicToggleX && mouseX <= classicToggleX + classicToggleW
                    && mouseY >= classicToggleY && mouseY <= classicToggleY + classicToggleH) {
                playClick();
                if (minecraft != null) {
                    ClientVisualHooks.allowNextVanillaTitle();
                    minecraft.setScreen(new TitleScreen(false));
                }
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void playClick() {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.get(), 0.9f, 0.65f));
    }

    private void setScreen(Screen screen) {
        if (minecraft != null) {
            minecraft.setScreen(screen);
        }
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
