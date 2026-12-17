package me.tony.redstonegenerator;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * The optional Aetherius Core plugin (no compile dependency, looked up by name). While it sends players the
 * Aetherius resource pack, the generator uses its skins (window backgrounds, block models); without it the
 * generator looks vanilla.
 */
public final class AetheriusCore {

    /** Aetherius Core, also under its old (misspelled) name AethieusCore, or null. */
    private static org.bukkit.plugin.Plugin findAetheriusCore() {
        org.bukkit.plugin.Plugin core = org.bukkit.Bukkit.getPluginManager().getPlugin("AetheriusCore");
        return core != null ? core : org.bukkit.Bukkit.getPluginManager().getPlugin("AethieusCore");
    }

    private AetheriusCore() {
    }

    /** True while Aetherius Core is running and players get the Aetherius resource pack. */
    public static boolean packActive() {
        Plugin core = findAetheriusCore();
        if (core == null || !core.isEnabled()) return false;
        try {
            return Boolean.TRUE.equals(core.getClass().getMethod("resourcePackActive").invoke(core));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return false;
        }
    }

    /**
     * The item model of an Aetherius Core skin ("generator", "transformer"), so the items look like the
     * skinned blocks. Null without Aetherius Core, without the resource pack, or when the skin isn't there.
     */
    public static org.bukkit.NamespacedKey skinModel(String id) {
        Plugin core = findAetheriusCore();
        if (core == null || !core.isEnabled()) return null;
        try {
            Object model = core.getClass().getMethod("skinModel", String.class).invoke(core, id);
            return model instanceof String s ? org.bukkit.NamespacedKey.fromString(s) : null;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null; // an older Aetherius Core without skinModel
        }
    }
}
