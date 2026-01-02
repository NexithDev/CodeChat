package dev.codesucht.codechat.proxy;

import dev.codesucht.codechat.common.Bridge;
import dev.codesucht.codechat.common.Jsons;
import dev.codesucht.codechat.common.Payloads;
import net.md_5.bungee.api.Callback;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.api.event.PluginMessageEvent;
import net.md_5.bungee.event.EventHandler;

import java.nio.charset.StandardCharsets;
import net.md_5.bungee.config.Configuration;
import net.md_5.bungee.config.ConfigurationProvider;
import net.md_5.bungee.config.YamlConfiguration;
import java.io.File;
import java.io.IOException;

public final class CodeChatProxy extends Plugin implements Listener {
    private Configuration cfg;
    @Override
    public void onEnable() {
        getProxy().registerChannel(Bridge.CHANNEL);
        getProxy().getPluginManager().registerListener(this, this);
        loadConfig();
    }

    @EventHandler
    public void onPluginMessage(PluginMessageEvent e) {
        if (!e.getTag().equalsIgnoreCase(Bridge.CHANNEL)) return;
        byte[] data = e.getData();
        String payload = new String(data, StandardCharsets.UTF_8);
        int idx = payload.indexOf('\n');
        if (idx <= 0) return;
        String type = payload.substring(0, idx);
        String json = payload.substring(idx + 1);
        Bridge.MessageType mt = Bridge.MessageType.valueOf(type);
        switch (mt) {
            case PM_SEND -> handlePmSend(json);
            case BROADCAST -> { if (cfg.getBoolean("network.announce", true)) fanout(payload); }
            case CHATCLEAR -> { if (cfg.getBoolean("network.chatclear", true)) fanout(payload); }
            // Werbung removed
            default -> {}
        }
    }

    private void handlePmSend(String json) {
        Payloads.PrivateMessageSend s = Jsons.fromJson(json, Payloads.PrivateMessageSend.class);
        if (!cfg.getBoolean("network.msg", true)) {
            // Do not deliver cross-server when disabled; notify sender not found
            ProxiedPlayer fromOnly = getProxy().getPlayer(s.from());
            if (fromOnly != null) {
                Payloads.PrivateMessageNotFound nf = new Payloads.PrivateMessageNotFound(s.from(), s.to());
                String back = Bridge.MessageType.PM_NOT_FOUND.name() + "\n" + Jsons.toJson(nf);
                sendToServer(fromOnly, back);
            }
            return;
        }
        ProxiedPlayer target = getProxy().getPlayer(s.to());
        ProxiedPlayer from = getProxy().getPlayer(s.from());
        if (target == null) {
            // notify sender server not-found
            if (from != null) {
                Payloads.PrivateMessageNotFound nf = new Payloads.PrivateMessageNotFound(s.from(), s.to());
                String back = Bridge.MessageType.PM_NOT_FOUND.name() + "\n" + Jsons.toJson(nf);
                sendToServer(from, back);
            }
            return;
        }
        // Deliver to target server
        Payloads.PrivateMessageDeliver d = new Payloads.PrivateMessageDeliver(s.to(), "§8[§a" + s.from() + " §7-> §aDu§8] §r" + s.content());
        String pass = Bridge.MessageType.PM_DELIVER.name() + "\n" + Jsons.toJson(d);
        sendToServer(target, pass);
        // Also echo to sender's server to show sender format
        if (from != null) {
            Payloads.PrivateMessageEcho echo = new Payloads.PrivateMessageEcho(s.from(), "§8[§aDu §7-> §a" + s.to() + "§8] §r" + s.content());
            String back = Bridge.MessageType.PM_ECHO.name() + "\n" + Jsons.toJson(echo);
            sendToServer(from, back);
        }
    }

    private void fanout(String payload) {
        for (ProxiedPlayer p : getProxy().getPlayers()) sendToServer(p, payload);
    }

    private void sendToServer(ProxiedPlayer player, String payload) {
        if (player.getServer() == null) return;
        player.getServer().sendData(Bridge.CHANNEL, payload.getBytes(StandardCharsets.UTF_8));
    }

    private void loadConfig() {
        try {
            if (!getDataFolder().exists()) getDataFolder().mkdirs();
            File file = new File(getDataFolder(), "config.yml");
            if (!file.exists()) {
                // create default
                Configuration def = new Configuration();
                def.set("network.msg", true);
                def.set("network.announce", true);
                def.set("network.chatclear", true);
                ConfigurationProvider.getProvider(YamlConfiguration.class).save(def, file);
            }
            cfg = ConfigurationProvider.getProvider(YamlConfiguration.class).load(file);
        } catch (IOException e) {
            getLogger().severe("Failed to load config.yml: " + e.getMessage());
            cfg = new Configuration();
        }
    }
}
