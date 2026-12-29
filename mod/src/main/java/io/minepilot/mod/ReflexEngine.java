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
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Skeleton;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 20-TPS autonomous survival reflexes and passive human habits.
 * Runs entirely client-side with zero LLM latency so the bot stays alive on its own.
 */
public final class ReflexEngine {

    private final BotState state;

    public ReflexEngine(BotState state) {
        this.state = state;
    }

    /**
     * Runs reflexes. Returns true if an active reflex owns this tick and the FSM should pause.
     */
    public boolean tick(Minecraft mc, LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        if (state.attackCooldown > 0) state.attackCooldown--;
        if (state.playerHitCooldown > 0) state.playerHitCooldown--;
        if (state.doorCloseCooldown > 0) state.doorCloseCooldown--;

        // --- REFLEX 0: 0ms STOP & RESPAWN ON DEATH ---
        if (p.isDeadOrDying()) {
            state.stopAll(mc, "died -> idle");
            state.emitEvent("DIED");
            p.respawn();
            return true;
        }

        // --- DETECT PLAYER HIT (PvP awareness) ---
        float curHp = p.getHealth();
        if (curHp < state.lastKnownHealth - 0.5f && state.playerHitCooldown == 0 && state.taskMode != BotState.TaskMode.PVP) {
            Player attacker = WorldHelper.findNearestOtherPlayer(p, lvl);
            if (attacker != null && attacker.distanceTo(p) < 5.5) {
                state.playerHitCooldown = 60;
                state.emitEvent("HIT_BY_PLAYER:" + attacker.getName().getString());
            }
        }
        state.lastKnownHealth = curHp;

        // --- PASSIVE HABIT 1: AUTO-EQUIP ARMOR, SHIELD & CLEAN HOTBAR ---
        if (state.tickCounter % 30 == 0 && mc.screen == null && state.eatTicks == 0 && state.activeDigBlock == null) {
            InventoryHelper.autoEquipBestArmorAndShield(p, gm);
            InventoryHelper.organizeHumanHotbar(p, gm);
        }

        // --- PASSIVE HABIT 2: AUTO-CLOSE BASE DOOR BEHIND SELF ---
        if (state.tickCounter % 10 == 0 && state.doorCloseCooldown == 0 && mc.screen == null
                && state.basePos != null && p.blockPosition().distSqr(state.basePos) < 18 * 18) {
            tryCloseDoorBehind(p, lvl, gm);
        }

        // --- PASSIVE HABIT 3: BARITONE WATER-PLACE DEADLOCK GUARD ---
        // Baritone's MovementPillar deadlocks when allowPlace=true while standing in water.
        if (p.isInWater() && state.isBaritoneBusy() && BaritoneAPI.getSettings().allowPlace.value) {
            BaritoneAPI.getSettings().allowPlace.value = false;
        }

        // --- PASSIVE HABIT 4: SPRINT-JUMPING FOR FASTER SURFACE TRAVEL ---
        if (state.config.enableSprintJump
                && mc.screen == null
                && state.activeDigBlock == null
                && !p.isInWater()
                && p.onGround()
                && p.isSprinting()
                && p.getFoodData().getFoodLevel() > 10
                && state.isBaritoneBusy()
                && (state.taskMode == BotState.TaskMode.GOTO
                    || state.taskMode == BotState.TaskMode.RETURN_BASE
                    || state.taskMode == BotState.TaskMode.PVP
                    || state.taskMode == BotState.TaskMode.FOLLOW)
                && WorldHelper.hasClearHeadroomForSprintJump(p, lvl)) {
            mc.options.keyJump.setDown(true);
        }

        // --- REFLEX 1: ANTI-DROWNING (CRITICAL) ---
        if (p.isInWater() && p.getAirSupply() < (int) (p.getMaxAirSupply() * 0.6)) {
            state.reflexWarning = "WARNING: DROWNING";
            mc.options.keyJump.setDown(true);
            return true;
        } else if ("WARNING: DROWNING".equals(state.reflexWarning)) {
            if (!p.isInWater() || p.getAirSupply() >= p.getMaxAirSupply() - 10) {
                mc.options.keyJump.setDown(false);
                state.reflexWarning = "";
            } else {
                mc.options.keyJump.setDown(true);
                return true;
            }
        }

        // --- REFLEX 2: CREEPER EVADE (< 6.5 blocks) ---
        Creeper creeper = WorldHelper.findNearestCreeper(p, lvl, 6.5);
        if (creeper != null) {
            if (state.fleeTicks == 0) state.saveBaritoneBeforeReflex();
            state.reflexWarning = "FLEEING CREEPER";
            state.cancelBaritone();
            Vec3 away = p.position().subtract(creeper.position()).normalize();
            Vec3 escape = p.position().add(away.scale(8.0));
            WorldHelper.lookAt(p, escape.add(0, 1.5, 0));
            mc.options.keyUp.setDown(true);
            mc.options.keySprint.setDown(true);
            mc.options.keyJump.setDown(p.horizontalCollision || p.isInWater());
            state.fleeTicks = 30;
            return true;
        } else if (state.fleeTicks > 0) {
            state.fleeTicks--;
            if (state.fleeTicks == 0) {
                state.releaseKeys(mc);
                state.reflexWarning = "";
                state.resumeBaritoneAfterReflex(p);
            }
            return true;
        }

        // --- REFLEX 3: SMART AUTO-EAT & AUTO-HEAL (SEAMLESS RESUME) ---
        if (state.eatTicks > 0) {
            state.eatTicks--;
            mc.options.keyUse.setDown(true);
            int targetFood = p.getHealth() < 18.0f ? 19 : 18;
            if (state.eatTicks == 0 || p.getFoodData().getFoodLevel() >= targetFood) {
                mc.options.keyUse.setDown(false);
                state.eatTicks = 0;
                if (p.getFoodData().getFoodLevel() < targetFood && InventoryHelper.trySelectBestSafeFood(p, gm)) {
                    state.eatTicks = 36;
                } else {
                    state.reflexWarning = "";
                    state.resumeBaritoneAfterReflex(p);
                }
            }
            return true;
        }
        boolean needEat = p.getFoodData().getFoodLevel() <= 14
                || (p.getHealth() < 14.0f && p.getFoodData().getFoodLevel() < 19);
        if (needEat && mc.screen == null && InventoryHelper.trySelectBestSafeFood(p, gm)) {
            state.saveBaritoneBeforeReflex();
            state.cancelBaritone();
            state.releaseMoveKeys(mc);
            state.eatTicks = 36;
            state.reflexWarning = "EATING";
            mc.options.keyUse.setDown(true);
            return true;
        }

        // --- REFLEX 4: SMART HOSTILE COMBAT (STRAFE + JUMP-CRITS + SHIELD) ---
        LivingEntity hostile = WorldHelper.findNearestHostile(p, lvl, 4.5);
        if (hostile != null && !(hostile instanceof Creeper)) {
            state.saveBaritoneBeforeReflex();
            state.cancelBaritone();
            fightTargetSmart(mc, p, gm, hostile);
            state.reflexWarning = "FIGHTING " + hostile.getName().getString();
            return true;
        } else if (state.reflexWarning.startsWith("FIGHTING ")) {
            state.releaseKeys(mc);
            state.reflexWarning = "";
            state.resumeBaritoneAfterReflex(p);
        }

        // --- REFLEX 5: NIGHT SELF-PRESERVATION ---
        long dayTime = lvl.getDayTime() % 24000L;
        boolean isNight = dayTime >= 12500L && dayTime <= 23200L;
        if (state.config.enableNightRetreat && isNight && p.getArmorValue() < 10 && state.basePos != null
                && (state.taskMode == BotState.TaskMode.CHOP_WOOD
                    || state.taskMode == BotState.TaskMode.HUNT
                    || (state.taskMode == BotState.TaskMode.MINE_ORE && p.getY() > 55))) {
            double distBase = p.position().distanceTo(Vec3.atCenterOf(state.basePos));
            if (distBase > 14.0 && !state.nightRetreating) {
                state.nightRetreating = true;
                state.reflexWarning = "NIGHT_RETREAT";
                BaritoneAPI.getSettings().allowBreak.value = false;
                BaritoneAPI.getSettings().allowPlace.value = !p.isInWater();
                state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.basePos, 2));
                state.taskStatus = "night retreat to base " + state.basePos.toShortString();
                return true;
            }
            if (state.nightRetreating) {
                if (distBase <= 3.5) {
                    state.cancelBaritone();
                    state.taskStatus = "waiting at base until morning";
                    if (state.tickCounter % 40 == 0) trySleepNearby(p, lvl, gm);
                } else if (!state.isBaritoneBusy() && state.tickCounter % 40 == 0) {
                    BaritoneAPI.getSettings().allowBreak.value = false;
                    BaritoneAPI.getSettings().allowPlace.value = !p.isInWater();
                    state.baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(state.basePos, 2));
                }
                return true;
            }
        } else if (!isNight && state.nightRetreating) {
            state.nightRetreating = false;
            state.reflexWarning = "";
            state.activeBlock = null;
        }

        return false;
    }

    public void fightTargetSmart(Minecraft mc, LocalPlayer p, MultiPlayerGameMode gm, LivingEntity target) {
        InventoryHelper.selectBestWeapon(p);
        WorldHelper.lookAt(p, target.getEyePosition().add(0, -0.25, 0));
        double d = p.distanceTo(target);
        boolean hasShield = BuiltInRegistries.ITEM.getKey(p.getOffhandItem().getItem()).getPath().equals("shield");

        if (hasShield && target instanceof Skeleton && d > 3.2 && p.getAttackStrengthScale(0.5f) < 0.85f) {
            mc.options.keyUse.setDown(true);
        } else {
            mc.options.keyUse.setDown(false);
        }

        mc.options.keyLeft.setDown((state.tickCounter / 20) % 2 == 0);
        mc.options.keyRight.setDown((state.tickCounter / 20) % 2 == 1);
        if (d > 3.0) {
            mc.options.keyUp.setDown(true);
            mc.options.keyDown.setDown(false);
            mc.options.keySprint.setDown(true);
        } else if (d < 2.0 && WorldHelper.isSafeBehind(p, mc.level)) {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(true);
            mc.options.keySprint.setDown(false);
        } else {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
        }

        if (d <= 3.5 && p.onGround() && p.getHealth() > 10.0f && p.getAttackStrengthScale(0.5f) >= 0.78f) {
            mc.options.keyJump.setDown(true);
        } else {
            mc.options.keyJump.setDown(p.horizontalCollision || p.isInWater());
        }

        if (d <= 3.5 && state.attackCooldown == 0 && p.getAttackStrengthScale(0.5f) >= 0.90f) {
            mc.options.keyUse.setDown(false);
            gm.attack(p, target);
            p.swing(InteractionHand.MAIN_HAND);
            state.attackCooldown = 10;
        }
    }

    public void trySleepNearby(LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        BlockPos bed = WorldHelper.findPreferredBed(p, lvl, state.ownBedPos, 5);
        if (bed != null && p.getEyePosition().distanceTo(Vec3.atCenterOf(bed)) <= 4.5) {
            state.basePos = bed;
            if (state.ownBedPos == null) state.ownBedPos = bed;
            WorldHelper.lookAt(p, Vec3.atCenterOf(bed));
            gm.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(bed), Direction.UP, bed, false));
        }
    }

    private void tryCloseDoorBehind(LocalPlayer p, ClientLevel lvl, MultiPlayerGameMode gm) {
        Vec3 look = p.getLookAngle();
        BlockPos o = p.blockPosition();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                BlockPos bp = o.offset(dx, 0, dz);
                BlockState st = lvl.getBlockState(bp);
                if (st.getBlock() instanceof DoorBlock && st.hasProperty(DoorBlock.OPEN) && st.getValue(DoorBlock.OPEN)) {
                    Vec3 toDoor = Vec3.atCenterOf(bp).subtract(p.position());
                    double dist = toDoor.horizontalDistance();
                    if (dist >= 1.7 && dist <= 3.1 && toDoor.normalize().dot(look) < -0.25) {
                        gm.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(bp), Direction.UP, bp, false));
                        state.doorCloseCooldown = 40;
                        return;
                    }
                }
            }
        }
    }
}
