package io.minepilot.mod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.nio.file.Path;
import java.util.Locale;

/**
 * MinePilot AI — Universal Client-Side AI Teammate Mod for NeoForge 1.21.1.
 *
 * Splits real-time survival intelligence (20-TPS reflexes + 16 autonomous FSM tasks
 * over Baritone) from high-level LLM reasoning (Claude Code, Codex, DeepSeek,
 * Gemini, Antigravity, Ollama, etc.) via a local HTTP JSON bridge.
 */
@Mod(value = "minepilot", dist = Dist.CLIENT)
public final class MinePilotMod {

    private final BotState state;
    private final ReflexEngine reflexes;
    private final TaskEngine tasks;
    private final HttpBridgeServer bridge;

    public MinePilotMod() {
        Path gameDir = Minecraft.getInstance().gameDirectory.toPath();
        BotConfig config = BotConfig.load(gameDir);
        this.state = new BotState(config);
        this.reflexes = new ReflexEngine(state);
        this.tasks = new TaskEngine(state, reflexes);
        this.bridge = new HttpBridgeServer(state, tasks, reflexes);

        NeoForge.EVENT_BUS.register(this);
        this.bridge.start();
    }

    @SubscribeEvent
    public void onChat(ClientChatReceivedEvent event) {
        String msg = event.getMessage().getString();
        if (msg == null || msg.isEmpty()) return;

        synchronized (state.chatLog) {
            state.chatLog.add(new BotState.ChatEntry(state.chatSeq.incrementAndGet(), msg));
            if (state.chatLog.size() > 100) state.chatLog.remove(0);
        }

        // 0ms emergency stop-word guard (ignores bot's own chat messages)
        Minecraft mc = Minecraft.getInstance();
        String selfPrefix = mc.player != null ? "<" + mc.player.getName().getString().toLowerCase(Locale.ROOT) + ">" : "";
        String low = msg.toLowerCase(Locale.ROOT);
        if (!selfPrefix.isEmpty() && low.contains(selfPrefix)) return;

        for (String stopWord : state.config.stopWords) {
            if (low.contains(stopWord)) {
                mc.execute(() -> state.stopAll(mc, "stopped by chat"));
                return;
            }
        }
    }

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        state.tickCounter++;
        if (mc.options.pauseOnLostFocus) mc.options.pauseOnLostFocus = false;

        LocalPlayer p = mc.player;
        ClientLevel lvl = mc.level;
        MultiPlayerGameMode gm = mc.gameMode;

        if (state.tickCounter % 2 == 0) {
            state.updateCachedSnapshot(mc);
        }

        if (p == null || lvl == null || gm == null) {
            state.baritoneConfigured = false;
            state.baseInitialized = false;
            state.basePos = null;
            return;
        }

        if (!state.baritoneConfigured) state.configureBaritoneSafe();
        if (!state.baseInitialized) {
            state.basePos = p.blockPosition();
            state.baseInitialized = true;
        }

        if (reflexes.tick(mc, p, lvl, gm)) {
            return;
        }

        tasks.tick(mc, p, lvl, gm);
    }
}
