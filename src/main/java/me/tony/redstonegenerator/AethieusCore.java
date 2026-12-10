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
}
