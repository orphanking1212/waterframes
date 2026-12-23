package dev.jellywater.client;

import dev.jellywater.jellyfin.Account;
import dev.jellywater.jellyfin.JellyfinClient;
import dev.jellywater.jellyfin.JellyfinException;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.List;

/** The one screen of the add-on: connect with a code, then link frames and choose where to play. */
public final class JellywaterScreen extends Screen {
    private static final int WIDTH = 240;
    private static final int ROWS = 4;
    private static final int WHITE = 0xFFFFFF, GRAY = 0xA0A0A0, GREEN = 0x7CE38B, RED = 0xFF8080;
    private static final int POLL_TICKS = 60;

    // THE FRAME LOOKED AT WHEN THE SCREEN OPENED; THE MOUSE MOVES NO CAMERA AFTERWARDS
    private final BlockPos looked = FrameControl.looking();
    private EditBox address;
    private EditBox name;
    private Component notice;
    private int page;
    private boolean busy;

    // A SIGN-IN UNDER WAY
    private JellyfinClient.Server server;
    private JellyfinClient.Code code;
    private int poll;

    public JellywaterScreen() { super(Component.translatable("jellywater.title")); }

    @Override public boolean isPauseScreen() { return false; }

    @Override
    protected void init() {
        final int left = (this.width - WIDTH) / 2;
        int y = this.top();
        final Account account = Jellywater.store().account();

        if (account == null && this.code == null) {
            final String typed = this.address == null ? Jellywater.store().address() : this.address.getValue();
            this.address = new EditBox(this.font, left, y + 54, WIDTH, 20, Component.translatable("jellywater.address"));
            this.address.setMaxLength(200);
            this.address.setHint(Component.translatable("jellywater.address.hint"));
            this.address.setValue(typed);
            this.addRenderableWidget(this.address);
            this.setInitialFocus(this.address);
            final Button connect = this.button("jellywater.connect", left, y + 80, WIDTH, this::start);
            connect.active = !this.busy;
        } else if (account == null) {
            this.button("jellywater.cancel", left, y + 120, WIDTH, () -> {
                this.code = null;
                this.rebuildWidgets();
            });
        } else {
            y += 34;
            if (this.looked != null) {
                final String typed = this.name == null ? this.knownName() : this.name.getValue();
                this.name = new EditBox(this.font, left, y, WIDTH - 104, 20, Component.translatable("jellywater.frame.name"));
                this.name.setMaxLength(30);
                this.name.setValue(typed);
                this.addRenderableWidget(this.name);
                this.button("jellywater.frame.link", left + WIDTH - 100, y, 100, this::link);
            }
            y += 38;
            final List<Store.Frame> frames = this.frames();
            this.page = Math.clamp(this.page, 0, Math.max(0, (frames.size() - 1) / ROWS));
            for (int i = this.page * ROWS; i < Math.min(frames.size(), (this.page + 1) * ROWS); i++) {
                final Store.Frame frame = frames.get(i);
                final boolean chosen = frame.equals(Jellywater.store().current());
                final Button choose = Button.builder(Component.literal((chosen ? "> " : "") + frame.name()), b -> {
                    Jellywater.store().choose(frame);
                    this.rebuildWidgets();
                }).bounds(left, y, WIDTH - 64, 20).build();
                choose.active = !chosen;
                this.addRenderableWidget(choose);
                this.button("jellywater.frame.remove", left + WIDTH - 60, y, 60, () -> {
                    Jellywater.store().unlink(frame);
                    this.rebuildWidgets();
                });
                y += 22;
            }
            if (frames.size() > ROWS) this.button("jellywater.frame.more", left, y, WIDTH, () -> {
                this.page = (this.page + 1) * ROWS < this.frames().size() ? this.page + 1 : 0;
                this.rebuildWidgets();
            });
            final int bottom = this.top() + 186;
            this.button("jellywater.disconnect", left, bottom, WIDTH / 2 - 2, () -> {
                Jellywater.signOut();
                this.notice = null;
                this.rebuildWidgets();
            });
            this.button("jellywater.done", left + WIDTH / 2 + 2, bottom, WIDTH / 2 - 2, this::onClose);
        }
    }

    private int top() { return Math.max(8, this.height / 2 - 104); }

    private Button button(final String key, final int x, final int y, final int width, final Runnable action) {
        return this.addRenderableWidget(Button.builder(Component.translatable(key), b -> action.run()).bounds(x, y, width, 20).build());
    }

    private List<Store.Frame> frames() {
        final String world = FrameControl.world();
        return world == null ? List.of() : Jellywater.store().frames(world);
    }

    private String knownName() {
        for (final Store.Frame frame: this.frames()) if (frame.at(FrameControl.frame(frame.name(), this.looked))) return frame.name();
        return Component.translatable("jellywater.frame.default", this.frames().size() + 1).getString();
    }

    private void link() {
        final String typed = this.name.getValue().strip();
        if (typed.isEmpty() || this.looked == null) return;
        Jellywater.store().link(FrameControl.frame(typed, this.looked));
        this.notice = Component.translatable("jellywater.frame.linked", typed);
        this.rebuildWidgets();
    }

    // SIGNING IN. EVERY ANSWER COMES BACK TO THE GAME THREAD, AND COUNTS ONLY WHILE THIS SCREEN IS OPEN

    private void start() {
        final String typed = this.address.getValue();
        if (this.busy || typed.isBlank()) return;
        this.busy = true;
        this.notice = Component.translatable("jellywater.looking");
        this.rebuildWidgets();
        Jellywater.work(() -> {
            try {
                final JellyfinClient.Server found = JellyfinClient.find(Jellywater.device(), typed);
                final JellyfinClient.Code started = JellyfinClient.startCode(Jellywater.device(), found);
                this.back(() -> {
                    this.server = found;
                    this.code = started;
                    this.poll = 0;
                    this.notice = null;
                });
            } catch (final JellyfinException e) {
                this.back(() -> this.notice = Component.literal(e.getMessage()));
            }
        });
    }

    private void back(final Runnable change) {
        this.minecraft.execute(() -> {
            this.busy = false;
            if (this.minecraft.screen != this) return;
            change.run();
            this.rebuildWidgets();
        });
    }

    @Override
    public void tick() {
        if (this.code == null || this.busy || ++this.poll < POLL_TICKS) return;
        this.poll = 0;
        this.busy = true;
        final JellyfinClient.Server server = this.server;
        final JellyfinClient.Code asked = this.code;
        Jellywater.work(() -> {
            try {
                final Account account = JellyfinClient.pollCode(Jellywater.device(), server, asked);
                if (account == null) {
                    this.minecraft.execute(() -> this.busy = false);
                    return;
                }
                this.back(() -> {
                    if (this.code != asked) return;
                    this.code = null;
                    Jellywater.signIn(account);
                });
            } catch (final JellyfinException e) {
                // A NETWORK HICCUP IS WORTH ANOTHER TRY, A REFUSED CODE IS NOT
                if (e.status() == 0) this.minecraft.execute(() -> this.busy = false);
                else this.back(() -> {
                    if (this.code != asked) return;
                    this.code = null;
                    this.notice = Component.translatable("jellywater.code.expired");
                });
            }
        });
    }

    @Override
    public void render(final GuiGraphics graphics, final int mouseX, final int mouseY, final float delta) {
        super.render(graphics, mouseX, mouseY, delta);
        final int middle = this.width / 2, left = (this.width - WIDTH) / 2, y = this.top();
        graphics.drawCenteredString(this.font, this.title, middle, y, WHITE);
        final Account account = Jellywater.store().account();

        if (account == null && this.code == null) {
            graphics.drawWordWrap(this.font, Component.translatable("jellywater.intro"), left, y + 18, WIDTH, GRAY);
            if (this.notice != null) graphics.drawWordWrap(this.font, this.notice, left, y + 108, WIDTH, this.busy ? GRAY : RED);
        } else if (account == null) {
            graphics.drawWordWrap(this.font, Component.translatable("jellywater.code.how", this.server.name()), left, y + 20, WIDTH, GRAY);
            graphics.pose().pushPose();
            graphics.pose().translate(middle, y + 72, 0);
            graphics.pose().scale(3, 3, 1);
            graphics.drawCenteredString(this.font, this.code.code(), 0, 0, WHITE);
            graphics.pose().popPose();
        } else {
            final boolean online = Jellywater.online();
            graphics.drawCenteredString(this.font, Component.translatable(online ? "jellywater.online" : "jellywater.offline", account.userName(), account.serverName()), middle, y + 14, online ? GREEN : GRAY);
            if (this.looked == null) graphics.drawWordWrap(this.font, Component.translatable("jellywater.frame.look"), left, y + 36, WIDTH, GRAY);
            graphics.drawString(this.font, this.notice != null ? this.notice : Component.translatable(this.frames().isEmpty() ? "jellywater.frame.none" : "jellywater.frame.choose"), left, y + 60, GRAY);
        }
    }
}
