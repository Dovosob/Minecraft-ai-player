package io.minepilot.mod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;
import java.util.Set;

/**
 * Spatial scanners, structure protection, leaf-verified tree checks,
 * ore drop mapping, water/lava hazard checks, and orientation helpers.
 */
public final class WorldHelper {

    private WorldHelper() {}

    public static void lookAt(LocalPlayer p, Vec3 target) {
        Vec3 eye = p.getEyePosition();
        double dx = target.x - eye.x, dy = target.y - eye.y, dz = target.z - eye.z;
        float yaw = (float) (Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) (-(Math.atan2(dy, Math.hypot(dx, dz)) * 180.0 / Math.PI));
        p.setYRot(yaw);
        p.setYHeadRot(yaw);
        p.setXRot(Mth.clamp(pitch, -89.0f, 89.0f));
    }

    public static Direction getBestFace(Vec3 eye, BlockPos pos) {
        Vec3 d = eye.subtract(Vec3.atCenterOf(pos));
        return Direction.getNearest(d.x, d.y, d.z);
    }

    public static boolean isSafeBehind(LocalPlayer p, ClientLevel lvl) {
        Vec3 back = p.position().subtract(p.getLookAngle().multiply(1.5, 0, 1.5));
        BlockPos bp = BlockPos.containing(back.x, p.getY() - 1, back.z);
        return !lvl.getBlockState(bp).isAir() || !lvl.getBlockState(bp.below()).isAir();
    }

    public static boolean hasClearHeadroomForSprintJump(LocalPlayer p, ClientLevel lvl) {
        BlockPos headAbove = p.blockPosition().above(2);
        return lvl.getBlockState(headAbove).isAir();
    }

    public static boolean hasLiquidAdjacent(ClientLevel lvl, BlockPos bp) {
        Block[] neighbors = new Block[]{
                lvl.getBlockState(bp.above()).getBlock(),
                lvl.getBlockState(bp.north()).getBlock(),
                lvl.getBlockState(bp.south()).getBlock(),
                lvl.getBlockState(bp.east()).getBlock(),
                lvl.getBlockState(bp.west()).getBlock()
        };
        for (Block b : neighbors) {
            if (b == Blocks.WATER || b == Blocks.LAVA) return true;
        }
        return false;
    }

    /**
     * Maps mined ore block keywords to the actual item IDs they drop in survival.
     */
    public static String oreDropItem(String ore) {
        if (ore == null) return "";
        String low = ore.toLowerCase(Locale.ROOT);
        if (low.contains("iron")) return "raw_iron";
        if (low.contains("copper")) return "raw_copper";
        if (low.contains("gold")) return "raw_gold";
        if (low.contains("zinc")) return "raw_zinc";
        if (low.contains("coal")) return "coal";
        if (low.contains("diamond")) return "diamond";
        if (low.contains("emerald")) return "emerald";
        if (low.contains("lapis")) return "lapis_lazuli";
        if (low.contains("redstone")) return "redstone";
        if (low.contains("quartz")) return "quartz";
        return low;
    }

    /**
     * Structure & modded machine protection: checks player-built blocks and configured
     * mod namespaces (e.g. create, mekanism, ae2) within a 6x4x6 neighborhood.
     */
    public static boolean isNearPlayerStructure(ClientLevel lvl, BlockPos pos, Set<String> protectedNamespaces) {
        for (int dx = -6; dx <= 6; dx++) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dz = -6; dz <= 6; dz++) {
                    Block b = lvl.getBlockState(pos.offset(dx, dy, dz)).getBlock();
                    if (b == Blocks.AIR || b == Blocks.GRASS_BLOCK || b == Blocks.DIRT || b == Blocks.STONE
                            || b == Blocks.SHORT_GRASS || b == Blocks.TALL_GRASS || b == Blocks.WATER) continue;
                    var key = BuiltInRegistries.BLOCK.getKey(b);
                    if (protectedNamespaces.contains(key.getNamespace())) return true;
                    String path = key.getPath();
                    if (path.contains("planks") || path.contains("slab") || path.contains("stairs")
                            || path.contains("fence") || path.contains("door") || path.contains("trapdoor")
                            || path.contains("bed") || path.contains("chest") || path.contains("barrel")
                            || path.contains("furnace") || path.contains("crafting_table") || path.contains("torch")
                            || path.contains("lantern") || path.contains("cobblestone") || path.contains("bricks")
                            || path.contains("glass") || path.contains("stripped_")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Natural trees have leaf canopies above their trunk; log cabins do not.
     */
    public static boolean hasNaturalLeavesAbove(ClientLevel lvl, BlockPos pos) {
        for (int dy = 1; dy <= 9; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    String path = BuiltInRegistries.BLOCK.getKey(lvl.getBlockState(pos.offset(dx, dy, dz)).getBlock()).getPath();
                    if (path.endsWith("_leaves")) return true;
                }
            }
        }
        return false;
    }

    public static boolean matchesLogFilter(BlockState st, String filter) {
        if (st.isAir()) return false;
        String path = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
        if (filter == null || filter.isEmpty() || "all".equals(filter) || "wood".equals(filter) || "log".equals(filter)) {
            return path.equals("oak_log") || path.equals("birch_log") || path.equals("spruce_log")
                    || path.equals("dark_oak_log") || path.equals("acacia_log") || path.equals("cherry_log")
                    || path.equals("jungle_log") || path.equals("mangrove_log");
        }
        return path.equals(filter) || path.contains(filter);
    }

    public static BlockPos findNearestWildLog(LocalPlayer p, ClientLevel lvl, BotState state, String filter, int r) {
        BlockPos o = p.blockPosition();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int dy = -6; dy <= 12; dy++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (dx * dx + dz * dz > r * r) continue;
                    BlockPos bp = o.offset(dx, dy, dz);
                    if (state.blacklistedBlocks.contains(bp)) continue;
                    BlockState st = lvl.getBlockState(bp);
                    if (!matchesLogFilter(st, filter)) continue;
                    double d = dx * dx + dy * dy * 2.0 + dz * dz;
                    if (d < bestDist
                            && hasNaturalLeavesAbove(lvl, bp)
                            && !isNearPlayerStructure(lvl, bp, state.config.protectedNamespaces)) {
                        bestDist = d;
                        best = bp;
                    }
                }
            }
        }
        return best;
    }

    public static BlockPos pickSafeExploreGoal(LocalPlayer p, ClientLevel lvl, BotState state, int dist) {
        for (int tries = 0; tries < 8; tries++) {
            double ang = state.rng.nextDouble() * Math.PI * 2.0;
            int tx = (int) (p.getX() + Math.cos(ang) * dist);
            int tz = (int) (p.getZ() + Math.sin(ang) * dist);
            int ty = Math.max(66, p.blockPosition().getY());
            BlockPos cand = new BlockPos(tx, ty, tz);
            if (lvl.getBlockState(cand).getBlock() != Blocks.WATER) return cand;
        }
        return p.blockPosition().offset(dist, 0, 0);
    }

    public static BlockPos findNearestBlockId(LocalPlayer p, ClientLevel lvl, String exactId, int r) {
        BlockPos o = p.blockPosition();
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos bp = o.offset(dx, dy, dz);
                    if (BuiltInRegistries.BLOCK.getKey(lvl.getBlockState(bp).getBlock()).toString().equals(exactId)) {
                        double d = bp.distSqr(o);
                        if (d < bd) { bd = d; best = bp; }
                    }
                }
            }
        }
        return best;
    }

    public static BlockPos findPreferredBed(LocalPlayer p, ClientLevel lvl, BlockPos ownBedPos, int r) {
        // Always prefer our own claimed bed if it is still a bed!
        if (ownBedPos != null) {
            String path = BuiltInRegistries.BLOCK.getKey(lvl.getBlockState(ownBedPos).getBlock()).getPath();
            if (path.endsWith("_bed")) return ownBedPos;
        }
        BlockPos o = p.blockPosition();
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (int dy = -3; dy <= 3; dy++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos bp = o.offset(dx, dy, dz);
                    if (BuiltInRegistries.BLOCK.getKey(lvl.getBlockState(bp).getBlock()).getPath().endsWith("_bed")) {
                        double d = bp.distSqr(o);
                        if (d < bd) { bd = d; best = bp; }
                    }
                }
            }
        }
        return best;
    }

    public static BlockPos findNearestUnvisitedContainer(LocalPlayer p, ClientLevel lvl, Set<BlockPos> visited, boolean isChest, int r) {
        BlockPos o = p.blockPosition();
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (int dy = -4; dy <= 5; dy++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos bp = o.offset(dx, dy, dz);
                    if (visited.contains(bp)) continue;
                    Block b = lvl.getBlockState(bp).getBlock();
                    boolean ok = isChest
                            ? (b == Blocks.CHEST || b == Blocks.TRAPPED_CHEST || b == Blocks.BARREL)
                            : (b == Blocks.FURNACE || b == Blocks.BLAST_FURNACE || b == Blocks.SMOKER);
                    if (ok) {
                        double d = bp.distSqr(o);
                        if (d < bd) { bd = d; best = bp; }
                    }
                }
            }
        }
        return best;
    }

    public static BlockPos findPlaceableSpot(LocalPlayer p, ClientLevel lvl) {
        BlockPos feet = p.blockPosition();
        for (Direction d : new Direction[]{Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST}) {
            BlockPos spot = feet.relative(d);
            if (lvl.getBlockState(spot).isAir() && !lvl.getBlockState(spot.below()).isAir()) return spot.below();
        }
        return null;
    }

    public static Creeper findNearestCreeper(LocalPlayer p, ClientLevel lvl, double r) {
        Creeper best = null;
        double bd = Double.MAX_VALUE;
        for (Creeper c : lvl.getEntitiesOfClass(Creeper.class, p.getBoundingBox().inflate(r, 3.0, r))) {
            if (!c.isAlive()) continue;
            double d = c.distanceTo(p);
            if (d < bd) { bd = d; best = c; }
        }
        return best;
    }

    public static LivingEntity findNearestHostile(LocalPlayer p, ClientLevel lvl, double r) {
        LivingEntity best = null;
        double bd = Double.MAX_VALUE;
        for (Entity e : lvl.getEntities(p, p.getBoundingBox().inflate(r, 2.5, r))) {
            if (e instanceof LivingEntity le && e instanceof Enemy && le.isAlive()) {
                double d = le.distanceTo(p);
                if (d < bd) { bd = d; best = le; }
            }
        }
        return best;
    }

    public static ItemEntity findNearestWantedDrop(LocalPlayer p, ClientLevel lvl, Set<Integer> ignored, double r) {
        ItemEntity best = null;
        double bd = Double.MAX_VALUE;
        for (ItemEntity ie : lvl.getEntitiesOfClass(ItemEntity.class, p.getBoundingBox().inflate(r, 5.0, r))) {
            if (!ie.isAlive() || ignored.contains(ie.getId())) continue;
            if (lvl.getBlockState(ie.blockPosition()).getBlock() == Blocks.LAVA) continue;
            String path = BuiltInRegistries.ITEM.getKey(ie.getItem().getItem()).getPath();
            if (!path.endsWith("_log") && !path.endsWith("_axe") && !path.endsWith("_pickaxe")
                    && !path.contains("raw_") && !path.equals("coal") && !path.equals("diamond")
                    && !path.equals("emerald") && !path.equals("lapis_lazuli")
                    && !path.equals("redstone") && !path.equals("andesite")) continue;
            double d = ie.distanceTo(p);
            if (d < bd) { bd = d; best = ie; }
        }
        return best;
    }

    public static Player findPlayer(ClientLevel lvl, String name) {
        if (name == null || name.isEmpty()) return null;
        for (Player pl : lvl.players()) {
            if (pl == Minecraft.getInstance().player) continue;
            if (pl.getName().getString().toLowerCase(Locale.ROOT).contains(name.toLowerCase(Locale.ROOT))) return pl;
        }
        return null;
    }

    public static Player findNearestOtherPlayer(LocalPlayer self, ClientLevel lvl) {
        Player best = null;
        double bd = Double.MAX_VALUE;
        for (Player pl : lvl.players()) {
            if (pl == self) continue;
            double d = pl.distanceTo(self);
            if (d < bd) { bd = d; best = pl; }
        }
        return best;
    }
}
