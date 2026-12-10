package ru.diamondsmp.clans;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;

public final class Messages {
    public static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final DiamondClans plugin;
    private YamlConfiguration cfg = new YamlConfiguration();

    public Messages(DiamondClans plugin) { this.plugin = plugin; }

    public void load() {
        File f = new File(plugin.getDataFolder(), "messages.yml");
        if (!f.exists()) plugin.saveResource("messages.yml", false);
        cfg = YamlConfiguration.loadConfiguration(f);
    }

    /** kv — пары «ключ, значение», подставляются вместо {ключ}. */
    public String raw(String key, String... kv) {
        String s = cfg.getString(key, "&cОтсутствует сообщение: " + key);
        s = s.replace("%prefix%", plugin.getConfig().getString("settings.prefix", ""));
        for (int i = 0; i + 1 < kv.length; i += 2) s = s.replace("{" + kv[i] + "}", kv[i + 1]);
        return s;
    }

    public Component component(String key, String... kv) { return LEGACY.deserialize(raw(key, kv)); }

    public void send(CommandSender to, String key, String... kv) { to.sendMessage(component(key, kv)); }

    public static Component color(String legacy) { return LEGACY.deserialize(legacy); }
}
