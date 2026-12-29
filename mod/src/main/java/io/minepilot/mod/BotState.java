package io.minepilot.mod;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.pathing.goals.Goal;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared thread-safe state container for MinePilot's 20-TPS reflexes, FSM tasks,
 * chat log, Baritone bindings, and non-blocking HTTP JSON snapshot.
 */
public final class BotState {

    public enum TaskMode {
        IDLE, CHOP_WOOD, MINE_ORE, QUARRY, HUNT, CRAFT,
        DEPOSIT, LOOT_FURNACE, SMELT, SLEEP, GUARD, PVP,
        GOTO, FOLLOW, DROP, RETURN_BASE
    }

    public static final class ChatEntry {
        public final int seq;
        public final String text;
        public ChatEntry(int seq, String text) {
            this.seq = seq;
            this.text = text;
        }
    }

    public final BotConfig config;
    public final List<ChatEntry> chatLog = Collections.synchronizedList(new ArrayList<>());
    public final AtomicInteger chatSeq = new AtomicInteger(0);
    public final Random rng = new Random();

    public volatile String cachedStatusJson =
            "{\"inGame\":false,\"version\":\"" + BotConfig.VERSION + "\",\"screen\":\"Starting\",\"task\":{\"mode\":\"IDLE\",\"status\":\"booting\"}}";

    // Active FSM state
    public volatile TaskMode taskMode = TaskMode.IDLE;
    public volatile String taskTarget = "";
    public volatile String taskStatus = "ready";
    public volatile String reflexWarning = "";
    public volatile String lastEvent = "";
    public volatile int lastEventSeq = 0;
    public volatile int taskGoal = 0;
    public volatile int taskStartCount = 0;

    // World-aware base & personal bed coordinates
    public volatile BlockPos basePos = null;
    public volatile BlockPos ownBedPos = null;
    public boolean baseInitialized = false;

    // Reflex & survival internals
    public boolean baritoneConfigured = false;
    public int tickCounter = 0;
    public int eatTicks = 0;
    public int attackCooldown = 0;
    public int fleeTicks = 0;
    public boolean nightRetreating = false;
    public float lastKnownHealth = 20.0f;
    public int playerHitCooldown = 0;
    public int doorCloseCooldown = 0;
    public Goal savedGoalBeforeReflex = null;
    public boolean savedAllowBreak = false;
    public boolean savedAllowPlace = false;

    // Wood / Ore / Quarry shared state
    public BlockPos activeBlock = null;
    public BlockPos activeDigBlock = null;
    public int digTicks = 0;
    public int approachTicks = 0;
    public int returnRetryTicks = 0;
    public final Set<BlockPos> blacklistedBlocks = new HashSet<>();
    public final Set<Integer> ignoredDropIds = new HashSet<>();
    public int activeDropId = -1;
    public int dropChaseTicks = 0;
    public BlockPos exploreGoal = null;
    public int exploreTicks = 0;
    public BlockPos replantPos = null;

    // Quarry state
    public int qMinX, qMaxX, qMinZ, qMaxZ, qTopY, qBotY, qCurY;
    public boolean qActive = false;
    public int qTorchLastY = Integer.MAX_VALUE;

    // Craft state
    public String craftItem = "";
    public int craftCount = 1;
    public int craftStage = 0;
    public int craftWait = 0;
    public BlockPos placedTablePos = null;
    public TaskMode resumeAfterCraft = TaskMode.IDLE;

    // Chest / Furnace GUI state
    public String containerFilter = "all";
    public int containerStage = 0;
    public int containerWait = 0;
    public final Set<BlockPos> visitedContainers = new HashSet<>();
    public BlockPos activeContainerPos = null;
    public TaskMode resumeAfterDeposit = TaskMode.IDLE;

    // Drop / Follow / Guard / PvP / Goto state
    public String dropFilter = "all";
    public String dropPlayer = "";
    public int dropCooldown = 0;
    public String targetPlayerName = "";
    public int gotoRetryTicks = 0;
    public BlockPos gotoTargetPos = null;
    public boolean gotoAllowPlace = false;

    public BotState(BotConfig config) {
        this.config = config;
    }

    public IBaritone baritone() {
        return BaritoneAPI.getProvider().getPrimaryBaritone();
    }

    public void configureBaritoneSafe() {
        try {
            Settings s = BaritoneAPI.getSettings();
            s.assumeWalkOnWater.value = false;
            s.allowWaterBucketFall.value = false;
            s.walkOnWaterOnePenalty.value = 25.0;
            s.allowSprint.value = true;
            s.autoTool.value = true;
            s.allowInventory.value = true;
            s.allowParkour.value = true;
            s.allowParkourAscend.value = true;
            s.allowParkourPlace.value = false;
            s.allowBreak.value = false;
            s.allowPlace.value = false;
            s.allowDownward.value = false;
            s.avoidance.value = true;
            s.mobAvoidanceCoefficient.value = 2.0;
            s.mobAvoidanceRadius.value = 10;
            s.mineScanDroppedItems.value = true;
            s.chatControl.value = false;
            s.chatDebug.value = false;
            // Never place WATER in blocksToAvoid (causes Open set size: 0 on islands/rivers)
            s.blocksToAvoid.value = new ArrayList<>(Arrays.asList(
                    Blocks.LAVA, Blocks.FIRE, Blocks.SOUL_FIRE,
                    Blocks.MAGMA_BLOCK, Blocks.SWEET_BERRY_BUSH, Blocks.CACTUS
            ));
            s.blocksToDisallowBreaking.value = new ArrayList<>(Arrays.asList(
                    Blocks.CHEST, Blocks.TRAPPED_CHEST, Blocks.BARREL, Blocks.FURNACE, Blocks.BLAST_FURNACE,
                    Blocks.SMOKER, Blocks.CRAFTING_TABLE, Blocks.WHITE_BED, Blocks.RED_BED,
                    Blocks.ORANGE_BED, Blocks.BLUE_BED, Blocks.BLACK_BED, Blocks.GREEN_BED,
                    Blocks.OAK_DOOR, Blocks.BIRCH_DOOR, Blocks.SPRUCE_DOOR, Blocks.DARK_OAK_DOOR,
                    Blocks.OAK_PLANKS, Blocks.BIRCH_PLANKS, Blocks.SPRUCE_PLANKS,
                    Blocks.COBBLESTONE, Blocks.GLASS, Blocks.GLASS_PANE, Blocks.TORCH, Blocks.WALL_TORCH
            ));
            baritoneConfigured = true;
            System.out.println("[MinePilot] Baritone safe survival settings applied!");
        } catch (Throwable t) {
            System.err.println("[MinePilot] Baritone settings err: " + t);
        }
    }

    public void cancelBaritone() {
        try {
            baritone().getPathingBehavior().cancelEverything();
        } catch (Throwable ignored) {}
    }

    public boolean isBaritoneBusy() {
        try {
            return baritone().getPathingBehavior().isPathing()
                    || baritone().getCustomGoalProcess().isActive();
        } catch (Throwable t) {
            return false;
        }
    }

    public void saveBaritoneBeforeReflex() {
        try {
            Goal g = baritone().getPathingBehavior().getGoal();
            if (g != null && savedGoalBeforeReflex == null) {
                savedGoalBeforeReflex = g;
                savedAllowBreak = BaritoneAPI.getSettings().allowBreak.value;
                savedAllowPlace = BaritoneAPI.getSettings().allowPlace.value;
            }
        } catch (Throwable ignored) {}
    }

    public void resumeBaritoneAfterReflex(LocalPlayer p) {
        if (savedGoalBeforeReflex != null) {
            try {
                Goal g = savedGoalBeforeReflex;
                savedGoalBeforeReflex = null;
                BaritoneAPI.getSettings().allowBreak.value = savedAllowBreak;
                // Never re-enable allowPlace while submerged in water (prevents MovementPillar deadlock)
                BaritoneAPI.getSettings().allowPlace.value = savedAllowPlace && (p == null || !p.isInWater());
                baritone().getCustomGoalProcess().setGoalAndPath(g);
            } catch (Throwable ignored) {}
        }
    }

    public String getBaritoneSummary() {
        try {
            var pb = baritone().getPathingBehavior();
            boolean pathing = pb.isPathing();
            var g = pb.getGoal();
            return (pathing ? "pathing:" : "idle:") + (g == null ? "none" : g.toString());
        } catch (Throwable t) {
            return "unavailable";
        }
    }

    public void emitEvent(String evt) {
        lastEvent = evt;
        lastEventSeq++;
    }

    public void stopAll(Minecraft mc, String reason) {
        taskMode = TaskMode.IDLE;
        taskStatus = reason;
        activeBlock = null;
        activeDigBlock = null;
        exploreGoal = null;
        replantPos = null;
        qActive = false;
        approachTicks = 0;
        returnRetryTicks = 0;
        gotoRetryTicks = 0;
        nightRetreating = false;
        reflexWarning = "";
        savedGoalBeforeReflex = null;
        eatTicks = 0;
        fleeTicks = 0;
        cancelBaritone();
        if (mc.gameMode != null) mc.gameMode.stopDestroyBlock();
        if (mc.player != null && mc.player.containerMenu != mc.player.inventoryMenu) {
            mc.player.closeContainer();
        }
        releaseKeys(mc);
    }

    public void releaseMoveKeys(Minecraft mc) {
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keySprint.setDown(false);
    }

    public void releaseKeys(Minecraft mc) {
        releaseMoveKeys(mc);
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
    }

    public void updateCachedSnapshot(Minecraft mc) {
        LocalPlayer p = mc.player;
        ClientLevel lvl = mc.level;
        StringBuilder sb = new StringBuilder(1200);
        sb.append("{\"inGame\":").append(p != null && lvl != null);
        sb.append(",\"version\":").append(q(BotConfig.VERSION));
        sb.append(",\"screen\":").append(q(mc.screen == null ? "" : mc.screen.getClass().getSimpleName()));
        sb.append(",\"reflex\":").append(q(reflexWarning));
        sb.append(",\"event\":{\"seq\":").append(lastEventSeq).append(",\"name\":").append(q(lastEvent)).append("}");
        sb.append(",\"task\":{\"mode\":").append(q(taskMode.name()))
                .append(",\"target\":").append(q(taskTarget))
                .append(",\"goal\":").append(taskGoal)
                .append(",\"status\":").append(q(taskStatus))
                .append(",\"baritone\":").append(q(getBaritoneSummary())).append("}");
        if (p != null && lvl != null) {
            long dt = lvl.getDayTime() % 24000L;
            sb.append(",\"name\":").append(q(p.getName().getString()));
            sb.append(String.format(Locale.ROOT, ",\"pos\":[%.2f,%.2f,%.2f]", p.getX(), p.getY(), p.getZ()));
            sb.append(String.format(Locale.ROOT, ",\"health\":%.1f,\"food\":%d,\"air\":%d,\"armor\":%d,\"inWater\":%s,\"sleeping\":%s,\"isNight\":%s",
                    p.getHealth(), p.getFoodData().getFoodLevel(), p.getAirSupply(), p.getArmorValue(),
                    p.isInWater(), p.isSleeping(), (dt >= 12500L && dt <= 23200L)));
            if (basePos != null) {
                sb.append(",\"base\":[").append(basePos.getX()).append(",").append(basePos.getY()).append(",").append(basePos.getZ()).append("]");
            }
            if (ownBedPos != null) {
                sb.append(",\"bed\":[").append(ownBedPos.getX()).append(",").append(ownBedPos.getY()).append(",").append(ownBedPos.getZ()).append("]");
            }
            sb.append(",\"inventory\":[");
            boolean first = true;
            Inventory inv = p.getInventory();
            for (int i = 0; i < 36; i++) {
                ItemStack st = inv.getItem(i);
                if (st.isEmpty()) continue;
                if (!first) sb.append(',');
                first = false;
                String id = BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
                sb.append("{\"slot\":").append(i).append(",\"id\":").append(q(id)).append(",\"count\":").append(st.getCount());
                if (st.isDamageableItem()) {
                    sb.append(",\"dmg\":").append(st.getDamageValue()).append(",\"maxDmg\":").append(st.getMaxDamage());
                }
                sb.append('}');
            }
            sb.append("],\"players\":[");
            first = true;
            for (Player pl : lvl.players()) {
                if (pl == p) continue;
                if (!first) sb.append(',');
                first = false;
                sb.append(String.format(Locale.ROOT, "{\"name\":%s,\"pos\":[%.1f,%.1f,%.1f],\"dist\":%.1f}",
                        q(pl.getName().getString()), pl.getX(), pl.getY(), pl.getZ(), pl.distanceTo(p)));
            }
            sb.append(']');
        }
        sb.append(",\"chat\":[");
        synchronized (chatLog) {
            int start = Math.max(0, chatLog.size() - 25);
            for (int i = start; i < chatLog.size(); i++) {
                if (i > start) sb.append(',');
                ChatEntry ce = chatLog.get(i);
                sb.append("{\"seq\":").append(ce.seq).append(",\"text\":").append(q(ce.text)).append('}');
            }
        }
        sb.append("]}");
        cachedStatusJson = sb.toString();
    }

    public static String q(String s) {
        if (s == null) return "\"\"";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "") + "\"";
    }
}
