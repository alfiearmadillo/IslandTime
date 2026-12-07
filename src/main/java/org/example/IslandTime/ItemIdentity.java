package org.example.islandtime;

import java.util.Base64;
import java.util.Locale;

import com.mojang.authlib.properties.Property;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

/**
 * Reads the identifying parts of an item (registry ID, SkyBlock ID, skull texture hash) and matches
 * what a living entity wears or holds against {@link BlockHighlightManager.WornFilter worn item filters}.
 */
final class ItemIdentity {

    private ItemIdentity() {}

    /** Reads the SkyBlock item ID (custom_data.id) from an item stack, or null. */
    static String skyBlockId(ItemStack stack) {
        try {
            CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
            if (customData == null || customData.isEmpty()) return null;
            String id = customData.copyTag().getString("id").orElse(null);
            return id == null || id.isEmpty() ? null : id;
        } catch (Exception e) {
            return null;
        }
    }

    /** Reads the skull texture hash from a player head item's profile, or null. */
    static String skullTextureHash(ItemStack stack) {
        try {
            var profile = stack.get(DataComponents.PROFILE);
            if (profile == null) return null;
            for (Property prop : profile.partialProfile().properties().get("textures")) {
                String hash = textureHash(new String(Base64.getDecoder().decode(prop.value())));
                if (hash != null) return hash;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Extracts the texture hash from decoded texture JSON, or null. */
    static String textureHash(String decodedJson) {
        int urlIdx = decodedJson.indexOf("textures.minecraft.net/texture/");
        if (urlIdx < 0) return null;
        int hashStart = urlIdx + "textures.minecraft.net/texture/".length();
        int hashEnd = decodedJson.indexOf('"', hashStart);
        if (hashEnd < 0) hashEnd = decodedJson.indexOf('}', hashStart);
        if (hashEnd < 0) return null;
        return decodedJson.substring(hashStart, hashEnd);
    }

    /** Returns the equipment slot a worn filter's slot name stands for, or null for an unknown name. */
    static EquipmentSlot slotOf(String slotName) {
        return switch (slotName) {
            case "head" -> EquipmentSlot.HEAD;
            case "chest" -> EquipmentSlot.CHEST;
            case "legs" -> EquipmentSlot.LEGS;
            case "feet" -> EquipmentSlot.FEET;
            case "mainhand" -> EquipmentSlot.MAINHAND;
            case "offhand" -> EquipmentSlot.OFFHAND;
            default -> null;
        };
    }

    /** The worn filter slot name for an equipment slot, or null for slots worn filters don't cover. */
    static String nameOf(EquipmentSlot slot) {
        return switch (slot) {
            case HEAD -> "head";
            case CHEST -> "chest";
            case LEGS -> "legs";
            case FEET -> "feet";
            case MAINHAND -> "mainhand";
            case OFFHAND -> "offhand";
            default -> null;
        };
    }

    /**
     * Returns true if the entity matches every filter: the item in each filter's slot has to match.
     * Partial mode matches IDs, SkyBlock IDs and texture hashes by "contains" instead of exactly.
     */
    static boolean wearsAll(LivingEntity entity, java.util.List<BlockHighlightManager.WornFilter> filters,
                            boolean partial) {
        for (BlockHighlightManager.WornFilter filter : filters) {
            EquipmentSlot slot = slotOf(filter.slot());
            if (slot == null || !matches(entity.getItemBySlot(slot), filter, partial)) return false;
        }
        return true;
    }

    static boolean matches(ItemStack stack, BlockHighlightManager.WornFilter filter, boolean partial) {
        if (stack.isEmpty()) return false;
        String text = filter.text();
        switch (filter.kind()) {
            case SKULL: {
                String hash = skullTextureHash(stack);
                if (hash == null) return false;
                return partial ? hash.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT)) : hash.equals(text);
            }
            case SKYBLOCK: {
                String id = skyBlockId(stack);
                if (id == null) return false;
                return partial ? id.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT)) : id.equalsIgnoreCase(text);
            }
            default: {
                String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                String wanted = text.toLowerCase(Locale.ROOT);
                if (!partial && wanted.indexOf(':') < 0) wanted = "minecraft:" + wanted;
                return BlockHighlightManager.idMatches(wanted, id, partial);
            }
        }
    }
}
