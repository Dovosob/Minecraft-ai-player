package io.minepilot.mod;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Survival inventory management: auto-armor/shield, human-style hotbar organization,
 * smart tool/weapon/food selection, and 2x2 / 3x3 container-menu crafting helpers.
 */
public final class InventoryHelper {

    private InventoryHelper() {}

    public static void autoEquipBestArmorAndShield(LocalPlayer p, MultiPlayerGameMode gm) {
        Inventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            if (s.getItem() instanceof ArmorItem ai) {
                EquipmentSlot eq = ai.getEquipmentSlot();
                int armorMenuSlot = switch (eq) {
                    case HEAD -> 5;
                    case CHEST -> 6;
                    case LEGS -> 7;
                    case FEET -> 8;
                    default -> -1;
                };
                if (armorMenuSlot < 0) continue;
                ItemStack cur = p.getItemBySlot(eq);
                int curDef = (cur.getItem() instanceof ArmorItem cai) ? cai.getDefense() : -1;
                if (ai.getDefense() > curDef) {
                    int srcMenu = i < 9 ? i + 36 : i;
                    gm.handleInventoryMouseClick(p.inventoryMenu.containerId, srcMenu, 0, ClickType.PICKUP, p);
                    gm.handleInventoryMouseClick(p.inventoryMenu.containerId, armorMenuSlot, 0, ClickType.PICKUP, p);
                    if (!cur.isEmpty()) {
                        gm.handleInventoryMouseClick(p.inventoryMenu.containerId, srcMenu, 0, ClickType.PICKUP, p);
                    }
                    return;
                }
            }
            String path = BuiltInRegistries.ITEM.getKey(s.getItem()).getPath();
            if (path.equals("shield") && p.getOffhandItem().isEmpty()) {
                int srcMenu = i < 9 ? i + 36 : i;
                gm.handleInventoryMouseClick(p.inventoryMenu.containerId, srcMenu, 0, ClickType.PICKUP, p);
                gm.handleInventoryMouseClick(p.inventoryMenu.containerId, 45, 0, ClickType.PICKUP, p);
                return;
            }
        }
    }

    public static void organizeHumanHotbar(LocalPlayer p, MultiPlayerGameMode gm) {
        if (!hasHotbarMatching(p, "_pickaxe")) {
            int best = findBestBackpackItem(p, "_pickaxe");
            if (best >= 9) {
                gm.handleInventoryMouseClick(p.inventoryMenu.containerId, best, 1, ClickType.SWAP, p);
                return;
            }
        }
        if (!hasHotbarMatching(p, "_axe")) {
            int best = findBestBackpackItem(p, "_axe");
            if (best >= 9) {
                gm.handleInventoryMouseClick(p.inventoryMenu.containerId, best, 2, ClickType.SWAP, p);
                return;
            }
        }
        if (!hasHotbarMatching(p, "_sword") && !hasHotbarMatching(p, "_axe")) {
            int best = findBestBackpackItem(p, "_sword");
            if (best >= 9) {
                gm.handleInventoryMouseClick(p.inventoryMenu.containerId, best, 0, ClickType.SWAP, p);
                return;
            }
        }
        if (!hasHotbarMatching(p, "_shovel")) {
            int best = findBestBackpackItem(p, "_shovel");
            if (best >= 9) {
                gm.handleInventoryMouseClick(p.inventoryMenu.containerId, best, 3, ClickType.SWAP, p);
                return;
            }
        }
        if (findBestFoodSlot(p, 0, 9) < 0) {
            int food = findBestFoodSlot(p, 9, 36);
            if (food >= 9) {
                gm.handleInventoryMouseClick(p.inventoryMenu.containerId, food, 4, ClickType.SWAP, p);
            }
        }
    }

    public static boolean hasHotbarMatching(LocalPlayer p, String suffix) {
        for (int i = 0; i < 9; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).getPath().endsWith(suffix)) {
                if (!s.isDamageableItem() || s.getMaxDamage() - s.getDamageValue() > 2) return true;
            }
        }
        return false;
    }

    public static int findBestBackpackItem(LocalPlayer p, String suffix) {
        int best = -1, bestTier = -1;
        for (int i = 9; i < 36; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.isEmpty()) continue;
            if (s.isDamageableItem() && s.getMaxDamage() - s.getDamageValue() <= 2) continue;
            String path = BuiltInRegistries.ITEM.getKey(s.getItem()).getPath();
            if (!path.endsWith(suffix)) continue;
            int tier = toolTier(path);
            if (tier > bestTier) { bestTier = tier; best = i; }
        }
        return best;
    }

    public static int toolTier(String path) {
        if (path.startsWith("netherite_")) return 5;
        if (path.startsWith("diamond_")) return 4;
        if (path.startsWith("iron_")) return 3;
        if (path.startsWith("stone_")) return 2;
        if (path.startsWith("wooden_")) return 1;
        return 0;
    }

    public static int countMatchingLogs(LocalPlayer p, String filter) {
        int sum = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.isEmpty()) continue;
            String path = BuiltInRegistries.ITEM.getKey(s.getItem()).getPath();
            if ("all".equals(filter) || "wood".equals(filter) || "log".equals(filter) || filter == null || filter.isEmpty()) {
                if (path.endsWith("_log")) sum += s.getCount();
            } else if (path.equals(filter) || path.contains(filter)) {
                sum += s.getCount();
            }
        }
        return sum;
    }

    public static int countItem(LocalPlayer p, String sub) {
        int sum = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.isEmpty()) continue;
            if (BuiltInRegistries.ITEM.getKey(s.getItem()).toString().contains(sub)) sum += s.getCount();
        }
        return sum;
    }

    public static int countRawMeat(LocalPlayer p) {
        int c = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = p.getInventory().getItem(i);
            if (st.isEmpty()) continue;
            String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
            if (path.equals("beef") || path.equals("porkchop") || path.equals("mutton") || path.equals("chicken")) {
                c += st.getCount();
            }
        }
        return c;
    }

    public static boolean hasUsableItem(LocalPlayer p, String sub) {
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.isEmpty()) continue;
            if (BuiltInRegistries.ITEM.getKey(s.getItem()).toString().contains(sub)) {
                if (!s.isDamageableItem() || s.getMaxDamage() - s.getDamageValue() > 4) return true;
            }
        }
        return false;
    }

    public static boolean hasRequiredPickaxe(LocalPlayer p, String ore) {
        if (ore.contains("diamond") || ore.contains("gold") || ore.contains("emerald") || ore.contains("redstone")) {
            return hasUsableItem(p, "iron_pickaxe") || hasUsableItem(p, "diamond_pickaxe") || hasUsableItem(p, "netherite_pickaxe");
        }
        if (ore.contains("iron") || ore.contains("lapis") || ore.contains("copper") || ore.contains("zinc")) {
            return hasUsableItem(p, "stone_pickaxe") || hasUsableItem(p, "iron_pickaxe")
                    || hasUsableItem(p, "diamond_pickaxe") || hasUsableItem(p, "netherite_pickaxe");
        }
        return hasUsableItem(p, "_pickaxe");
    }

    public static boolean isInventoryFull(LocalPlayer p) {
        for (int i = 0; i < 36; i++) {
            if (p.getInventory().getItem(i).isEmpty()) return false;
        }
        return true;
    }

    public static boolean selectHotbarItem(LocalPlayer p, MultiPlayerGameMode gm, String sub) {
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.isEmpty()) continue;
            if (BuiltInRegistries.ITEM.getKey(s.getItem()).toString().contains(sub)) {
                if (i < 9) {
                    p.getInventory().selected = i;
                } else {
                    gm.handleInventoryMouseClick(p.inventoryMenu.containerId, i, 7, ClickType.SWAP, p);
                    p.getInventory().selected = 7;
                }
                return true;
            }
        }
        return false;
    }

    public static void selectBestToolForBlock(LocalPlayer p, MultiPlayerGameMode gm, BlockState st) {
        Inventory inv = p.getInventory();
        int best = -1;
        float bestSpeed = 1.0f;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            if (s.isDamageableItem() && s.getMaxDamage() - s.getDamageValue() <= 2) continue;
            float spd = s.getDestroySpeed(st);
            if (spd > bestSpeed + 0.1f) { bestSpeed = spd; best = i; }
        }
        if (best >= 0) {
            if (best < 9) inv.selected = best;
            else {
                gm.handleInventoryMouseClick(p.inventoryMenu.containerId, best, 1, ClickType.SWAP, p);
                inv.selected = 1;
            }
        }
    }

    public static void selectSmartQuarryTool(LocalPlayer p, MultiPlayerGameMode gm, BlockState st) {
        String bPath = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
        boolean needsIron = bPath.contains("diamond") || bPath.contains("gold") || bPath.contains("redstone")
                || bPath.contains("emerald") || bPath.contains("deepslate");
        if (!needsIron && (bPath.equals("stone") || bPath.equals("cobblestone") || bPath.equals("andesite")
                || bPath.equals("granite") || bPath.equals("diorite") || bPath.equals("coal_ore")
                || bPath.equals("iron_ore") || bPath.equals("copper_ore"))) {
            if (selectHotbarItem(p, gm, "stone_pickaxe")) return;
        }
        selectBestToolForBlock(p, gm, st);
    }

    public static void selectBestWeapon(LocalPlayer p) {
        int best = -1, bestScore = 0;
        for (int i = 0; i < 9; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.isEmpty()) continue;
            String id = BuiltInRegistries.ITEM.getKey(s.getItem()).getPath();
            int score = id.contains("netherite_sword") ? 12 : id.contains("diamond_sword") ? 11
                    : id.contains("diamond_axe") ? 10 : id.contains("iron_sword") ? 9
                    : id.contains("iron_axe") ? 8 : id.contains("stone_sword") ? 7
                    : id.contains("stone_axe") ? 6 : id.contains("_axe") ? 5 : 0;
            if (score > bestScore) { bestScore = score; best = i; }
        }
        if (best >= 0) p.getInventory().selected = best;
    }

    public static int findBestFoodSlot(LocalPlayer p, int start, int end) {
        int best = -1, bestScore = 0;
        for (int i = start; i < end; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.isEmpty() || !s.has(DataComponents.FOOD)) continue;
            String path = BuiltInRegistries.ITEM.getKey(s.getItem()).getPath();
            if (path.equals("rotten_flesh") || path.equals("spider_eye") || path.equals("pufferfish")
                    || path.equals("poisonous_potato") || path.equals("chicken")) continue;
            int score = path.startsWith("cooked_") || path.equals("golden_carrot") ? 10
                    : path.equals("bread") || path.equals("baked_potato") ? 8
                    : path.equals("apple") || path.equals("carrot") ? 5 : 3;
            if (score > bestScore) { bestScore = score; best = i; }
        }
        return best;
    }

    public static boolean trySelectBestSafeFood(LocalPlayer p, MultiPlayerGameMode gm) {
        int slot = findBestFoodSlot(p, 0, 36);
        if (slot < 0) return false;
        if (slot < 9) p.getInventory().selected = slot;
        else {
            gm.handleInventoryMouseClick(p.inventoryMenu.containerId, slot, 4, ClickType.SWAP, p);
            p.getInventory().selected = 4;
        }
        return true;
    }

    public static boolean isKeepItem(String id) {
        return id.contains("pickaxe") || id.contains("_axe") || id.contains("shovel") || id.contains("sword")
                || id.contains("shield") || id.contains("torch") || id.contains("cooked_") || id.contains("bread")
                || id.contains("apple") || id.contains("carrot") || id.contains("bucket") || id.contains("stick")
                || id.contains("crafting_table");
    }

    // ---- 2x2 and 3x3 crafting grid helpers ----

    public static void craftIn2x2Single(LocalPlayer p, MultiPlayerGameMode gm, String itemSub) {
        AbstractContainerMenu m = p.inventoryMenu;
        int src = findMenuSlot(m, 9, 45, itemSub);
        if (src < 0) return;
        gm.handleInventoryMouseClick(m.containerId, src, 0, ClickType.PICKUP, p);
        gm.handleInventoryMouseClick(m.containerId, 1, 1, ClickType.PICKUP, p);
        gm.handleInventoryMouseClick(m.containerId, src, 0, ClickType.PICKUP, p);
        gm.handleInventoryMouseClick(m.containerId, 0, 0, ClickType.QUICK_MOVE, p);
    }

    public static void craftIn2x2Vertical(LocalPlayer p, MultiPlayerGameMode gm, String topSub, String botSub) {
        AbstractContainerMenu m = p.inventoryMenu;
        placeOneInMenuSlot(p, gm, m, topSub, 1);
        placeOneInMenuSlot(p, gm, m, botSub, 3);
        gm.handleInventoryMouseClick(m.containerId, 0, 0, ClickType.QUICK_MOVE, p);
    }

    public static void craftIn2x2Fill(LocalPlayer p, MultiPlayerGameMode gm, String sub) {
        AbstractContainerMenu m = p.inventoryMenu;
        for (int gs : new int[]{1, 2, 3, 4}) placeOneInMenuSlot(p, gm, m, sub, gs);
        gm.handleInventoryMouseClick(m.containerId, 0, 0, ClickType.QUICK_MOVE, p);
    }

    public static void placeOneInMenuSlot(LocalPlayer p, MultiPlayerGameMode gm, AbstractContainerMenu m, String sub, int targetSlot) {
        int start = (m instanceof CraftingMenu) ? 10 : 9;
        int end = (m instanceof CraftingMenu) ? 46 : 45;
        int src = findMenuSlot(m, start, end, sub);
        if (src < 0) return;
        gm.handleInventoryMouseClick(m.containerId, src, 0, ClickType.PICKUP, p);
        gm.handleInventoryMouseClick(m.containerId, targetSlot, 1, ClickType.PICKUP, p);
        gm.handleInventoryMouseClick(m.containerId, src, 0, ClickType.PICKUP, p);
    }

    public static int findMenuSlot(AbstractContainerMenu m, int start, int end, String sub) {
        for (int i = start; i < Math.min(end, m.slots.size()); i++) {
            ItemStack s = m.slots.get(i).getItem();
            if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().contains(sub)) return i;
        }
        return -1;
    }
}
