package me.tony.redstonegenerator;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * The optional Aethieus Core plugin (no compile dependency, looked up by name). While it sends players the
 * Aethieus resource pack, the generator uses its skins (window backgrounds, block models); without it the
 * generator looks vanilla.
 */
public final class AethieusCore {

    private AethieusCore() {
    }

    /** True while Aethieus Core is running and players get the Aethieus resource pack. */
    public static boolean packActive() {
        Plugin core = Bukkit.getPluginManager().getPlugin("AethieusCore");
        if (core == null || !core.isEnabled()) return false;
        try {
            return Boolean.TRUE.equals(core.getClass().getMethod("resourcePackActive").invoke(core));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return false;
        }
    }

    /**
     * The item model of an Aethieus Core skin ("generator", "transformer"), so the items look like the
     * skinned blocks. Null without Aethieus Core, without the resource pack, or when the skin isn't there.
     */
    public static org.bukkit.NamespacedKey skinModel(String id) {
        Plugin core = Bukkit.getPluginManager().getPlugin("AethieusCore");
        if (core == null || !core.isEnabled()) return null;
        try {
            Object model = core.getClass().getMethod("skinModel", String.class).invoke(core, id);
            return model instanceof String s ? org.bukkit.NamespacedKey.fromString(s) : null;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null; // an older Aethieus Core without skinModel
        }
    }
}
