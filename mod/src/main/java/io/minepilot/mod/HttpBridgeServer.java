package io.minepilot.mod;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalNear;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/**
 * Local HTTP JSON bridge exposing MinePilot to MCP servers, LLM runners, and CLI tools.
 * Binds to 127.0.0.1:25590 by default with optional Bearer/query token authentication.
 */
public final class HttpBridgeServer {

    private final BotState state;
    private final TaskEngine tasks;
    private final ReflexEngine reflexes;
    private HttpServer server;

    public HttpBridgeServer(BotState state, TaskEngine tasks, ReflexEngine reflexes) {
        this.state = state;
        this.tasks = tasks;
        this.reflexes = reflexes;
    }

    public void start() {
        try {
            server = HttpServer.create(new InetSocketAddress(state.config.host, state.config.port), 0);
            server.createContext("/health", this::handleHealth);
            server.createContext("/status", this::handleStatus);
            server.createContext("/blocks", this::handleBlocks);
            server.createContext("/connect", this::handleConnect);
            server.createContext("/chat", this::handleChat);
            server.createContext("/task", this::handleTask);
            server.createContext("/cmd", this::handleCmd);
            server.createContext("/baritone", this::handleBaritone);
            server.setExecutor(Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "MinePilot-HTTP");
                t.setDaemon(true);
                return t;
            }));
            server.start();
            System.out.println("[MinePilot] v" + BotConfig.VERSION + " HTTP bridge listening on http://"
                    + state.config.host + ":" + state.config.port);
        } catch (IOException e) {
            System.err.println("[MinePilot] Failed to start HTTP bridge: " + e.getMessage());
        }
    }

    private boolean authorized(HttpExchange ex) throws IOException {
        String expected = state.config.authToken;
        if (expected == null || expected.isEmpty()) return true;
        String authHeader = ex.getRequestHeaders().getFirst("Authorization");
        if (authHeader != null && authHeader.equals("Bearer " + expected)) return true;
        Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
        if (expected.equals(q.get("token"))) return true;
        respond(ex, 401, "{\"error\":\"unauthorized\"}");
        return false;
    }

    private void handleHealth(HttpExchange ex) throws IOException {
        respond(ex, 200, "{\"ok\":true,\"mod\":\"minepilot\",\"version\":" + BotState.q(BotConfig.VERSION) + "}");
    }

    private void handleStatus(HttpExchange ex) throws IOException {
        if (!authorized(ex)) return;
        respond(ex, 200, state.cachedStatusJson);
    }

    private void handleTask(HttpExchange ex) throws IOException {
        if (!authorized(ex)) return;
        Map<String, String> p = parseQuery(ex.getRequestURI().getRawQuery());
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (!body.isEmpty() && body.contains("=")) p.putAll(parseQuery(body));
        String type = p.getOrDefault("type", "IDLE").toUpperCase(Locale.ROOT);

        Minecraft.getInstance().execute(() -> {
            Minecraft mc = Minecraft.getInstance();
            LocalPlayer pl = mc.player;
            if (pl == null) return;
            state.stopAll(mc, "starting " + type);
            switch (type) {
                case "CHOP_WOOD", "TASK_CHOP_WOOD" -> {
                    state.taskTarget = p.getOrDefault("wood", "all");
                    state.taskGoal = parseInt(p.get("count"), 64);
                    state.taskStartCount = InventoryHelper.countMatchingLogs(pl, state.taskTarget);
                    state.taskMode = BotState.TaskMode.CHOP_WOOD;
                    state.taskStatus = "chopping " + state.taskTarget + " (goal " + state.taskGoal + ")";
                }
                case "MINE_ORE", "TASK_MINE_ORE" -> {
                    state.taskTarget = p.getOrDefault("ore", "iron_ore").toLowerCase(Locale.ROOT);
                    state.taskGoal = parseInt(p.get("count"), 20);
                    state.taskStartCount = InventoryHelper.countItem(pl, WorldHelper.oreDropItem(state.taskTarget));
                    state.blacklistedBlocks.clear();
                    state.ignoredDropIds.clear();
                    state.taskMode = BotState.TaskMode.MINE_ORE;
                    state.taskStatus = "mining " + state.taskTarget + " (goal " + state.taskGoal + ")";
                }
                case "QUARRY", "TASK_QUARRY" -> {
                    int size = parseInt(p.get("size"), 5);
                    int half = size / 2;
                    int cx = parseInt(p.get("cx"), pl.blockPosition().getX());
                    int cz = parseInt(p.get("cz"), pl.blockPosition().getZ());
                    state.qMinX = parseInt(p.get("x1"), cx - half);
                    state.qMaxX = parseInt(p.get("x2"), cx + half);
                    state.qMinZ = parseInt(p.get("z1"), cz - half);
                    state.qMaxZ = parseInt(p.get("z2"), cz + half);
                    state.qTopY = parseInt(p.get("topY"), pl.blockPosition().getY() - 1);
                    state.qBotY = parseInt(p.get("botY"), -54);
                    state.qCurY = state.qTopY;
                    state.qTorchLastY = state.qTopY;
                    state.qActive = true;
                    state.blacklistedBlocks.clear();
                    state.taskTarget = size + "x" + size + " to Y=" + state.qBotY;
                    state.taskGoal = Math.max(1, state.qTopY - state.qBotY);
                    state.taskMode = BotState.TaskMode.QUARRY;
                    state.taskStatus = "quarry " + state.qMinX + ".." + state.qMaxX + "," + state.qMinZ + ".." + state.qMaxZ
                            + " Y=" + state.qTopY + ".." + state.qBotY;
                }
                case "HUNT", "TASK_HUNT" -> {
                    state.taskTarget = p.getOrDefault("mob", "animals");
                    state.taskGoal = parseInt(p.get("count"), 16);
                    state.taskStartCount = InventoryHelper.countRawMeat(pl);
                    state.ignoredDropIds.clear();
                    state.taskMode = BotState.TaskMode.HUNT;
                    state.taskStatus = "hunting food (goal " + state.taskGoal + ")";
                }
                case "DEPOSIT", "TASK_DEPOSIT" -> tasks.startDepositInternal(p.getOrDefault("item", "all"), BotState.TaskMode.IDLE);
                case "LOOT_FURNACE", "TASK_LOOT_FURNACE" -> {
                    state.containerStage = 0;
                    state.containerWait = 0;
                    state.visitedContainers.clear();
                    state.activeContainerPos = null;
                    state.taskMode = BotState.TaskMode.LOOT_FURNACE;
                    state.taskStatus = "looting nearby furnaces";
                }
                case "SMELT", "TASK_SMELT" -> {
                    state.containerFilter = p.getOrDefault("item", "raw_iron").toLowerCase(Locale.ROOT);
                    state.containerStage = 0;
                    state.containerWait = 0;
                    state.visitedContainers.clear();
                    state.activeContainerPos = null;
                    state.taskMode = BotState.TaskMode.SMELT;
                    state.taskStatus = "smelting " + state.containerFilter;
                }
                case "SLEEP", "TASK_SLEEP" -> {
                    state.taskMode = BotState.TaskMode.SLEEP;
                    state.taskStatus = "going to sleep";
                }
                case "GUARD", "TASK_GUARD" -> {
                    state.targetPlayerName = p.getOrDefault("player", "");
                    state.taskTarget = state.targetPlayerName;
                    state.taskMode = BotState.TaskMode.GUARD;
                    state.taskStatus = "guarding " + state.targetPlayerName;
                }
                case "PVP", "TASK_PVP" -> {
                    state.targetPlayerName = p.getOrDefault("player", "");
                    state.taskTarget = state.targetPlayerName;
                    state.taskMode = BotState.TaskMode.PVP;
                    state.taskStatus = "sparring " + state.targetPlayerName;
                }
                case "CRAFT", "TASK_CRAFT" -> tasks.startCraftInternal(
                        p.getOrDefault("item", "wooden_axe"),
                        parseInt(p.get("count"), 1),
                        BotState.TaskMode.IDLE);
                case "GOTO", "TASK_GOTO" -> {
                    int x = parseInt(p.get("x"), pl.blockPosition().getX());
                    int y = parseInt(p.get("y"), pl.blockPosition().getY());
                    int z = parseInt(p.get("z"), pl.blockPosition().getZ());
                    state.gotoTargetPos = new BlockPos(x, y, z);
                    state.gotoAllowPlace = Boolean.parseBoolean(p.getOrDefault("place", "false"));
                    BaritoneAPI.getSettings().allowBreak.value = false;
                    BaritoneAPI.getSettings().allowPlace.value = state.gotoAllowPlace && !pl.isInWater();
                    state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.gotoTargetPos, 2));
                    state.taskMode = BotState.TaskMode.GOTO;
                    state.taskTarget = x + "," + y + "," + z;
                    state.taskStatus = "going to " + state.taskTarget;
                }
                case "FOLLOW", "TASK_FOLLOW" -> {
                    state.targetPlayerName = p.getOrDefault("player", "");
                    BaritoneAPI.getSettings().allowBreak.value = false;
                    state.baritone().getCommandManager().execute("follow player " + state.targetPlayerName);
                    state.taskMode = BotState.TaskMode.FOLLOW;
                    state.taskTarget = state.targetPlayerName;
                    state.taskStatus = "following " + state.targetPlayerName;
                }
                case "DROP", "TASK_DROP" -> {
                    state.dropFilter = p.getOrDefault("item", "all").toLowerCase(Locale.ROOT);
                    state.dropPlayer = p.getOrDefault("player", "");
                    state.taskMode = BotState.TaskMode.DROP;
                    state.taskStatus = "dropping " + state.dropFilter;
                }
                case "RETURN_BASE" -> {
                    BaritoneAPI.getSettings().allowBreak.value = false;
                    BaritoneAPI.getSettings().allowPlace.value = !pl.isInWater();
                    if (state.basePos != null) state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.basePos, 2));
                    state.taskMode = BotState.TaskMode.RETURN_BASE;
                    state.taskStatus = "returning to base";
                }
                case "IDLE" -> state.stopAll(mc, "idle");
            }
        });
        respond(ex, 200, "{\"ok\":true,\"task\":" + BotState.q(type) + "}");
    }

    private void handleBlocks(HttpExchange ex) throws IOException {
        if (!authorized(ex)) return;
        Map<String, String> params = parseQuery(ex.getRequestURI().getRawQuery());
        int r = Math.min(32, Math.max(1, parseInt(params.get("r"), 16)));
        int limit = Math.min(200, Math.max(10, parseInt(params.get("limit"), 80)));
        String filter = params.getOrDefault("filter", "").toLowerCase(Locale.ROOT);
        CompletableFuture<String> fut = new CompletableFuture<>();
        Minecraft.getInstance().execute(() -> {
            LocalPlayer p = Minecraft.getInstance().player;
            ClientLevel lvl = Minecraft.getInstance().level;
            if (p == null || lvl == null) { fut.complete("{\"blocks\":[]}"); return; }
            BlockPos o = p.blockPosition();
            List<String> items = new ArrayList<>();
            for (int dy = -Math.min(12, r); dy <= Math.min(12, r) && items.size() < limit; dy++) {
                for (int dx = -r; dx <= r && items.size() < limit; dx++) {
                    for (int dz = -r; dz <= r && items.size() < limit; dz++) {
                        BlockPos bp = o.offset(dx, dy, dz);
                        BlockState st = lvl.getBlockState(bp);
                        if (st.isAir()) continue;
                        String id = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
                        if (!filter.isEmpty() && !id.contains(filter)) continue;
                        items.add(String.format(Locale.ROOT, "{\"pos\":[%d,%d,%d],\"id\":%s,\"d\":%.1f}",
                                bp.getX(), bp.getY(), bp.getZ(), BotState.q(id), Math.sqrt(dx * dx + dy * dy + dz * dz)));
                    }
                }
            }
            fut.complete("{\"blocks\":[" + String.join(",", items) + "]}");
        });
        try { respond(ex, 200, fut.get(4, TimeUnit.SECONDS)); }
        catch (Exception e) { respond(ex, 500, "{\"error\":" + BotState.q(e.toString()) + "}"); }
    }

    private void handleConnect(HttpExchange ex) throws IOException {
        if (!authorized(ex)) return;
        Map<String, String> params = parseQuery(ex.getRequestURI().getRawQuery());
        String host = params.getOrDefault("host", "");
        int port = parseInt(params.get("port"), 25565);
        Minecraft.getInstance().execute(() -> {
            Minecraft mc = Minecraft.getInstance();
            String addrStr = host.contains(":") && !host.startsWith("[") ? "[" + host + "]:" + port : host + ":" + port;
            ConnectScreen.startConnecting(mc.screen, mc, ServerAddress.parseString(addrStr),
                    new ServerData("MinePilotServer", addrStr, ServerData.Type.OTHER), false, null);
        });
        respond(ex, 200, "{\"connecting\":" + BotState.q(host + ":" + port) + "}");
    }

    private void handleChat(HttpExchange ex) throws IOException {
        if (!authorized(ex)) return;
        String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim();
        int maxLen = state.config.chatMaxLength;
        String msg = raw.length() > maxLen ? raw.substring(0, maxLen - 3) + "..." : raw;
        Minecraft.getInstance().execute(() -> {
            LocalPlayer p = Minecraft.getInstance().player;
            if (p != null && p.connection != null && !msg.isEmpty()) {
                if (msg.startsWith("/")) p.connection.sendCommand(msg.substring(1));
                else p.connection.sendChat(msg);
            }
        });
        respond(ex, 200, "{\"sent\":" + BotState.q(msg) + "}");
    }

    private void handleCmd(HttpExchange ex) throws IOException {
        if (!authorized(ex)) return;
        Map<String, String> p = parseQuery(ex.getRequestURI().getRawQuery());
        String action = p.getOrDefault("action", "idle").toLowerCase(Locale.ROOT);
        Minecraft.getInstance().execute(() -> {
            Minecraft mc = Minecraft.getInstance();
            LocalPlayer pl = mc.player;
            MultiPlayerGameMode gm = mc.gameMode;
            if (pl == null || gm == null) return;
            switch (action) {
                case "idle", "stop" -> state.stopAll(mc, "idle");
                case "set_base" -> {
                    if (p.containsKey("x") && p.containsKey("y") && p.containsKey("z")) {
                        state.basePos = new BlockPos(parseInt(p.get("x"), 0), parseInt(p.get("y"), 64), parseInt(p.get("z"), 0));
                    } else {
                        state.basePos = pl.blockPosition();
                    }
                    state.baseInitialized = true;
                }
                case "set_bed" -> {
                    if (p.containsKey("x") && p.containsKey("y") && p.containsKey("z")) {
                        state.ownBedPos = new BlockPos(parseInt(p.get("x"), 0), parseInt(p.get("y"), 64), parseInt(p.get("z"), 0));
                    } else {
                        state.ownBedPos = pl.blockPosition();
                    }
                    state.basePos = state.ownBedPos;
                    state.baseInitialized = true;
                }
                case "interact" -> {
                    BlockPos bp = new BlockPos(parseInt(p.get("x"), 0), parseInt(p.get("y"), 64), parseInt(p.get("z"), 0));
                    if (BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(bp).getBlock()).getPath().endsWith("_bed")) {
                        state.basePos = bp;
                        state.ownBedPos = bp;
                    }
                    WorldHelper.lookAt(pl, Vec3.atCenterOf(bp));
                    gm.useItemOn(pl, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(bp), Direction.UP, bp, false));
                    pl.swing(InteractionHand.MAIN_HAND);
                }
                case "sleep" -> reflexes.trySleepNearby(pl, mc.level, gm);
                case "wake", "leave_bed" -> {
                    if (pl.isSleeping() && pl.connection != null) {
                        pl.connection.send(new ServerboundPlayerCommandPacket(pl, ServerboundPlayerCommandPacket.Action.STOP_SLEEPING));
                        pl.stopSleeping();
                        mc.setScreen(null);
                    }
                }
                case "respawn" -> pl.respawn();
            }
        });
        respond(ex, 200, "{\"ok\":true,\"action\":" + BotState.q(action) + "}");
    }

    private void handleBaritone(HttpExchange ex) throws IOException {
        if (!authorized(ex)) return;
        String cmd = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim();
        Minecraft.getInstance().execute(() -> {
            try { state.baritone().getCommandManager().execute(cmd); }
            catch (Throwable t) { System.err.println("[MinePilot] Baritone cmd err: " + t); }
        });
        respond(ex, 200, "{\"ok\":true,\"cmd\":" + BotState.q(cmd) + "}");
    }

    private static int parseInt(String s, int fallback) {
        if (s == null) return fallback;
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return fallback; }
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<>();
        if (q == null || q.isEmpty()) return m;
        for (String pair : q.split("&")) {
            int i = pair.indexOf('=');
            if (i > 0) {
                m.put(URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8),
                      URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
            }
        }
        return m;
    }

    private static void respond(HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(b); }
    }
}
