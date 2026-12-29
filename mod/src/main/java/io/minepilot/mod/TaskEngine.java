package io.minepilot.mod;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalNear;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;

/**
 * High-level Finite State Machine (16 autonomous survival tasks).
 * Any LLM agent invokes a task with one HTTP/MCP call and gets woken up only when
 * the task completes, hits a blocker, or a player speaks in chat.
 */
public final class TaskEngine {

    private final BotState state;
    private final ReflexEngine reflexes;

    public TaskEngine(BotState state, ReflexEngine reflexes) {
        this.state = state;
        this.reflexes = reflexes;
    }

    public void tick(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        switch (state.taskMode) {
            case IDLE, FOLLOW -> {}
            case CHOP_WOOD -> tickChopWood(mc, p, lvl, gm);
            case MINE_ORE -> tickMineOre(mc, p, lvl, gm);
            case QUARRY -> tickQuarry(mc, p, lvl, gm);
            case HUNT -> tickHunt(mc, p, lvl, gm);
            case CRAFT -> tickCraft(mc, p, lvl, gm);
            case DEPOSIT -> tickDeposit(mc, p, lvl, gm);
            case LOOT_FURNACE -> tickLootFurnace(mc, p, lvl, gm);
            case SMELT -> tickSmelt(mc, p, lvl, gm);
            case SLEEP -> tickSleep(mc, p, lvl, gm);
            case GUARD -> tickGuard(mc, p, lvl, gm);
            case PVP -> tickPvp(mc, p, lvl, gm);
            case RETURN_BASE -> tickReturnBase(mc, p);
            case DROP -> tickDrop(mc, p, lvl, gm);
            case GOTO -> tickGoto(mc, p);
        }
    }

    // ==================== CHOP_WOOD (LEAF-VERIFIED + REPLANT) ====================

    private void tickChopWood(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        int currentLogs = InventoryHelper.countMatchingLogs(p, state.taskTarget);
        if (currentLogs - state.taskStartCount >= state.taskGoal) {
            state.activeBlock = null;
            state.activeDigBlock = null;
            state.cancelBaritone();
            BaritoneAPI.getSettings().allowBreak.value = false;
            state.taskMode = BotState.TaskMode.RETURN_BASE;
            state.taskStatus = "collected " + (currentLogs - state.taskStartCount) + " logs -> returning to base";
            if (state.basePos != null) state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.basePos, 3));
            state.emitEvent("LOGS_COLLECTED:" + (currentLogs - state.taskStartCount));
            return;
        }

        if (!InventoryHelper.hasUsableItem(p, "_axe")) {
            if (InventoryHelper.countMatchingLogs(p, "all") >= 3 || InventoryHelper.countItem(p, "_planks") >= 5) {
                String axeType = InventoryHelper.countItem(p, "cobblestone") >= 3 ? "stone_axe" : "wooden_axe";
                state.cancelBaritone();
                startCraftInternal(axeType, 1, BotState.TaskMode.CHOP_WOOD);
                return;
            }
        }

        if (state.replantPos != null) {
            if (lvl.getBlockState(state.replantPos).isAir()
                    && (lvl.getBlockState(state.replantPos.below()).getBlock() == Blocks.DIRT
                        || lvl.getBlockState(state.replantPos.below()).getBlock() == Blocks.GRASS_BLOCK)
                    && p.getEyePosition().distanceTo(Vec3.atCenterOf(state.replantPos)) <= 4.2
                    && InventoryHelper.selectHotbarItem(p, gm, "_sapling")) {
                WorldHelper.lookAt(p, Vec3.atCenterOf(state.replantPos.below()));
                gm.useItemOn(p, InteractionHand.MAIN_HAND,
                        new BlockHitResult(Vec3.atCenterOf(state.replantPos.below()).add(0, 0.5, 0), Direction.UP, state.replantPos.below(), false));
            }
            state.replantPos = null;
        }

        ItemEntity nearDrop = WorldHelper.findNearestWantedDrop(p, lvl, state.ignoredDropIds, 10.0);
        if (nearDrop != null) {
            if (state.activeDropId != nearDrop.getId()) {
                state.activeDropId = nearDrop.getId();
                state.dropChaseTicks = 0;
                BaritoneAPI.getSettings().allowBreak.value = false;
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(nearDrop.blockPosition(), 1));
            }
            state.dropChaseTicks++;
            if (state.dropChaseTicks > 55) {
                state.ignoredDropIds.add(nearDrop.getId());
                state.activeDropId = -1;
                state.dropChaseTicks = 0;
                state.cancelBaritone();
            } else {
                state.taskStatus = "collecting drop (" + (currentLogs - state.taskStartCount) + "/" + state.taskGoal + ")";
                return;
            }
        } else {
            state.activeDropId = -1;
            state.dropChaseTicks = 0;
        }

        if (state.activeBlock != null) {
            BlockState st = lvl.getBlockState(state.activeBlock);
            if (!WorldHelper.matchesLogFilter(st, state.taskTarget) || state.blacklistedBlocks.contains(state.activeBlock)) {
                state.activeBlock = null;
                state.activeDigBlock = null;
                state.digTicks = 0;
            }
        }

        if (state.activeBlock == null) {
            state.activeBlock = WorldHelper.findNearestWildLog(p, lvl, state, state.taskTarget, 48);
            if (state.activeBlock == null) {
                if (state.exploreGoal == null || p.position().distanceTo(Vec3.atCenterOf(state.exploreGoal)) < 8.0 || state.exploreTicks > 300) {
                    state.exploreGoal = WorldHelper.pickSafeExploreGoal(p, lvl, state, 80);
                    state.exploreTicks = 0;
                    BaritoneAPI.getSettings().allowBreak.value = false;
                    state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.exploreGoal, 5));
                }
                state.exploreTicks++;
                state.taskStatus = "exploring for " + state.taskTarget + " toward " + state.exploreGoal.toShortString()
                        + " (" + (currentLogs - state.taskStartCount) + "/" + state.taskGoal + ")";
                return;
            }
            state.exploreGoal = null;
            state.exploreTicks = 0;
            state.approachTicks = 0;
            BaritoneAPI.getSettings().allowBreak.value = false;
            state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.activeBlock, 2));
        }

        double dist = p.getEyePosition().distanceTo(Vec3.atCenterOf(state.activeBlock));
        if (dist <= 4.3) {
            state.approachTicks = 0;
            state.cancelBaritone();
            state.releaseMoveKeys(mc);
            BlockState st = lvl.getBlockState(state.activeBlock);
            InventoryHelper.selectBestToolForBlock(p, gm, st);
            WorldHelper.lookAt(p, Vec3.atCenterOf(state.activeBlock));
            Direction face = WorldHelper.getBestFace(p.getEyePosition(), state.activeBlock);
            if (state.activeDigBlock == null || !state.activeDigBlock.equals(state.activeBlock)) {
                state.activeDigBlock = state.activeBlock;
                state.digTicks = 0;
                gm.startDestroyBlock(state.activeBlock, face);
            } else {
                gm.continueDestroyBlock(state.activeBlock, face);
            }
            p.swing(InteractionHand.MAIN_HAND);
            state.digTicks++;
            state.taskStatus = "chopping " + state.activeBlock.toShortString() + " (" + (currentLogs - state.taskStartCount) + "/" + state.taskGoal + ")";
            if (lvl.getBlockState(state.activeBlock).isAir()) {
                Block below = lvl.getBlockState(state.activeBlock.below()).getBlock();
                if (below == Blocks.DIRT || below == Blocks.GRASS_BLOCK) state.replantPos = state.activeBlock;
                state.activeBlock = null;
                state.activeDigBlock = null;
                state.digTicks = 0;
            } else if (state.digTicks > 180) {
                state.blacklistedBlocks.add(state.activeBlock);
                gm.stopDestroyBlock();
                state.activeBlock = null;
                state.activeDigBlock = null;
                state.digTicks = 0;
            }
        } else {
            state.approachTicks++;
            if (!state.isBaritoneBusy() && (state.approachTicks == 20 || state.approachTicks == 60)) {
                BaritoneAPI.getSettings().allowBreak.value = true;
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.activeBlock, 2));
            } else if (state.approachTicks > 150) {
                state.blacklistedBlocks.add(state.activeBlock);
                state.cancelBaritone();
                state.activeBlock = null;
                state.activeDigBlock = null;
                state.approachTicks = 0;
                return;
            }
            state.taskStatus = String.format(Locale.ROOT, "approaching tree %s (%.1fm, %d/%d)",
                    state.activeBlock.toShortString(), dist, currentLogs - state.taskStartCount, state.taskGoal);
        }
    }

    // ==================== MINE_ORE (FREEZE-FREE + DROP PICKUP + BASE BUFFER) ====================

    private void tickMineOre(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        String dropId = WorldHelper.oreDropItem(state.taskTarget);
        int currentCount = InventoryHelper.countItem(p, dropId);
        if (currentCount - state.taskStartCount >= state.taskGoal) {
            state.activeBlock = null;
            state.activeDigBlock = null;
            state.cancelBaritone();
            BaritoneAPI.getSettings().allowBreak.value = false;
            state.taskMode = BotState.TaskMode.RETURN_BASE;
            state.taskStatus = "mined " + (currentCount - state.taskStartCount) + " " + dropId + " -> returning to base";
            if (state.basePos != null) state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.basePos, 3));
            state.emitEvent("ORE_MINED:" + state.taskTarget);
            return;
        }
        if (!InventoryHelper.hasRequiredPickaxe(p, state.taskTarget)) {
            if (!state.taskTarget.contains("diamond") && !state.taskTarget.contains("gold") && !state.taskTarget.contains("redstone")
                    && InventoryHelper.countItem(p, "cobblestone") >= 3
                    && (InventoryHelper.countItem(p, "stick") >= 2 || InventoryHelper.countItem(p, "_planks") >= 2 || InventoryHelper.countMatchingLogs(p, "all") >= 1)
                    && (WorldHelper.findNearestBlockId(p, lvl, "minecraft:crafting_table", 10) != null
                        || InventoryHelper.countItem(p, "crafting_table") >= 1
                        || InventoryHelper.countItem(p, "_planks") >= 4
                        || InventoryHelper.countMatchingLogs(p, "all") >= 1)) {
                state.cancelBaritone();
                startCraftInternal("stone_pickaxe", 1, BotState.TaskMode.MINE_ORE);
                return;
            }
            state.cancelBaritone();
            BaritoneAPI.getSettings().allowBreak.value = false;
            state.taskMode = BotState.TaskMode.RETURN_BASE;
            state.taskStatus = "missing/broken pickaxe for " + state.taskTarget + " -> returning to base";
            if (state.basePos != null) state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.basePos, 3));
            state.emitEvent("NEED_TOOL:" + state.taskTarget);
            return;
        }
        if (InventoryHelper.isInventoryFull(p)) {
            state.cancelBaritone();
            startDepositInternal("ores", BotState.TaskMode.MINE_ORE);
            return;
        }

        // Collect nearby dropped ore/tools within 8 blocks so no raw_iron is left behind
        ItemEntity nearDrop = WorldHelper.findNearestWantedDrop(p, lvl, state.ignoredDropIds, 8.0);
        if (nearDrop != null) {
            if (state.activeDropId != nearDrop.getId()) {
                state.activeDropId = nearDrop.getId();
                state.dropChaseTicks = 0;
            }
            state.dropChaseTicks++;
            if (state.dropChaseTicks > 65) {
                state.ignoredDropIds.add(nearDrop.getId());
                state.activeDropId = -1;
                state.dropChaseTicks = 0;
                state.releaseMoveKeys(mc);
            } else {
                state.cancelBaritone();
                WorldHelper.lookAt(p, nearDrop.position().add(0, 0.2, 0));
                mc.options.keyUp.setDown(true);
                mc.options.keySprint.setDown(true);
                mc.options.keyJump.setDown(p.horizontalCollision || nearDrop.getY() > p.getY() + 0.6);
                state.taskStatus = "picking up " + dropId + " (" + (currentCount - state.taskStartCount) + "/" + state.taskGoal + ")";
                return;
            }
        } else if (state.activeDropId != -1) {
            state.activeDropId = -1;
            state.dropChaseTicks = 0;
            state.releaseMoveKeys(mc);
        }

        if (state.activeBlock != null) {
            String path = BuiltInRegistries.BLOCK.getKey(lvl.getBlockState(state.activeBlock).getBlock()).getPath();
            if (!path.contains(state.taskTarget) || state.blacklistedBlocks.contains(state.activeBlock)) {
                state.activeBlock = null;
                state.activeDigBlock = null;
                state.digTicks = 0;
            }
        }

        if (state.activeBlock == null) {
            BlockPos o = p.blockPosition();
            BlockPos best = null;
            double bestDist = Double.MAX_VALUE;
            int noDigSq = state.config.baseNoDigRadius * state.config.baseNoDigRadius;
            for (int dy = -12; dy <= 10; dy++) {
                for (int dx = -28; dx <= 28; dx++) {
                    for (int dz = -28; dz <= 28; dz++) {
                        if (dx * dx + dz * dz > 28 * 28) continue;
                        BlockPos bp = o.offset(dx, dy, dz);
                        if (state.basePos != null && bp.distSqr(state.basePos) < noDigSq) continue;
                        if (state.blacklistedBlocks.contains(bp)
                                || WorldHelper.isNearPlayerStructure(lvl, bp, state.config.protectedNamespaces)) continue;
                        BlockState st = lvl.getBlockState(bp);
                        if (st.isAir()) continue;
                        String path = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
                        if (!path.contains(state.taskTarget)) continue;
                        if (WorldHelper.hasLiquidAdjacent(lvl, bp)) continue;
                        double d = dx * dx + dy * dy * 2.5 + dz * dz;
                        if (d < bestDist) { bestDist = d; best = bp; }
                    }
                }
            }
            state.activeBlock = best;
            if (state.activeBlock == null) {
                if (state.exploreGoal == null || p.position().distanceTo(Vec3.atCenterOf(state.exploreGoal)) < 8.0 || state.exploreTicks > 300) {
                    state.exploreGoal = WorldHelper.pickSafeExploreGoal(p, lvl, state, 60);
                    state.exploreTicks = 0;
                    BaritoneAPI.getSettings().allowBreak.value = false;
                    state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.exploreGoal, 5));
                }
                state.exploreTicks++;
                state.taskStatus = "searching for " + state.taskTarget + " (" + (currentCount - state.taskStartCount) + "/" + state.taskGoal + ")";
                return;
            }
            state.exploreGoal = null;
            state.exploreTicks = 0;
            state.approachTicks = 0;
            BaritoneAPI.getSettings().allowBreak.value = true;
            BaritoneAPI.getSettings().allowPlace.value = !p.isInWater();
            BaritoneAPI.getSettings().allowDownward.value = false;
            state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.activeBlock, 2));
        }

        double dist = p.getEyePosition().distanceTo(Vec3.atCenterOf(state.activeBlock));
        if (dist <= 4.3) {
            state.approachTicks = 0;
            state.cancelBaritone();
            state.releaseMoveKeys(mc);
            BlockState st = lvl.getBlockState(state.activeBlock);
            InventoryHelper.selectBestToolForBlock(p, gm, st);
            WorldHelper.lookAt(p, Vec3.atCenterOf(state.activeBlock));
            Direction face = WorldHelper.getBestFace(p.getEyePosition(), state.activeBlock);
            if (state.activeDigBlock == null || !state.activeDigBlock.equals(state.activeBlock)) {
                state.activeDigBlock = state.activeBlock;
                state.digTicks = 0;
                gm.startDestroyBlock(state.activeBlock, face);
            } else {
                gm.continueDestroyBlock(state.activeBlock, face);
            }
            p.swing(InteractionHand.MAIN_HAND);
            state.digTicks++;
            state.taskStatus = "mining " + state.taskTarget + " at " + state.activeBlock.toShortString()
                    + " (" + (currentCount - state.taskStartCount) + "/" + state.taskGoal + ")";
            if (lvl.getBlockState(state.activeBlock).isAir()) {
                state.activeBlock = null;
                state.activeDigBlock = null;
                state.digTicks = 0;
            } else if (state.digTicks > 200) {
                state.blacklistedBlocks.add(state.activeBlock);
                gm.stopDestroyBlock();
                state.activeBlock = null;
                state.activeDigBlock = null;
                state.digTicks = 0;
            }
        } else {
            state.approachTicks++;
            if (state.approachTicks > 700 || (!state.isBaritoneBusy() && state.approachTicks > 120)) {
                state.blacklistedBlocks.add(state.activeBlock);
                state.cancelBaritone();
                state.activeBlock = null;
                state.activeDigBlock = null;
                state.approachTicks = 0;
                return;
            }
            state.taskStatus = String.format(Locale.ROOT, "approaching %s %s (%.1fm, %d/%d)",
                    state.taskTarget, state.activeBlock.toShortString(), dist, currentCount - state.taskStartCount, state.taskGoal);
        }
    }

    // ==================== QUARRY (SERPENTINE LAYER EXCAVATOR) ====================

    private void tickQuarry(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        if (!state.qActive || state.qCurY < state.qBotY) {
            state.qActive = false;
            state.cancelBaritone();
            state.taskMode = BotState.TaskMode.IDLE;
            state.taskStatus = "quarry complete down to Y=" + state.qBotY;
            state.emitEvent("QUARRY_COMPLETE:Y=" + state.qBotY);
            return;
        }

        if (!InventoryHelper.hasUsableItem(p, "_pickaxe")) {
            if (InventoryHelper.countItem(p, "cobblestone") >= 3
                    && (InventoryHelper.countItem(p, "stick") >= 2 || InventoryHelper.countItem(p, "_planks") >= 2 || InventoryHelper.countMatchingLogs(p, "all") >= 1)) {
                state.cancelBaritone();
                startCraftInternal("stone_pickaxe", 1, BotState.TaskMode.QUARRY);
                return;
            } else {
                state.cancelBaritone();
                state.taskMode = BotState.TaskMode.RETURN_BASE;
                state.taskStatus = "out of pickaxes/sticks -> returning to base";
                BaritoneAPI.getSettings().allowBreak.value = false;
                BaritoneAPI.getSettings().allowPlace.value = !p.isInWater();
                if (state.basePos != null) state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.basePos, 3));
                state.emitEvent("NEED_TOOL:pickaxe");
                return;
            }
        }

        if (InventoryHelper.isInventoryFull(p) && state.basePos != null) {
            state.cancelBaritone();
            startDepositInternal("quarry_loot", BotState.TaskMode.QUARRY);
            return;
        }

        if (state.qCurY <= state.qTorchLastY - 7 && InventoryHelper.countItem(p, "minecraft:torch") > 0) {
            BlockPos wall = new BlockPos(state.qMinX - 1, state.qCurY + 1, (state.qMinZ + state.qMaxZ) / 2);
            BlockPos air = wall.east();
            if (!lvl.getBlockState(wall).isAir() && lvl.getBlockState(air).isAir()
                    && p.getEyePosition().distanceTo(Vec3.atCenterOf(air)) <= 4.3
                    && InventoryHelper.selectHotbarItem(p, gm, "minecraft:torch")) {
                WorldHelper.lookAt(p, Vec3.atCenterOf(wall));
                gm.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(wall).add(0.5, 0, 0), Direction.EAST, wall, false));
                state.qTorchLastY = state.qCurY;
            }
        }

        for (int x = state.qMinX; x <= state.qMaxX; x++) {
            for (int z = state.qMinZ; z <= state.qMaxZ; z++) {
                BlockPos lp = new BlockPos(x, state.qCurY, z);
                if (lvl.getBlockState(lp).getBlock() == Blocks.LAVA && p.getEyePosition().distanceTo(Vec3.atCenterOf(lp)) <= 4.3) {
                    if (InventoryHelper.selectHotbarItem(p, gm, "cobblestone")) {
                        WorldHelper.lookAt(p, Vec3.atCenterOf(lp));
                        gm.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(lp), Direction.UP, lp.below(), false));
                    }
                }
            }
        }

        if (state.activeBlock != null) {
            BlockState st = lvl.getBlockState(state.activeBlock);
            if (st.isAir() || st.getBlock() == Blocks.WATER || st.getBlock() == Blocks.LAVA
                    || st.getBlock() == Blocks.BEDROCK || state.blacklistedBlocks.contains(state.activeBlock)) {
                state.activeBlock = null;
                state.activeDigBlock = null;
                state.digTicks = 0;
            }
        }

        if (state.activeBlock == null) {
            BlockPos next = findNextQuarryBlock(lvl);
            while (next == null && state.qCurY > state.qBotY) {
                state.qCurY--;
                state.blacklistedBlocks.clear();
                next = findNextQuarryBlock(lvl);
            }
            if (next == null) {
                state.qActive = false;
                state.cancelBaritone();
                state.taskMode = BotState.TaskMode.IDLE;
                state.taskStatus = "quarry complete down to Y=" + state.qBotY;
                state.emitEvent("QUARRY_COMPLETE:Y=" + state.qBotY);
                return;
            }
            state.activeBlock = next;
            state.approachTicks = 0;
        }

        double dist = p.getEyePosition().distanceTo(Vec3.atCenterOf(state.activeBlock));
        if (dist <= 4.3) {
            state.approachTicks = 0;
            state.cancelBaritone();
            state.releaseMoveKeys(mc);
            BlockState st = lvl.getBlockState(state.activeBlock);
            InventoryHelper.selectSmartQuarryTool(p, gm, st);
            WorldHelper.lookAt(p, Vec3.atCenterOf(state.activeBlock));
            Direction face = WorldHelper.getBestFace(p.getEyePosition(), state.activeBlock);
            if (state.activeDigBlock == null || !state.activeDigBlock.equals(state.activeBlock)) {
                state.activeDigBlock = state.activeBlock;
                state.digTicks = 0;
                gm.startDestroyBlock(state.activeBlock, face);
            } else {
                gm.continueDestroyBlock(state.activeBlock, face);
            }
            p.swing(InteractionHand.MAIN_HAND);
            state.digTicks++;
            state.taskStatus = String.format(Locale.ROOT, "quarry Y=%d [%d,%d,%d]",
                    state.qCurY, state.activeBlock.getX(), state.activeBlock.getY(), state.activeBlock.getZ());
            if (lvl.getBlockState(state.activeBlock).isAir()) {
                state.activeBlock = null;
                state.activeDigBlock = null;
                state.digTicks = 0;
            } else if (state.digTicks > 220) {
                state.blacklistedBlocks.add(state.activeBlock);
                gm.stopDestroyBlock();
                state.activeBlock = null;
                state.activeDigBlock = null;
                state.digTicks = 0;
            }
        } else {
            state.approachTicks++;
            if (!state.isBaritoneBusy() && (state.approachTicks == 1 || state.approachTicks == 35)) {
                BaritoneAPI.getSettings().allowBreak.value = false;
                BaritoneAPI.getSettings().allowPlace.value = !p.isInWater();
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.activeBlock.above(), 2));
            } else if (state.approachTicks > 120) {
                BaritoneAPI.getSettings().allowBreak.value = true;
                BaritoneAPI.getSettings().allowDownward.value = false;
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.activeBlock, 2));
                if (state.approachTicks > 200) {
                    state.blacklistedBlocks.add(state.activeBlock);
                    state.cancelBaritone();
                    state.activeBlock = null;
                    state.approachTicks = 0;
                }
            }
            state.taskStatus = String.format(Locale.ROOT, "quarry Y=%d moving to %s (%.1fm)",
                    state.qCurY, state.activeBlock.toShortString(), dist);
        }
    }

    private BlockPos findNextQuarryBlock(ClientLevel lvl) {
        for (int z = state.qMinZ; z <= state.qMaxZ; z++) {
            boolean forward = ((z - state.qMinZ) % 2 == 0);
            int xStart = forward ? state.qMinX : state.qMaxX;
            int xEnd = forward ? state.qMaxX : state.qMinX;
            int step = forward ? 1 : -1;
            for (int x = xStart; forward ? x <= xEnd : x >= xEnd; x += step) {
                BlockPos bp = new BlockPos(x, state.qCurY, z);
                if (state.blacklistedBlocks.contains(bp)) continue;
                BlockState st = lvl.getBlockState(bp);
                Block b = st.getBlock();
                if (st.isAir() || b == Blocks.WATER || b == Blocks.LAVA || b == Blocks.BEDROCK
                        || b == Blocks.CRAFTING_TABLE || b == Blocks.TORCH || b == Blocks.WALL_TORCH) continue;
                return bp;
            }
        }
        return null;
    }

    // ==================== HUNT ====================

    private void tickHunt(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        int meat = InventoryHelper.countRawMeat(p);
        if (meat - state.taskStartCount >= state.taskGoal) {
            state.cancelBaritone();
            BaritoneAPI.getSettings().allowBreak.value = false;
            state.taskMode = BotState.TaskMode.RETURN_BASE;
            state.taskStatus = "hunted " + (meat - state.taskStartCount) + " meat -> returning to base";
            if (state.basePos != null) state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.basePos, 3));
            state.emitEvent("HUNT_DONE:" + (meat - state.taskStartCount));
            return;
        }
        ItemEntity nearMeat = null;
        double md = Double.MAX_VALUE;
        for (ItemEntity ie : lvl.getEntitiesOfClass(ItemEntity.class, p.getBoundingBox().inflate(7.0, 3.0, 7.0))) {
            if (!ie.isAlive() || state.ignoredDropIds.contains(ie.getId())) continue;
            String path = BuiltInRegistries.ITEM.getKey(ie.getItem().getItem()).getPath();
            if (!path.equals("beef") && !path.equals("porkchop") && !path.equals("mutton")
                    && !path.equals("chicken") && !path.equals("leather")) continue;
            double d = ie.distanceTo(p);
            if (d < md) { md = d; nearMeat = ie; }
        }
        if (nearMeat != null) {
            if (state.activeDropId != nearMeat.getId()) {
                state.activeDropId = nearMeat.getId();
                state.dropChaseTicks = 0;
                BaritoneAPI.getSettings().allowBreak.value = false;
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(nearMeat.blockPosition(), 1));
            }
            state.dropChaseTicks++;
            if (state.dropChaseTicks > 55) {
                state.ignoredDropIds.add(nearMeat.getId());
                state.activeDropId = -1;
                state.dropChaseTicks = 0;
                state.cancelBaritone();
            } else {
                state.taskStatus = "collecting meat (" + (meat - state.taskStartCount) + "/" + state.taskGoal + ")";
                return;
            }
        } else {
            state.activeDropId = -1;
            state.dropChaseTicks = 0;
        }

        LivingEntity prey = null;
        double bestD = Double.MAX_VALUE;
        for (Entity e : lvl.getEntities(p, p.getBoundingBox().inflate(48.0, 12.0, 48.0))) {
            if (!(e instanceof LivingEntity le) || !le.isAlive() || le.isBaby()) continue;
            if (state.basePos != null && le.blockPosition().distSqr(state.basePos) < 25 * 25) continue;
            String path = BuiltInRegistries.ENTITY_TYPE.getKey(le.getType()).getPath();
            if (!path.equals("cow") && !path.equals("pig") && !path.equals("sheep") && !path.equals("chicken")) continue;
            double d = le.distanceTo(p);
            if (d < bestD) { bestD = d; prey = le; }
        }
        if (prey == null) {
            if (state.exploreGoal == null || p.position().distanceTo(Vec3.atCenterOf(state.exploreGoal)) < 8.0 || state.exploreTicks > 260) {
                state.exploreGoal = WorldHelper.pickSafeExploreGoal(p, lvl, state, 85);
                state.exploreTicks = 0;
                BaritoneAPI.getSettings().allowBreak.value = false;
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.exploreGoal, 5));
            }
            state.exploreTicks++;
            state.taskStatus = "searching for animals toward " + state.exploreGoal.toShortString()
                    + " (" + (meat - state.taskStartCount) + "/" + state.taskGoal + ")";
            return;
        }

        state.exploreGoal = null;
        state.exploreTicks = 0;
        double d = p.distanceTo(prey);
        if (d <= 3.6) {
            state.cancelBaritone();
            reflexes.fightTargetSmart(mc, p, gm, prey);
            state.taskStatus = "hunting " + prey.getName().getString() + " (" + (meat - state.taskStartCount) + "/" + state.taskGoal + ")";
        } else {
            if (state.tickCounter % 15 == 0 || !state.isBaritoneBusy()) {
                BaritoneAPI.getSettings().allowBreak.value = false;
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(prey.blockPosition(), 2));
            }
            state.taskStatus = String.format(Locale.ROOT, "chasing %s (%.1fm, %d/%d)",
                    prey.getName().getString(), d, meat - state.taskStartCount, state.taskGoal);
        }
    }

    // ==================== DEPOSIT, LOOT_FURNACE & SMELT ====================

    public void startDepositInternal(String filter, BotState.TaskMode resume) {
        state.containerFilter = (filter == null || filter.isEmpty()) ? "all" : filter.toLowerCase(Locale.ROOT);
        state.containerStage = 0;
        state.containerWait = 0;
        state.visitedContainers.clear();
        state.activeContainerPos = null;
        state.resumeAfterDeposit = resume;
        state.taskMode = BotState.TaskMode.DEPOSIT;
        state.taskStatus = "depositing " + state.containerFilter + " to base chest";
    }

    private void tickDeposit(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        if (state.containerWait > 0) { state.containerWait--; return; }

        if (state.basePos != null && p.position().distanceTo(Vec3.atCenterOf(state.basePos)) > 12.0 && state.activeContainerPos == null) {
            if (!state.isBaritoneBusy()) {
                BaritoneAPI.getSettings().allowBreak.value = false;
                BaritoneAPI.getSettings().allowPlace.value = !p.isInWater();
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.basePos, 3));
            }
            state.taskStatus = "walking to base chests";
            return;
        }

        if (state.containerStage == 0) {
            state.activeContainerPos = WorldHelper.findNearestUnvisitedContainer(p, lvl, state.visitedContainers, true, 12);
            if (state.activeContainerPos == null) {
                finishDeposit("no more chests available");
                return;
            }
            if (p.getEyePosition().distanceTo(Vec3.atCenterOf(state.activeContainerPos)) > 4.2) {
                if (!state.isBaritoneBusy()) {
                    BaritoneAPI.getSettings().allowBreak.value = false;
                    state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.activeContainerPos, 2));
                }
                state.taskStatus = "walking to chest " + state.activeContainerPos.toShortString();
                return;
            }
            state.cancelBaritone();
            WorldHelper.lookAt(p, Vec3.atCenterOf(state.activeContainerPos));
            gm.useItemOn(p, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(state.activeContainerPos), Direction.UP, state.activeContainerPos, false));
            state.containerStage = 1;
            state.containerWait = 8;
            return;
        }

        if (state.containerStage == 1) {
            if (!(p.containerMenu instanceof ChestMenu cm)) {
                state.visitedContainers.add(state.activeContainerPos);
                state.activeContainerPos = null;
                state.containerStage = 0;
                state.containerWait = 6;
                return;
            }
            int chestSlots = cm.getRowCount() * 9;
            boolean chestHasSpace = false;
            for (int i = 0; i < chestSlots; i++) {
                if (cm.slots.get(i).getItem().isEmpty()) { chestHasSpace = true; break; }
            }
            boolean movedAny = false;
            for (int i = chestSlots; i < cm.slots.size(); i++) {
                ItemStack st = cm.slots.get(i).getItem();
                if (st.isEmpty()) continue;
                String id = BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
                if (shouldDepositItem(id)) {
                    gm.handleInventoryMouseClick(cm.containerId, i, 0, ClickType.QUICK_MOVE, p);
                    movedAny = true;
                    state.containerWait = 2;
                    return;
                }
            }
            p.closeContainer();
            if (!chestHasSpace && movedAny) {
                state.visitedContainers.add(state.activeContainerPos);
                state.activeContainerPos = null;
                state.containerStage = 0;
                state.containerWait = 6;
                return;
            }
            finishDeposit("deposited " + state.containerFilter + " into chest");
        }
    }

    private boolean shouldDepositItem(String id) {
        if (InventoryHelper.isKeepItem(id)) return false;
        if ("all".equals(state.containerFilter) || "quarry_loot".equals(state.containerFilter) || "ores".equals(state.containerFilter)) {
            return true;
        }
        return id.contains(state.containerFilter);
    }

    private void finishDeposit(String msg) {
        state.taskStatus = msg;
        if (state.resumeAfterDeposit != BotState.TaskMode.IDLE) {
            state.taskMode = state.resumeAfterDeposit;
            state.resumeAfterDeposit = BotState.TaskMode.IDLE;
        } else {
            state.taskMode = BotState.TaskMode.IDLE;
            state.emitEvent("TASK_COMPLETE:" + msg);
        }
    }

    private void tickLootFurnace(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        if (state.containerWait > 0) { state.containerWait--; return; }
        if (state.containerStage == 0) {
            state.activeContainerPos = WorldHelper.findNearestUnvisitedContainer(p, lvl, state.visitedContainers, false, 12);
            if (state.activeContainerPos == null) {
                state.taskMode = BotState.TaskMode.IDLE;
                state.taskStatus = "collected all furnace outputs";
                state.emitEvent("TASK_COMPLETE:looted_furnaces");
                return;
            }
            if (p.getEyePosition().distanceTo(Vec3.atCenterOf(state.activeContainerPos)) > 4.2) {
                if (!state.isBaritoneBusy()) {
                    BaritoneAPI.getSettings().allowBreak.value = false;
                    state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.activeContainerPos, 2));
                }
                state.taskStatus = "walking to furnace " + state.activeContainerPos.toShortString();
                return;
            }
            state.cancelBaritone();
            WorldHelper.lookAt(p, Vec3.atCenterOf(state.activeContainerPos));
            gm.useItemOn(p, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(state.activeContainerPos), Direction.UP, state.activeContainerPos, false));
            state.containerStage = 1;
            state.containerWait = 8;
            return;
        }
        if (state.containerStage == 1) {
            if (p.containerMenu instanceof AbstractFurnaceMenu fm) {
                if (!fm.slots.get(2).getItem().isEmpty()) {
                    gm.handleInventoryMouseClick(fm.containerId, 2, 0, ClickType.QUICK_MOVE, p);
                }
                p.closeContainer();
            }
            state.visitedContainers.add(state.activeContainerPos);
            state.activeContainerPos = null;
            state.containerStage = 0;
            state.containerWait = 6;
        }
    }

    private void tickSmelt(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        if (state.containerWait > 0) { state.containerWait--; return; }
        if (state.containerStage == 0) {
            state.activeContainerPos = WorldHelper.findNearestUnvisitedContainer(p, lvl, state.visitedContainers, false, 12);
            if (state.activeContainerPos == null) {
                state.taskMode = BotState.TaskMode.IDLE;
                state.taskStatus = "no furnace found nearby";
                state.emitEvent("TASK_COMPLETE:no_furnace");
                return;
            }
            if (p.getEyePosition().distanceTo(Vec3.atCenterOf(state.activeContainerPos)) > 4.2) {
                if (!state.isBaritoneBusy()) {
                    BaritoneAPI.getSettings().allowBreak.value = false;
                    state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.activeContainerPos, 2));
                }
                return;
            }
            state.cancelBaritone();
            WorldHelper.lookAt(p, Vec3.atCenterOf(state.activeContainerPos));
            gm.useItemOn(p, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(state.activeContainerPos), Direction.UP, state.activeContainerPos, false));
            state.containerStage = 1;
            state.containerWait = 8;
            return;
        }
        if (state.containerStage == 1) {
            if (p.containerMenu instanceof AbstractFurnaceMenu fm) {
                int rawSlot = InventoryHelper.findMenuSlot(fm, 3, fm.slots.size(), state.containerFilter);
                if (rawSlot >= 0 && fm.slots.get(0).getItem().isEmpty()) {
                    gm.handleInventoryMouseClick(fm.containerId, rawSlot, 0, ClickType.PICKUP, p);
                    gm.handleInventoryMouseClick(fm.containerId, 0, 0, ClickType.PICKUP, p);
                }
                int fuelSlot = InventoryHelper.findMenuSlot(fm, 3, fm.slots.size(), "coal");
                if (fuelSlot < 0) fuelSlot = InventoryHelper.findMenuSlot(fm, 3, fm.slots.size(), "_planks");
                if (fuelSlot >= 0 && fm.slots.get(1).getItem().isEmpty()) {
                    gm.handleInventoryMouseClick(fm.containerId, fuelSlot, 0, ClickType.PICKUP, p);
                    gm.handleInventoryMouseClick(fm.containerId, 1, 0, ClickType.PICKUP, p);
                }
                p.closeContainer();
            }
            state.taskMode = BotState.TaskMode.IDLE;
            state.taskStatus = "loaded furnace with " + state.containerFilter;
            state.emitEvent("TASK_COMPLETE:smelting_" + state.containerFilter);
        }
    }

    // ==================== SLEEP, GUARD & PVP ====================

    private void tickSleep(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        if (p.isSleeping()) {
            state.taskStatus = "sleeping";
            return;
        }
        long dayTime = lvl.getDayTime() % 24000L;
        if (dayTime < 12500L || dayTime > 23500L) {
            state.taskMode = BotState.TaskMode.IDLE;
            state.taskStatus = "woke up in the morning";
            state.emitEvent("TASK_COMPLETE:woke_up");
            return;
        }
        BlockPos bed = WorldHelper.findPreferredBed(p, lvl, state.ownBedPos, 18);
        if (bed == null && state.basePos != null) {
            if (!state.isBaritoneBusy() && state.tickCounter % 30 == 0) {
                BaritoneAPI.getSettings().allowBreak.value = false;
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.basePos, 2));
            }
            state.taskStatus = "walking to base bed";
            return;
        }
        if (bed != null) {
            double d = p.getEyePosition().distanceTo(Vec3.atCenterOf(bed));
            if (d <= 4.0) {
                state.cancelBaritone();
                if (state.tickCounter % 20 == 0) {
                    state.basePos = bed;
                    if (state.ownBedPos == null) state.ownBedPos = bed;
                    WorldHelper.lookAt(p, Vec3.atCenterOf(bed));
                    gm.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(bed), Direction.UP, bed, false));
                }
                state.taskStatus = "clicking bed";
            } else if (!state.isBaritoneBusy() && state.tickCounter % 30 == 0) {
                BaritoneAPI.getSettings().allowBreak.value = false;
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(bed, 2));
                state.taskStatus = "approaching bed";
            }
        }
    }

    private void tickGuard(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        Player vip = state.targetPlayerName.isEmpty()
                ? WorldHelper.findNearestOtherPlayer(p, lvl)
                : WorldHelper.findPlayer(lvl, state.targetPlayerName);
        LivingEntity threat = WorldHelper.findNearestHostile(p, lvl, 10.0);
        if (threat != null && !(threat instanceof Creeper)) {
            if (p.distanceTo(threat) <= 3.5) {
                state.cancelBaritone();
                reflexes.fightTargetSmart(mc, p, gm, threat);
            } else if (state.tickCounter % 10 == 0 || !state.isBaritoneBusy()) {
                BaritoneAPI.getSettings().allowBreak.value = false;
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(threat.blockPosition(), 2));
            }
            state.taskStatus = "guarding: fighting " + threat.getName().getString();
            return;
        }
        if (vip != null) {
            double d = p.distanceTo(vip);
            if (d > 4.5 && (state.tickCounter % 15 == 0 || !state.isBaritoneBusy())) {
                BaritoneAPI.getSettings().allowBreak.value = false;
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(vip.blockPosition(), 3));
            } else if (d <= 3.5) {
                state.cancelBaritone();
                state.releaseKeys(mc);
            }
            state.taskStatus = "guarding " + vip.getName().getString() + String.format(Locale.ROOT, " (%.1fm)", d);
        }
    }

    private void tickPvp(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        Player opp = state.targetPlayerName.isEmpty()
                ? WorldHelper.findNearestOtherPlayer(p, lvl)
                : WorldHelper.findPlayer(lvl, state.targetPlayerName);
        if (opp == null || !opp.isAlive()) {
            state.cancelBaritone();
            state.releaseKeys(mc);
            state.taskMode = BotState.TaskMode.IDLE;
            state.taskStatus = "pvp ended";
            state.emitEvent("TASK_COMPLETE:pvp_ended");
            return;
        }
        double d = p.distanceTo(opp);
        double hDist = Math.hypot(opp.getX() - p.getX(), opp.getZ() - p.getZ());

        // Anti-pillar tactic: if opponent is > 1.8m above us, walk directly beneath them and break the highest reachable supporting block!
        if (opp.getY() > p.getY() + 1.8) {
            if (hDist > 3.2) {
                if (state.tickCounter % 10 == 0 || !state.isBaritoneBusy()) {
                    BaritoneAPI.getSettings().allowBreak.value = false;
                    BlockPos baseUnder = BlockPos.containing(opp.getX(), p.getY(), opp.getZ());
                    state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(baseUnder, 1));
                }
                state.taskStatus = "approaching pillar under " + opp.getName().getString();
                return;
            }
            BlockPos bestSupport = null;
            int topY = (int) Math.floor(opp.getY()) - 1;
            int botY = (int) Math.floor(p.getY());
            for (int y = topY; y >= botY; y--) {
                BlockPos cand = new BlockPos((int) Math.floor(opp.getX()), y, (int) Math.floor(opp.getZ()));
                if (!lvl.getBlockState(cand).isAir()
                        && p.getEyePosition().distanceTo(Vec3.atCenterOf(cand)) <= 4.3
                        && !WorldHelper.isNearPlayerStructure(lvl, cand, state.config.protectedNamespaces)) {
                    bestSupport = cand;
                    break;
                }
            }
            if (bestSupport != null) {
                state.cancelBaritone();
                state.releaseMoveKeys(mc);
                BlockState st = lvl.getBlockState(bestSupport);
                InventoryHelper.selectBestToolForBlock(p, gm, st);
                WorldHelper.lookAt(p, Vec3.atCenterOf(bestSupport));
                Direction face = WorldHelper.getBestFace(p.getEyePosition(), bestSupport);
                if (state.activeDigBlock == null || !state.activeDigBlock.equals(bestSupport)) {
                    state.activeDigBlock = bestSupport;
                    gm.startDestroyBlock(bestSupport, face);
                } else {
                    gm.continueDestroyBlock(bestSupport, face);
                }
                p.swing(InteractionHand.MAIN_HAND);
                state.taskStatus = "breaking pillar under " + opp.getName().getString() + " at Y=" + bestSupport.getY();
                return;
            }
        }

        if (d <= 4.0) {
            state.cancelBaritone();
            reflexes.fightTargetSmart(mc, p, gm, opp);
        } else if (state.tickCounter % 10 == 0 || !state.isBaritoneBusy()) {
            BaritoneAPI.getSettings().allowBreak.value = false;
            state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(opp.blockPosition(), 2));
        }
        state.taskStatus = "sparring " + opp.getName().getString() + String.format(Locale.ROOT, " (%.1fm)", d);
    }

    // ==================== CRAFT (2x2 & 3x3 WITH STAGE-0 MATERIAL GUARD) ====================

    public void startCraftInternal(String item, int count, BotState.TaskMode resume) {
        state.craftItem = item.toLowerCase(Locale.ROOT);
        state.craftCount = Math.max(1, count);
        state.craftStage = 0;
        state.craftWait = 0;
        state.placedTablePos = null;
        state.resumeAfterCraft = resume;
        state.taskMode = BotState.TaskMode.CRAFT;
        state.taskStatus = "crafting " + state.craftItem;
    }

    private void tickCraft(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        if (state.craftWait > 0) { state.craftWait--; return; }

        if ("planks".equals(state.craftItem)) {
            InventoryHelper.craftIn2x2Single(p, gm, "_log");
            finishCraft("crafted planks");
            return;
        }
        if ("sticks".equals(state.craftItem) || "stick".equals(state.craftItem)) {
            if (InventoryHelper.countItem(p, "_planks") < 2 && InventoryHelper.countMatchingLogs(p, "all") >= 1) {
                InventoryHelper.craftIn2x2Single(p, gm, "_log");
                state.craftWait = 5;
                return;
            }
            InventoryHelper.craftIn2x2Vertical(p, gm, "_planks", "_planks");
            finishCraft("crafted sticks");
            return;
        }
        if ("torch".equals(state.craftItem) || "torches".equals(state.craftItem)) {
            if (InventoryHelper.countItem(p, "coal") >= 1 && InventoryHelper.countItem(p, "stick") >= 1) {
                InventoryHelper.craftIn2x2Vertical(p, gm, "coal", "minecraft:stick");
                finishCraft("crafted torches");
            } else {
                finishCraft("craft failed: need coal + stick");
            }
            return;
        }
        if ("crafting_table".equals(state.craftItem)) {
            if (InventoryHelper.countItem(p, "_planks") < 4 && InventoryHelper.countMatchingLogs(p, "all") >= 1) {
                InventoryHelper.craftIn2x2Single(p, gm, "_log");
                state.craftWait = 5;
                return;
            }
            InventoryHelper.craftIn2x2Fill(p, gm, "_planks");
            finishCraft("crafted crafting_table");
            return;
        }

        String mat = state.craftItem.startsWith("stone_") || state.craftItem.equals("furnace") ? "cobblestone"
                : (state.craftItem.startsWith("iron_") || state.craftItem.equals("shield")) ? "iron_ingot" : "_planks";
        int needSticks = (state.craftItem.endsWith("_pickaxe") || state.craftItem.endsWith("_axe") || state.craftItem.endsWith("_shovel")) ? 2
                : state.craftItem.endsWith("_sword") ? 1 : 0;
        int needMat = state.craftItem.equals("chest") || state.craftItem.equals("furnace") || state.craftItem.endsWith("_chestplate") ? 8
                : state.craftItem.endsWith("_leggings") ? 7
                : state.craftItem.endsWith("_helmet") ? 5
                : state.craftItem.endsWith("_boots") ? 4
                : (state.craftItem.endsWith("_pickaxe") || state.craftItem.endsWith("_axe")) ? 3
                : state.craftItem.endsWith("_sword") ? 2 : 1;

        // Stage 0 ONLY: check/prepare materials in 2x2 inventory BEFORE opening CraftingScreen!
        if (state.craftStage == 0) {
            if (p.containerMenu != p.inventoryMenu) {
                p.closeContainer();
                state.craftWait = 4;
                return;
            }
            if (needSticks > 0 && InventoryHelper.countItem(p, "stick") < needSticks) {
                if (InventoryHelper.countItem(p, "_planks") < 2 && InventoryHelper.countMatchingLogs(p, "all") >= 1) {
                    InventoryHelper.craftIn2x2Single(p, gm, "_log");
                    state.craftWait = 5;
                    return;
                }
                if (InventoryHelper.countItem(p, "_planks") >= 2) {
                    InventoryHelper.craftIn2x2Vertical(p, gm, "_planks", "_planks");
                    state.craftWait = 5;
                    return;
                }
                finishCraft("craft failed: no sticks");
                return;
            }
            if (mat.equals("_planks") && InventoryHelper.countItem(p, "_planks") < needMat && InventoryHelper.countMatchingLogs(p, "all") >= 1) {
                InventoryHelper.craftIn2x2Single(p, gm, "_log");
                state.craftWait = 5;
                return;
            }
            if (state.craftItem.equals("shield") && InventoryHelper.countItem(p, "_planks") < 6 && InventoryHelper.countMatchingLogs(p, "all") >= 2) {
                InventoryHelper.craftIn2x2Single(p, gm, "_log");
                state.craftWait = 5;
                return;
            }
            if (InventoryHelper.countItem(p, mat) < needMat) {
                finishCraft("craft failed: need " + needMat + " " + mat);
                return;
            }

            BlockPos table = WorldHelper.findNearestBlockId(p, lvl, "minecraft:crafting_table", 10);
            if (table == null) {
                if (InventoryHelper.countItem(p, "crafting_table") == 0) {
                    if (InventoryHelper.countItem(p, "_planks") < 4 && InventoryHelper.countMatchingLogs(p, "all") >= 1) {
                        InventoryHelper.craftIn2x2Single(p, gm, "_log");
                        state.craftWait = 5;
                        return;
                    }
                    if (InventoryHelper.countItem(p, "_planks") >= 4) {
                        InventoryHelper.craftIn2x2Fill(p, gm, "_planks");
                        state.craftWait = 6;
                        return;
                    }
                    finishCraft("craft failed: no crafting_table");
                    return;
                }
                BlockPos placeOn = WorldHelper.findPlaceableSpot(p, lvl);
                if (placeOn != null && InventoryHelper.selectHotbarItem(p, gm, "crafting_table")) {
                    WorldHelper.lookAt(p, Vec3.atCenterOf(placeOn));
                    gm.useItemOn(p, InteractionHand.MAIN_HAND,
                            new BlockHitResult(Vec3.atCenterOf(placeOn).add(0, 0.5, 0), Direction.UP, placeOn, false));
                    state.placedTablePos = placeOn.above();
                    state.craftWait = 8;
                    return;
                }
                finishCraft("craft failed: cannot place table");
                return;
            }
            if (p.getEyePosition().distanceTo(Vec3.atCenterOf(table)) > 4.2) {
                if (!state.isBaritoneBusy()) {
                    BaritoneAPI.getSettings().allowBreak.value = false;
                    state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(table, 2));
                }
                state.craftWait = 10;
                return;
            }
            state.cancelBaritone();
            WorldHelper.lookAt(p, Vec3.atCenterOf(table));
            gm.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(table), Direction.UP, table, false));
            state.craftStage = 1;
            state.craftWait = 8;
            return;
        }

        if (state.craftStage == 1) {
            if (!(p.containerMenu instanceof CraftingMenu cm)) {
                state.craftStage = 0;
                state.craftWait = 6;
                return;
            }
            if (state.craftItem.endsWith("_axe")) {
                for (int gs : new int[]{1, 2, 4}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, mat, gs);
                for (int gs : new int[]{5, 8}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, "minecraft:stick", gs);
            } else if (state.craftItem.endsWith("_pickaxe")) {
                for (int gs : new int[]{1, 2, 3}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, mat, gs);
                for (int gs : new int[]{5, 8}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, "minecraft:stick", gs);
            } else if (state.craftItem.endsWith("_shovel")) {
                InventoryHelper.placeOneInMenuSlot(p, gm, cm, mat, 2);
                for (int gs : new int[]{5, 8}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, "minecraft:stick", gs);
            } else if (state.craftItem.endsWith("_sword")) {
                for (int gs : new int[]{2, 5}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, mat, gs);
                InventoryHelper.placeOneInMenuSlot(p, gm, cm, "minecraft:stick", 8);
            } else if (state.craftItem.equals("shield")) {
                InventoryHelper.placeOneInMenuSlot(p, gm, cm, "iron_ingot", 2);
                for (int gs : new int[]{1, 3, 4, 5, 6, 8}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, "_planks", gs);
            } else if (state.craftItem.equals("chest") || state.craftItem.equals("furnace")) {
                for (int gs : new int[]{1, 2, 3, 4, 6, 7, 8, 9}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, mat, gs);
            } else if (state.craftItem.endsWith("_helmet")) {
                for (int gs : new int[]{1, 2, 3, 4, 6}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, mat, gs);
            } else if (state.craftItem.endsWith("_chestplate")) {
                for (int gs : new int[]{1, 3, 4, 5, 6, 7, 8, 9}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, mat, gs);
            } else if (state.craftItem.endsWith("_leggings")) {
                for (int gs : new int[]{1, 2, 3, 4, 6, 7, 9}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, mat, gs);
            } else if (state.craftItem.endsWith("_boots")) {
                for (int gs : new int[]{4, 6, 7, 9}) InventoryHelper.placeOneInMenuSlot(p, gm, cm, mat, gs);
            }
            state.craftStage = 2;
            state.craftWait = 5;
            return;
        }

        if (state.craftStage == 2) {
            if (p.containerMenu instanceof CraftingMenu cm) {
                gm.handleInventoryMouseClick(cm.containerId, 0, 0, ClickType.QUICK_MOVE, p);
                p.closeContainer();
            }
            state.craftCount--;
            if (state.craftCount > 0) {
                state.craftStage = 0;
                state.craftWait = 8;
                return;
            }
            state.craftStage = 3;
            state.craftWait = 10;
            return;
        }

        if (state.craftStage == 3) {
            finishCraft("crafted " + state.craftItem);
        }
    }

    private void finishCraft(String msg) {
        state.taskStatus = msg;
        if (state.resumeAfterCraft != BotState.TaskMode.IDLE) {
            state.taskMode = state.resumeAfterCraft;
            state.resumeAfterCraft = BotState.TaskMode.IDLE;
        } else {
            state.taskMode = BotState.TaskMode.IDLE;
            state.emitEvent("TASK_COMPLETE:" + msg);
        }
    }

    // ==================== GOTO, RETURN_BASE & DROP ====================

    private void tickGoto(Minecraft mc, LocalPlayer p) {
        if (state.gotoTargetPos == null) { state.taskMode = BotState.TaskMode.IDLE; return; }
        double d = p.position().distanceTo(Vec3.atCenterOf(state.gotoTargetPos));
        if (d <= 3.5 || (!state.isBaritoneBusy() && d <= 6.0)) {
            state.cancelBaritone();
            state.gotoRetryTicks = 0;
            state.taskMode = BotState.TaskMode.IDLE;
            state.taskStatus = "arrived";
            state.emitEvent("TASK_COMPLETE:" + state.taskTarget);
        } else if (!state.isBaritoneBusy()) {
            if (state.gotoRetryTicks % 40 == 0) {
                BaritoneAPI.getSettings().allowBreak.value = false;
                BaritoneAPI.getSettings().allowPlace.value = state.gotoAllowPlace && !p.isInWater();
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.gotoTargetPos, 2));
            }
            state.gotoRetryTicks++;
        } else {
            state.gotoRetryTicks = 0;
        }
    }

    private void tickReturnBase(Minecraft mc, LocalPlayer p) {
        if (state.basePos == null) { state.taskMode = BotState.TaskMode.IDLE; return; }
        double d = p.position().distanceTo(Vec3.atCenterOf(state.basePos));
        if (d <= 3.5 || (!state.isBaritoneBusy() && d <= 6.0)) {
            state.cancelBaritone();
            state.returnRetryTicks = 0;
            state.taskMode = BotState.TaskMode.IDLE;
            state.taskStatus = "returned to base";
            state.emitEvent("TASK_COMPLETE:returned_to_base");
        } else if (!state.isBaritoneBusy()) {
            if (state.returnRetryTicks % 40 == 0) {
                BaritoneAPI.getSettings().allowBreak.value = false;
                BaritoneAPI.getSettings().allowPlace.value = !p.isInWater();
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.basePos, 2));
            }
            state.returnRetryTicks++;
        } else {
            state.returnRetryTicks = 0;
        }
    }

    private void tickDrop(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        if (state.dropCooldown > 0) { state.dropCooldown--; return; }
        Player target = state.dropPlayer.isEmpty()
                ? WorldHelper.findNearestOtherPlayer(p, lvl)
                : WorldHelper.findPlayer(lvl, state.dropPlayer);
        if (target != null) WorldHelper.lookAt(p, target.getEyePosition().add(0, -0.3, 0));
        Inventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) continue;
            String id = BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
            if ("all".equals(state.dropFilter) && InventoryHelper.isKeepItem(id)) continue;
            if ("all".equals(state.dropFilter) || id.contains(state.dropFilter)) {
                int menuSlot = i < 9 ? i + 36 : i;
                gm.handleInventoryMouseClick(p.inventoryMenu.containerId, menuSlot, 1, ClickType.THROW, p);
                state.dropCooldown = 4;
                return;
            }
        }
        state.taskMode = BotState.TaskMode.IDLE;
        state.taskStatus = "dropped " + state.dropFilter;
        state.emitEvent("TASK_COMPLETE:dropped");
    }
}
