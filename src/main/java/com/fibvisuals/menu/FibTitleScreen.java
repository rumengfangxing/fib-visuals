package com.fibvisuals.menu;

import com.fibvisuals.client.ClientVisualHooks;
import com.fibvisuals.scene.MenuSceneRenderer;
import com.fibvisuals.theme.FibThemeConfig;
import com.fibvisuals.theme.TitleLogoRenderer;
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
 * Fully responsive across all window resolutions and Minecraft GUI scale levels.
 */
public class FibTitleScreen extends Screen {
    private static final int FOOTER_PADDING = 26;

    private final List<NavButton> navButtons = new ArrayList<>();
    private boolean noticesExpanded = false;

    private int marginX;
    private int headerY;
    private float titleScale;
    private int subY;
    private boolean useGraphicLogo;
    private float logoDrawW;
    private float logoDrawH;

    private int noticeToggleX, noticeToggleY, noticeToggleW, noticeToggleH;
    private boolean canShowNoticesPanel;
    private int lastLayoutW = -1;
    private int lastLayoutH = -1;
    private String lastLayoutSceneId = "";
    private int noticePanelX, noticePanelY, noticePanelW;

    private int classicToggleX, classicToggleY, classicToggleW, classicToggleH;
    private int sceneToggleX, sceneToggleY, sceneToggleW, sceneToggleH;
    private int dlcBarMaxX;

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

        recomputeLayout();
    }

    private void recomputeLayout() {
        Font font = this.font;
        FibThemeConfig theme = FibThemeConfig.get();

        // Adaptive outer margins
        marginX = Math.max(14, Math.min(36, Math.round(width * 0.055f)));
        int footerBottomPad = height < 240 ? 6 : 8;
        int bottomBarH = 16;

        // Top-right notices toggle button
        String feedTitle = Component.translatable("fibvisuals.menu.notices").getString();
        noticeToggleW = Math.min(130, Math.max(84, font.width(feedTitle + " [-]") + 14));
        noticeToggleH = height < 230 ? 15 : 18;
        noticeToggleX = width - noticeToggleW - marginX;
        noticeToggleY = Math.max(10, Math.min(20, Math.round(height * 0.05f)));

        // Bottom-right classic toggle button (text-driven width so it never clips)
        String classicLabel = Component.translatable("fibvisuals.menu.vanilla_toggle").getString();
        classicToggleW = Math.max(60, font.width(classicLabel) + 14);
        classicToggleH = bottomBarH;
        classicToggleX = width - classicToggleW - marginX;
        classicToggleY = height - classicToggleH - footerBottomPad;

        // Bottom-right 3D scene switcher button
        boolean hasSceneSwitch = theme.isEnable3dMenuScene() && MenuSceneRenderer.get().getSceneCount() > 1;
        String sceneLabel = Component.translatable("fibvisuals.menu.scene_prefix", MenuSceneRenderer.get().getActiveScene().displayName()).getString();
        sceneToggleW = Math.min(148, Math.max(88, font.width(sceneLabel) + 14));
        sceneToggleH = bottomBarH;

        int minDlcReserve = Math.min(150, Math.round(width * 0.34f));
        if (hasSceneSwitch && (classicToggleX - sceneToggleW - 8) >= marginX + minDlcReserve) {
            sceneToggleX = classicToggleX - sceneToggleW - 8;
            sceneToggleY = classicToggleY;
            dlcBarMaxX = sceneToggleX - 10;
        } else if (hasSceneSwitch) {
            // Stack neatly above classic toggle on narrow windows so DLC bar never collides
            sceneToggleX = width - sceneToggleW - marginX;
            sceneToggleY = classicToggleY - sceneToggleH - 4;
            dlcBarMaxX = classicToggleX - 10;
        } else {
            sceneToggleX = classicToggleX - sceneToggleW - 8;
            sceneToggleY = classicToggleY;
            dlcBarMaxX = classicToggleX - 10;
        }

        // Header graphic logo (or fallback text wordmark), clamped against top-right notices button
        headerY = Math.max(10, Math.min(34, Math.round(height * 0.065f)));
        int maxTitleW = Math.max(90, noticeToggleX - marginX - 18);
        TitleLogoRenderer logo = TitleLogoRenderer.get();
        useGraphicLogo = logo.ensureLoaded(minecraft);
        int headerBottom;
        if (useGraphicLogo) {
            float aspect = logo.getAspectRatio();
            float desiredW = Math.min(215.0f, Math.max(124.0f, width * 0.33f));
            logoDrawW = Math.min(desiredW, (float) maxTitleW);
            logoDrawH = logoDrawW / aspect;
            float maxLogoH = Math.min(72.0f, height * 0.24f);
            if (logoDrawH > maxLogoH) {
                logoDrawH = maxLogoH;
                logoDrawW = logoDrawH * aspect;
            }
            subY = headerY + Math.round(logoDrawH) + 5;
            headerBottom = subY + 8;
        } else {
            int brandRawW = Math.max(1, font.width(theme.getBrandTitle()));
            float scaleByWidth = width / 420.0f;
            float scaleByHeight = Math.max(1.0f, height / 195.0f);
            float scaleBySpace = maxTitleW / (float) brandRawW;
            titleScale = Math.max(0.95f, Math.min(2.05f, Math.min(scaleByWidth, Math.min(scaleByHeight, scaleBySpace))));
            subY = headerY + Math.round(11 * titleScale) + 3;
            headerBottom = subY + 10;
        }

        // Left navigation buttons: strictly bounded between headerBottom and bottom footer
        int btnW = Math.max(118, Math.min(178, Math.round(width * 0.34f)));
        int footerTopLimit = height - Math.max(FOOTER_PADDING, classicToggleH + footerBottomPad + 10);
        int availH = Math.max(76, footerTopLimit - headerBottom);
        int count = Math.max(1, navButtons.size());

        int btnGap = height < 260 ? 3 : 6;
        int btnH = Math.min(24, Math.max(14, (availH - (count - 1) * btnGap) / count));
        int blockH = count * btnH + (count - 1) * btnGap;
        // Slightly bias toward vertical center while guaranteeing hard clamping inside safe zone
        int desiredY = (height - blockH) / 2 + Math.round(height * 0.04f);
        int startY = Math.max(headerBottom, Math.min(footerTopLimit - blockH, desiredY));

        for (int i = 0; i < navButtons.size(); i++) {
            NavButton b = navButtons.get(i);
            b.x = marginX;
            b.y = startY + i * (btnH + btnGap);
            b.w = btnW;
            b.h = btnH;
        }

        // Right-side notices panel: fit cleanly to the right of nav column with safety gap
        int rightAvailW = width - (marginX + btnW + 20) - marginX;
        canShowNoticesPanel = rightAvailW >= 120;
        noticePanelW = Math.min(230, Math.max(120, Math.min(rightAvailW, Math.round(width * 0.35f))));
        noticePanelX = width - noticePanelW - marginX;
        noticePanelY = noticeToggleY + noticeToggleH + 6;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        String curSceneId = MenuSceneRenderer.get().getActiveScene().id();
        if (width != lastLayoutW || height != lastLayoutH || !curSceneId.equals(lastLayoutSceneId)) {
            recomputeLayout();
            lastLayoutW = width;
            lastLayoutH = height;
            lastLayoutSceneId = curSceneId;
        }
        FibThemeConfig theme = FibThemeConfig.get();
        int accent = theme.getAccentColor();

        // Live 3D camp scene (with automatic fallback to 2D WallpaperRenderer)
        boolean rendered3d = theme.isEnable3dMenuScene()
                && MenuSceneRenderer.get().render(g, width, height, mouseX, mouseY);
        if (!rendered3d) {
            WallpaperRenderer.get().render(g, width, height, mouseX, mouseY, 1.0f);
        }

        Font font = this.font;

        // Brand graphic logo (or fallback text wordmark)
        if (useGraphicLogo && TitleLogoRenderer.get().draw(g, minecraft, marginX, headerY, logoDrawW, logoDrawH, 1.0f)) {
            int accentLineW = Math.max(22, Math.min(42, Math.round(logoDrawW * 0.22f)));
            g.fill(marginX + 2, subY - 2, marginX + 2 + accentLineW, subY, accent);
        } else {
            g.pose().pushPose();
            g.pose().translate(marginX, headerY, 0.0f);
            g.pose().scale(titleScale, titleScale, 1.0f);
            g.drawString(font, theme.getBrandTitle(), 0, 0, 0xFFF5F2F3, false);
            g.pose().popPose();

            int accentLineW = Math.max(18, Math.min(28, Math.round(width * 0.05f)));
            g.fill(marginX, subY - 2, marginX + accentLineW, subY, accent);
            String subtitle = theme.getBrandSubtitle();
            int subMaxW = Math.max(60, noticeToggleX - (marginX + accentLineW + 6) - 8);
            if (font.width(subtitle) > subMaxW) {
                subtitle = font.plainSubstrByWidth(subtitle, Math.max(20, subMaxW - 8)) + "..";
            }
            g.drawString(font, subtitle, marginX + accentLineW + 6, subY - 5, accent, false);
        }

        // Tactical left nav buttons
        for (NavButton btn : navButtons) {
            boolean hovered = btn.isHovered(mouseX, mouseY);
            float target = hovered ? 1.0f : 0.0f;
            btn.hoverAnim += (target - btn.hoverAnim) * 0.22f;

            int slideX = Math.round(btn.hoverAnim * 7.0f);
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
            int textY = btn.y + (btn.h - font.lineHeight) / 2 + 1;
            g.drawString(font, label, btn.x + slideX + 10, textY, textCol, false);
        }

        // Right-side Quarantine Feed toggle & collapsible panel
        boolean toggleHover = mouseX >= noticeToggleX && mouseX <= noticeToggleX + noticeToggleW
                && mouseY >= noticeToggleY && mouseY <= noticeToggleY + noticeToggleH;
        g.fill(noticeToggleX, noticeToggleY, noticeToggleX + noticeToggleW, noticeToggleY + noticeToggleH,
                toggleHover ? 0xCC2A1116 : 0x99140E11);
        g.fill(noticeToggleX, noticeToggleY + noticeToggleH - 1, noticeToggleX + noticeToggleW, noticeToggleY + noticeToggleH, accent);
        String feedTitle = Component.translatable("fibvisuals.menu.notices").getString();
        String arrow = (noticesExpanded && canShowNoticesPanel) ? " [-]" : " [+]";
        int feedTextY = noticeToggleY + (noticeToggleH - font.lineHeight) / 2 + 1;
        g.drawString(font, feedTitle + arrow, noticeToggleX + 6, feedTextY, 0xFFF2ECEE, false);

        if (noticesExpanded && canShowNoticesPanel) {
            renderNoticesPanel(g, font, theme, accent);
        }

        // Bottom DLC extension badge strip (clipped cleanly before bottom-right toggles)
        renderDlcBar(g, font, theme);

        // 3D Scene switcher toggle
        if (theme.isEnable3dMenuScene() && MenuSceneRenderer.get().getSceneCount() > 1) {
            boolean sceneHover = mouseX >= sceneToggleX && mouseX <= sceneToggleX + sceneToggleW
                    && mouseY >= sceneToggleY && mouseY <= sceneToggleY + sceneToggleH;
            g.fill(sceneToggleX, sceneToggleY, sceneToggleX + sceneToggleW, sceneToggleY + sceneToggleH,
                    sceneHover ? 0xBB2A1116 : 0x77120C0F);
            g.fill(sceneToggleX, sceneToggleY + sceneToggleH - 1, sceneToggleX + sceneToggleW, sceneToggleY + sceneToggleH,
                    sceneHover ? accent : 0x66FF1F1F);
            String sceneLabel = Component.translatable("fibvisuals.menu.scene_prefix", MenuSceneRenderer.get().getActiveScene().displayName()).getString();
            if (font.width(sceneLabel) > sceneToggleW - 8) {
                sceneLabel = font.plainSubstrByWidth(sceneLabel, sceneToggleW - 14) + "..";
            }
            int sy = sceneToggleY + (sceneToggleH - font.lineHeight) / 2 + 1;
            g.drawString(font, sceneLabel, sceneToggleX + (sceneToggleW - font.width(sceneLabel)) / 2,
                    sy, sceneHover ? 0xFFFFFFFF : 0xFFD9D1D4, false);
        }

        // Classic vanilla UI toggle
        boolean classicHover = mouseX >= classicToggleX && mouseX <= classicToggleX + classicToggleW
                && mouseY >= classicToggleY && mouseY <= classicToggleY + classicToggleH;
        g.fill(classicToggleX, classicToggleY, classicToggleX + classicToggleW, classicToggleY + classicToggleH,
                classicHover ? 0xAA2A1116 : 0x66120C0F);
        String classicLabel = Component.translatable("fibvisuals.menu.vanilla_toggle").getString();
        int cy = classicToggleY + (classicToggleH - font.lineHeight) / 2 + 1;
        g.drawString(font, classicLabel, classicToggleX + (classicToggleW - font.width(classicLabel)) / 2,
                cy, classicHover ? 0xFFFFFFFF : 0xFFAFA7AA, false);

        super.render(g, mouseX, mouseY, partialTick);
    }

    private void renderNoticesPanel(GuiGraphics g, Font font, FibThemeConfig theme, int accent) {
        int curY = noticePanelY;
        int bottomLimit = Math.min(classicToggleY, sceneToggleY) - 8;

        List<FibThemeConfig.NoticeEntry> notices = theme.getNotices();
        int maxCount = Math.min(3, notices.size());
        for (int i = 0; i < maxCount; i++) {
            FibThemeConfig.NoticeEntry n = notices.get(i);
            var bodyLines = font.split(Component.literal(n.body()), noticePanelW - 16);
            int cardH = 24 + bodyLines.size() * 10;
            if (curY + cardH > bottomLimit) {
                break;
            }

            g.fill(noticePanelX, curY, noticePanelX + noticePanelW, curY + cardH, 0x99120C0F);
            g.fill(noticePanelX, curY, noticePanelX + 2, curY + cardH, accent);
            String titleLine = "[" + n.tag() + "] " + n.title();
            if (font.width(titleLine) > noticePanelW - 14) {
                titleLine = font.plainSubstrByWidth(titleLine, noticePanelW - 20) + "..";
            }
            g.drawString(font, titleLine, noticePanelX + 8, curY + 6, 0xFFF2ECEE, false);
            int ly = curY + 18;
            for (var line : bodyLines) {
                g.drawString(font, line, noticePanelX + 8, ly, 0xFFB8AFB3, false);
                ly += 10;
            }
            curY += cardH + 6;
        }
    }

    private void renderDlcBar(GuiGraphics g, Font font, FibThemeConfig theme) {
        int x = marginX;
        int y = classicToggleY + (classicToggleH - font.lineHeight) / 2 + 1;
        List<FibThemeConfig.DlcBadge> badges = theme.getDlcBadges();
        if (badges.isEmpty()) {
            String empty = Component.translatable("fibvisuals.menu.dlc_empty").getString();
            int avail = Math.max(0, dlcBarMaxX - x);
            if (avail < 40) return;
            if (font.width(empty) > avail) {
                empty = font.plainSubstrByWidth(empty, Math.max(16, avail - 8)) + "..";
            }
            g.drawString(font, empty, x, y, 0xFF8C8286, false);
            return;
        }
        for (FibThemeConfig.DlcBadge b : badges) {
            String text = b.name() + " v" + b.version();
            int bw = font.width(text) + 12;
            if (x + bw > dlcBarMaxX) {
                break;
            }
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
            if (FibThemeConfig.get().isEnable3dMenuScene()
                    && MenuSceneRenderer.get().handleClick(minecraft, mouseX, mouseY)) {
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
