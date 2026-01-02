package dev.codesucht.codechat.paper;

import dev.codesucht.codechat.common.Bridge;
import dev.codesucht.codechat.common.Jsons;
import dev.codesucht.codechat.common.Payloads;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.milkbowl.vault.chat.Chat;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.EventPriority;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class CodeChatPlugin extends JavaPlugin implements Listener {
    private final MiniMessage mm = MiniMessage.builder().tags(TagResolver.standard()).build();
    private static final Pattern IMG_WRAPPER = Pattern.compile("%imgfix_\\{([^}]+)}%", Pattern.CASE_INSENSITIVE);
    private final LegacyComponentSerializer legacy = LegacyComponentSerializer.legacySection();
    private Chat vaultChat;

    private final Map<UUID, UUID> lastPm = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> ignores = new ConcurrentHashMap<>();
    private static class TpaRequest { UUID from; UUID to; boolean here; long expireAt; }
    private final Map<UUID, TpaRequest> pendingIncoming = new ConcurrentHashMap<>(); // key: target UUID
    private final Map<UUID, TpaRequest> pendingOutgoing = new ConcurrentHashMap<>(); // key: sender UUID
    private org.bukkit.configuration.file.FileConfiguration messages;

    @Override
    public void onEnable() {
    saveDefaultConfig();
    saveResource("messages.yml", false);
    this.messages = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new java.io.File(getDataFolder(), "messages.yml"));
        Bukkit.getMessenger().registerOutgoingPluginChannel(this, Bridge.CHANNEL);
        Bukkit.getMessenger().registerIncomingPluginChannel(this, Bridge.CHANNEL, (ch, p, bytes) -> onBridge(bytes));
        getServer().getPluginManager().registerEvents(this, this);
        hookVault();

        // Commands
        getCommand("msg").setExecutor((sender, cmd, lbl, args) -> {
            if (!(sender instanceof Player sp)) { sender.sendMessage(colorize(msg("player-only"))); return true; }
            if (args.length < 2) { sender.sendMessage("/msg <spieler> <nachricht>"); return true; }
            Player local = Bukkit.getPlayerExact(args[0]);
            String msg = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
            if (sp.getName().equalsIgnoreCase(args[0])) { sp.sendMessage(colorize(msg("cannot-message-yourself"))); return true; }
            if (local != null) {
                // Local delivery with ignore check
                if (isIgnored(local.getUniqueId(), sp.getUniqueId())) { sp.sendMessage(colorize(msg("target-ignores-you"))); return true; }
                deliverPmLocal(sp.getName(), sp.getUniqueId(), local.getName(), local.getUniqueId(), msg);
            } else {
                // Send over proxy, proxy decides via its config
                Payloads.PrivateMessageSend send = new Payloads.PrivateMessageSend(sp.getName(), args[0], msg, true);
                sendBridge(Bridge.MessageType.PM_SEND, Jsons.toJson(send));
                // do not show immediate echo; proxy will send PM_ECHO on success or PM_NOT_FOUND otherwise
            }
            return true;
        });

        getCommand("reply").setExecutor((sender, cmd, lbl, args) -> {
            if (!(sender instanceof Player sp)) { sender.sendMessage(colorize(msg("player-only"))); return true; }
            UUID last = lastPm.get(sp.getUniqueId());
            if (last == null) { sp.sendMessage(colorize(msg("no-reply-target"))); return true; }
            Player target = Bukkit.getPlayer(last);
            if (args.length < 1) { sender.sendMessage("/reply <nachricht>"); return true; }
            String msg = String.join(" ", args);
            if (target != null) {
                if (isIgnored(target.getUniqueId(), sp.getUniqueId())) { sp.sendMessage(colorize(msg("target-ignores-you"))); return true; }
                deliverPmLocal(sp.getName(), sp.getUniqueId(), target.getName(), target.getUniqueId(), msg);
            } else {
                // We don't know name if offline by UUID, skip cross-server reply unless online
                sp.sendMessage("&cZiel offline.");
            }
            return true;
        });

        getCommand("color").setExecutor((sender, cmd, lbl, args) -> {
            if (!(sender instanceof Player sp)) { sender.sendMessage(colorize(msg("player-only"))); return true; }
            ItemStack book = createColorBook();
            sp.openBook(book);
            return true;
        });

        getCommand("ignore").setExecutor((sender, cmd, lbl, args) -> {
            if (!(sender instanceof Player sp)) { sender.sendMessage(colorize(msg("player-only"))); return true; }
            if (args.length != 1) { sp.sendMessage("/ignore <spieler>"); return true; }
            Player t = Bukkit.getPlayerExact(args[0]);
            if (t == null) { sp.sendMessage(colorize(msg("player-not-found"))); return true; }
            toggleIgnore(sp.getUniqueId(), t.getUniqueId());
            sp.sendMessage(colorize("&7Ignorieren: " + (isIgnored(sp.getUniqueId(), t.getUniqueId()) ? "&aAN" : "&cAUS")));
            return true;
        });

        getCommand("chatclear").setExecutor((sender, cmd, lbl, args) -> {
            if (!sender.hasPermission("codechat.chatclear")) { sender.sendMessage(colorize(msg("no-permission"))); return true; }
            clearLocalChat(sender.getName());
            Payloads.ChatClear cc = new Payloads.ChatClear(sender.getName());
            // Always send to proxy; proxy decides based on its config whether to fanout
            sendBridge(Bridge.MessageType.CHATCLEAR, Jsons.toJson(cc));
            return true;
        });


        getCommand("announce").setExecutor((sender, cmd, lbl, args) -> {
            if (!sender.hasPermission("codechat.announce")) { sender.sendMessage(colorize(msg("no-permission"))); return true; }
            String msg = String.join(" ", args);
            String rendered = renderBroadcastLike("announce", sender instanceof Player pl ? pl : null, msg);
            Bukkit.broadcastMessage(rendered);
            // Always send to proxy; proxy decides if it will fanout
            sendBridge(Bridge.MessageType.BROADCAST, Jsons.toJson(new Payloads.Broadcast(rendered)));
            return true;
        });

        // /codechat reload
        getCommand("codechat").setExecutor((sender, cmd, lbl, args) -> {
            if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
                if (!sender.hasPermission("codechat.reload")) { sender.sendMessage(colorize(msg("no-permission"))); return true; }
                reloadConfig();
                saveResource("messages.yml", false); // keep existing if present
                this.messages = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new java.io.File(getDataFolder(), "messages.yml"));
                sender.sendMessage(colorize("&aCodeChat neu geladen."));
                return true;
            }
            sender.sendMessage("/codechat reload");
            return true;
        });

        // TPA system
        getCommand("tpa").setExecutor((sender, cmd, lbl, args) -> {
            if (!(sender instanceof Player sp)) { sender.sendMessage(colorize(msg("player-only"))); return true; }
            if (!sender.hasPermission("codechat.tpa")) { sender.sendMessage(colorize(msg("no-permission"))); return true; }
            if (args.length != 1) { sender.sendMessage("/tpa <spieler>"); return true; }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null) { sp.sendMessage(colorize(msg("tpa.not_found"))); return true; }
            if (target.getUniqueId().equals(sp.getUniqueId())) { sp.sendMessage(colorize(msg("tpa.self"))); return true; }
            if (pendingOutgoing.containsKey(sp.getUniqueId())) { sp.sendMessage(colorize(msg("tpa.already_pending").replace("{target}", target.getName()))); return true; }
            createTpa(sp, target, false);
            return true;
        });

        getCommand("tpahere").setExecutor((sender, cmd, lbl, args) -> {
            if (!(sender instanceof Player sp)) { sender.sendMessage(colorize(msg("player-only"))); return true; }
            if (!sender.hasPermission("codechat.tpahere")) { sender.sendMessage(colorize(msg("no-permission"))); return true; }
            if (args.length != 1) { sender.sendMessage("/tpahere <spieler>"); return true; }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null) { sp.sendMessage(colorize(msg("tpa.not_found"))); return true; }
            if (target.getUniqueId().equals(sp.getUniqueId())) { sp.sendMessage(colorize(msg("tpa.self"))); return true; }
            if (pendingOutgoing.containsKey(sp.getUniqueId())) { sp.sendMessage(colorize(msg("tpa.already_pending").replace("{target}", target.getName()))); return true; }
            createTpa(sp, target, true);
            return true;
        });

        getCommand("tpaccept").setExecutor((sender, cmd, lbl, args) -> {
            if (!(sender instanceof Player sp)) { sender.sendMessage(colorize(msg("player-only"))); return true; }
            if (!sender.hasPermission("codechat.tpaccept")) { sender.sendMessage(colorize(msg("no-permission"))); return true; }
            TpaRequest req = pendingIncoming.remove(sp.getUniqueId());
            if (req == null || System.currentTimeMillis() > req.expireAt) { sender.sendMessage(colorize(msg("tpa.no_request"))); return true; }
            pendingOutgoing.remove(req.from);
            Player from = Bukkit.getPlayer(req.from);
            Player to = Bukkit.getPlayer(req.to);
            if (from == null || to == null) { sender.sendMessage(colorize(msg("tpa.expired"))); return true; }
            // Perform teleport
            if (req.here) {
                // bring target to requester
                to.teleport(from.getLocation());
            } else {
                // requester to target
                from.teleport(to.getLocation());
            }
            from.sendMessage(colorize(msg("tpa.accepted_other").replace("{target}", to.getName())));
            to.sendMessage(colorize(msg("tpa.accepted")));
            return true;
        });

        getCommand("tpdeny").setExecutor((sender, cmd, lbl, args) -> {
            if (!(sender instanceof Player sp)) { sender.sendMessage(colorize(msg("player-only"))); return true; }
            if (!sender.hasPermission("codechat.tpdeny")) { sender.sendMessage(colorize(msg("no-permission"))); return true; }
            TpaRequest req = pendingIncoming.remove(sp.getUniqueId());
            if (req == null) { sender.sendMessage(colorize(msg("tpa.no_request"))); return true; }
            pendingOutgoing.remove(req.from);
            Player from = Bukkit.getPlayer(req.from);
            Player to = Bukkit.getPlayer(req.to);
            if (from != null) from.sendMessage(colorize(msg("tpa.denied_other").replace("{target}", to != null ? to.getName() : "?")));
            if (to != null) to.sendMessage(colorize(msg("tpa.denied")));
            return true;
        });

        getCommand("tpcancel").setExecutor((sender, cmd, lbl, args) -> {
            if (!(sender instanceof Player sp)) { sender.sendMessage(colorize(msg("player-only"))); return true; }
            if (!sender.hasPermission("codechat.tpcancel")) { sender.sendMessage(colorize(msg("no-permission"))); return true; }
            TpaRequest req = pendingOutgoing.remove(sp.getUniqueId());
            if (req == null) { sender.sendMessage(colorize(msg("tpa.no_request"))); return true; }
            pendingIncoming.remove(req.to);
            sp.sendMessage(colorize(msg("tpa.cancelled")));
            Player target = Bukkit.getPlayer(req.to);
            if (target != null) target.sendMessage(colorize(msg("tpa.cancelled")));
            return true;
        });
    }

    private void hookVault() {
        if (getServer().getPluginManager().getPlugin("Vault") == null) return;
        RegisteredServiceProvider<Chat> rsp = getServer().getServicesManager().getRegistration(Chat.class);
        if (rsp != null) vaultChat = rsp.getProvider();
    }

    private void onBridge(byte[] bytes) {
        String payload = new String(bytes, StandardCharsets.UTF_8);
        int idx = payload.indexOf('\n');
        if (idx <= 0) return;
        String type = payload.substring(0, idx);
        String json = payload.substring(idx + 1);
        Bridge.MessageType mt = Bridge.MessageType.valueOf(type);
        switch (mt) {
            case PM_DELIVER -> {
                Payloads.PrivateMessageDeliver d = Jsons.fromJson(json, Payloads.PrivateMessageDeliver.class);
                Player target = Bukkit.getPlayerExact(d.to());
                if (target != null) target.sendMessage(d.rendered());
            }
            case PM_NOT_FOUND -> {
                Payloads.PrivateMessageNotFound nf = Jsons.fromJson(json, Payloads.PrivateMessageNotFound.class);
                Player sender = Bukkit.getPlayerExact(nf.from());
                if (sender != null) sender.sendMessage(colorize(msg("player-not-found")));
            }
            case PM_ECHO -> {
                Payloads.PrivateMessageEcho echo = Jsons.fromJson(json, Payloads.PrivateMessageEcho.class);
                Player sender = Bukkit.getPlayerExact(echo.from());
                if (sender != null) sender.sendMessage(echo.rendered());
            }
            case BROADCAST -> {
                Payloads.Broadcast b = Jsons.fromJson(json, Payloads.Broadcast.class);
                Bukkit.broadcastMessage(b.rendered());
            }
            case CHATCLEAR -> {
                Payloads.ChatClear cc = Jsons.fromJson(json, Payloads.ChatClear.class);
                clearLocalChat(cc.who());
            }
            // removed WERBUNG support
            default -> {}
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent e) {
        Player p = e.getPlayer();
        // Filter recipients by ignore
        e.getRecipients().removeIf(rec -> isIgnored(rec.getUniqueId(), p.getUniqueId()));
        String rendered = renderChat(p, e.getMessage());
        e.setCancelled(true);
        runSync(() -> Bukkit.broadcastMessage(rendered));
    }

    private String renderChat(Player p, String message) {
        FileConfiguration cfg = getConfig();
        String group = getPrimaryGroup(p);
        String type = cfg.getString("formats.groups." + group + ".type", cfg.getString("formats.global.type", "line"));
    // Prefix expected via PlaceholderAPI wrapper: %imgfix_{luckperms_prefix}% (handles LP/Vault) -> keep as MiniMessage
    String prefixRaw = applyPlaceholders(p, "%imgfix_{luckperms_prefix}%");
        String prefix = containsLegacyCodes(prefixRaw) ? toMiniFromLegacy(prefixRaw) : prefixRaw;
        String suffix = getSuffix(p); // already MiniMessage from translateLegacyToMini
        String name = p.getName();
    String msg = applyPlaceholders(p, message);
    boolean hadLegacy = containsLegacyCodes(msg);
    String msgMini = hadLegacy ? toMiniFromLegacy(msg) : msg; // support legacy & codes; keep MiniMessage tags intact

        Map<String, String> map = new HashMap<>();
        map.put("prefix", prefix);
        map.put("suffix", suffix);
        map.put("name", name);
    map.put("message", filterMiniMessage(p, msgMini, hadLegacy));

        if ("parts".equalsIgnoreCase(type)) {
            List<String> parts = cfg.getStringList("formats.groups." + group + ".parts");
            if (parts.isEmpty()) parts = cfg.getStringList("formats.global.parts");
            StringBuilder sb = new StringBuilder();
            for (String part : parts) sb.append(replaceTokens(part, map));
            String combined = sb.toString();
            combined = applyPlaceholders(p, combined);
            return legacy(combined);
        } else {
            String line = cfg.getString("formats.groups." + group + ".line", cfg.getString("formats.global.line"));
            String out = replaceTokens(line, map);
            out = applyPlaceholders(p, out);
            return legacy(out);
        }
    }

    private String replaceTokens(String in, Map<String, String> map) {
        String out = in;
        for (Map.Entry<String, String> e : map.entrySet()) {
            out = out.replace("<" + e.getKey() + ">", e.getValue());
        }
        // If any raw %...% remain and PAPI is not installed, strip them to avoid literal leftovers in chat
        if (!Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            out = out.replaceAll("%[A-Za-z0-9_:{}.-]+%", "");
        }
        return out;
    }

    private String filterMiniMessage(Player p, String raw, boolean hadLegacy) {
        String txt = raw;
        boolean allowColors = p.hasPermission("codechat.mm.color.*") || (hadLegacy && p.hasPermission("codechat.color.legacy.*"));
        boolean allowDecor = p.hasPermission("codechat.mm.decorations.*");
        boolean allowTags = p.hasPermission("codechat.mm.tags.*");

        // Remove advanced tags if not allowed
        if (!allowTags) {
            txt = txt.replaceAll("</?(hover|click|gradient|rainbow)(:[^>]*)?>", "");
        }
        // Remove hex color tags if no hex permission
        if (!p.hasPermission("codechat.color.hex")) {
            txt = txt.replaceAll("</?#([0-9a-fA-F]{6})>", "");
            txt = txt.replaceAll("</?color(:#[0-9a-fA-F]{6})>", "");
        }
        // Remove basic color tags if colors not allowed
        if (!allowColors) {
            String colorNames = "black|dark_blue|dark_green|dark_aqua|dark_red|dark_purple|gold|gray|dark_gray|blue|green|aqua|red|light_purple|yellow|white|reset";
            txt = txt.replaceAll("</?(" + colorNames + ")>", "");
            txt = txt.replaceAll("</?color(:[a-z_]+)>", "");
        }
        // Remove decoration tags if not allowed
        if (!allowDecor) {
            String deco = "bold|italic|underlined|strikethrough|obfuscated";
            txt = txt.replaceAll("</?(" + deco + ")>", "");
        }
        return txt;
    }

    private String legacy(String mmOrLegacyText) {
        // Support mixed content: convert &-codes to MiniMessage tags without touching existing <tags>, then parse
        String text = ampersandToMini(mmOrLegacyText);
        return legacy.serialize(mm.deserialize(text));
    }

    private String applyPlaceholders(Player p, String text) {
        String out = text;
        // Support custom %imgfix_{...}% wrapper by resolving the inner placeholder first
        Matcher m = IMG_WRAPPER.matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String inner = m.group(1);
            String replacement = resolveInnerPlaceholder(p, inner);
            if (replacement == null) replacement = "";
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        out = sb.toString();

        // Then pass remaining placeholders through PAPI normally
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                out = me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(p, out);
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private String resolveInnerPlaceholder(Player p, String inner) {
        // Try PAPI if available: treat inner as a normal %placeholder%
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                String res = me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(p, "%" + inner + "%");
                // If unresolved (returns the same token), fall back to Vault for known keys
                if (res != null && !res.equals("%" + inner + "%")) return res;
            } catch (Throwable ignored) {}
        }
        // Fallback for common prefixes/suffixes via Vault
        if ("luckperms_prefix".equalsIgnoreCase(inner) || "prefix".equalsIgnoreCase(inner)) {
            return getRawVaultPrefix(p);
        }
        if ("luckperms_suffix".equalsIgnoreCase(inner) || "suffix".equalsIgnoreCase(inner)) {
            return getRawVaultSuffix(p);
        }
        return null;
    }

    private String getRawVaultPrefix(Player p) {
        if (vaultChat != null) {
            try {
                String pre = vaultChat.getPlayerPrefix(p);
                if (pre == null || pre.isEmpty()) pre = vaultChat.getGroupPrefix(p.getWorld(), getPrimaryGroup(p));
                return pre != null ? pre : "";
            } catch (Throwable ignored) {}
        }
        return "";
    }

    private String getRawVaultSuffix(Player p) {
        if (vaultChat != null) {
            try {
                String suf = vaultChat.getPlayerSuffix(p);
                if (suf == null || suf.isEmpty()) suf = vaultChat.getGroupSuffix(p.getWorld(), getPrimaryGroup(p));
                return suf != null ? suf : "";
            } catch (Throwable ignored) {}
        }
        return "";
    }

    private String getPrefix(Player p) {
        if (vaultChat != null) {
            String pre = vaultChat.getPlayerPrefix(p);
            if (pre == null || pre.isEmpty()) pre = vaultChat.getGroupPrefix(p.getWorld(), getPrimaryGroup(p));
            if (pre != null) return translateLegacyToMini(pre);
        }
        return "";
    }

    private String getSuffix(Player p) {
        if (vaultChat != null) {
            String suf = vaultChat.getPlayerSuffix(p);
            if (suf == null || suf.isEmpty()) suf = vaultChat.getGroupSuffix(p.getWorld(), getPrimaryGroup(p));
            if (suf != null) return translateLegacyToMini(suf);
        }
        return "";
    }

    private String translateLegacyToMini(String s) {
        return mm.serialize(legacy.deserialize(s.replace('&', '§')));
    }

    private String getPrimaryGroup(Player p) {
        // Use Vault if present (optional), else default
        try {
            if (vaultChat != null) {
                // Try common Vault Chat signatures via reflection to avoid compile issues across versions
                try {
                    java.lang.reflect.Method m = vaultChat.getClass().getMethod("getPrimaryGroup", org.bukkit.World.class, String.class);
                    Object res = m.invoke(vaultChat, p.getWorld(), p.getName());
                    if (res instanceof String s && !s.isEmpty()) return s;
                } catch (NoSuchMethodException ignore) {
                    try {
                        java.lang.reflect.Method m2 = vaultChat.getClass().getMethod("getPrimaryGroup", String.class, org.bukkit.OfflinePlayer.class);
                        Object res2 = m2.invoke(vaultChat, p.getWorld().getName(), p);
                        if (res2 instanceof String s2 && !s2.isEmpty()) return s2;
                    } catch (NoSuchMethodException ignored2) { /* continue */ }
                }
            }
        } catch (Throwable ignored) {}
        return "default";
    }

    private void deliverPmLocal(String fromName, UUID from, String toName, UUID to, String content) {
        Player sp = Bukkit.getPlayer(from);
        Player tp = Bukkit.getPlayer(to);
        if (sp == null || tp == null) return;
        showPmSender(sp, toName, content);
        showPmReceiver(tp, fromName, content);
        lastPm.put(sp.getUniqueId(), tp.getUniqueId());
        lastPm.put(tp.getUniqueId(), sp.getUniqueId());
    }

    private void showPmSender(Player sender, String targetName, String content) {
    String fmt = this.messages.getString("pm.sender", "&8[&aDu &7-> &a" + targetName + "&8] &r<message>");
        String msgMini = containsLegacyCodes(content) ? toMiniFromLegacy(content) : content;
        fmt = fmt.replace("{target}", targetName).replace("<message>", msgMini);
        sender.sendMessage(legacy(fmt));
    }

    private void showPmReceiver(Player receiver, String fromName, String content) {
    String fmt = this.messages.getString("pm.receiver", "&8[&a" + fromName + " &7-> &aDu&8] &r<message>");
        String msgMini = containsLegacyCodes(content) ? toMiniFromLegacy(content) : content;
        fmt = fmt.replace("{source}", fromName).replace("<message>", msgMini);
        receiver.sendMessage(legacy(fmt));
    }

    private void clearLocalChat(String who) {
        for (Player pl : Bukkit.getOnlinePlayers()) {
            for (int i = 0; i < 100; i++) pl.sendMessage(" ");
            pl.sendMessage(colorize(msg("chat-cleared").replace("{who}", who)));
        }
    }

    private boolean isIgnored(UUID receiver, UUID from) {
        return ignores.getOrDefault(receiver, Collections.emptySet()).contains(from);
    }

    private void toggleIgnore(UUID who, UUID target) {
        ignores.computeIfAbsent(who, k -> ConcurrentHashMap.newKeySet());
        if (!ignores.get(who).add(target)) ignores.get(who).remove(target);
    }

    private void sendBridge(Bridge.MessageType type, String json) {
        Player carrier = Bukkit.getOnlinePlayers().stream().findFirst().orElse(null);
        if (carrier == null) return;
        try (ByteArrayOutputStream bos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(bos)) {
            String payload = type.name() + "\n" + json;
            dos.write(payload.getBytes(StandardCharsets.UTF_8));
            carrier.sendPluginMessage(this, Bridge.CHANNEL, bos.toByteArray());
        } catch (IOException ignored) {}
    }

    private ItemStack createColorBook() {
        ItemStack book = new ItemStack(Material.WRITTEN_BOOK);
        BookMeta meta = (BookMeta) book.getItemMeta();
        meta.setTitle("Farben");
        meta.setAuthor("CodeChat");
        StringBuilder page = new StringBuilder();
        // Header
        page.append("&lFarben &7(&0- &f)&r\n");

        // Color samples on two lines with code indicators
        String block = "\u25A0"; // ■
        String[] line1 = {"0","1","2","3","4","5","6","7"};
        String[] line2 = {"8","9","a","b","c","d","e","f"};
        for (String c : line1) {
            page.append("&" + c + block + "&r" + c + " ");
        }
        page.append("\n");
        for (String c : line2) {
            page.append("&" + c + block + "&r" + c + " ");
        }
        page.append("\n\n");

        // Styles in one compact line
        page.append("&lBold&r  &nUnderlined&r  &oItalic&r  &mStrike&r  &kObfuscated&r  &rReset\n");
        addBookPage(meta, page.toString());
        meta.setGeneration(BookMeta.Generation.TATTERED);
        book.setItemMeta(meta);
        return book;
    }

    private void addBookPage(BookMeta meta, String legacyOrMini) {
        // Build an Adventure Component from the given text (supports &-colors and MiniMessage)
        net.kyori.adventure.text.Component component;
        try {
            if (containsLegacyCodes(legacyOrMini)) {
                component = net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacyAmpersand().deserialize(legacyOrMini);
            } else {
                component = mm.deserialize(legacyOrMini);
            }

            // Prefer Paper's Adventure API: BookMeta#addPages(Component...)
            try {
                Class<?> compCls = Class.forName("net.kyori.adventure.text.Component");
                java.lang.reflect.Method addPages = meta.getClass().getMethod("addPages", java.lang.reflect.Array.newInstance(compCls, 0).getClass());
                Object arr = java.lang.reflect.Array.newInstance(compCls, 1);
                java.lang.reflect.Array.set(arr, 0, component);
                addPages.invoke(meta, arr);
                return;
            } catch (Throwable ignored) {
                // Fall through to Spigot/Bungee API
            }

            // Fallback: convert to Spigot BaseComponents (Bungee) and add as component pages
            try {
                String legacySectionText = net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection().serialize(component);
                net.md_5.bungee.api.chat.BaseComponent[] comps = net.md_5.bungee.api.chat.TextComponent.fromLegacyText(legacySectionText);
                meta.spigot().addPage(comps);
                return;
            } catch (Throwable ignored) {
                // Final fallback below
            }
        } catch (Throwable ignored) {
            // If component building fails, degrade gracefully
        }

        // Last resort: add plain text (no colors). Replace & with § so some clients may still interpret
        String plain = legacyOrMini.replace('&', '§');
        meta.addPage(plain);
    }

    private void runSync(Runnable r) {
        try {
            // Reflectively call Bukkit.getGlobalRegionScheduler().execute(plugin, runnable) if present (Folia/Paper)
            Class<?> bukkitCls = Class.forName("org.bukkit.Bukkit");
            java.lang.reflect.Method getGrs = bukkitCls.getMethod("getGlobalRegionScheduler");
            Object grs = getGrs.invoke(null);
            java.lang.reflect.Method exec = grs.getClass().getMethod("execute", org.bukkit.plugin.Plugin.class, Runnable.class);
            exec.invoke(grs, this, r);
        } catch (Throwable t) {
            // Fallback to Bukkit scheduler (Spigot/Paper without Folia)
            Bukkit.getScheduler().runTask(this, r);
        }
    }

    private String toMiniFromLegacy(String s) {
        // Convert legacy & codes to MiniMessage tags without altering existing MiniMessage segments
        return ampersandToMini(s);
    }

    private String ampersandToMini(String s) {
        if (s == null || s.indexOf('&') < 0) return s;
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&' && i + 1 < s.length()) {
                char code = Character.toLowerCase(s.charAt(i + 1));
                String tag = switch (code) {
                    case '0' -> "<black>";
                    case '1' -> "<dark_blue>";
                    case '2' -> "<dark_green>";
                    case '3' -> "<dark_aqua>";
                    case '4' -> "<dark_red>";
                    case '5' -> "<dark_purple>";
                    case '6' -> "<gold>";
                    case '7' -> "<gray>";
                    case '8' -> "<dark_gray>";
                    case '9' -> "<blue>";
                    case 'a' -> "<green>";
                    case 'b' -> "<aqua>";
                    case 'c' -> "<red>";
                    case 'd' -> "<light_purple>";
                    case 'e' -> "<yellow>";
                    case 'f' -> "<white>";
                    case 'k' -> "<obfuscated>";
                    case 'l' -> "<bold>";
                    case 'm' -> "<strikethrough>";
                    case 'n' -> "<underlined>";
                    case 'o' -> "<italic>";
                    case 'r' -> "<reset>";
                    default -> null;
                };
                if (tag != null) {
                    out.append(tag);
                    i++; // skip code char
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    private void createTpa(Player from, Player to, boolean here) {
        int timeout = this.messages.getInt("tpa.timeout_seconds", 60);
        long exp = System.currentTimeMillis() + timeout * 1000L;
        TpaRequest req = new TpaRequest();
        req.from = from.getUniqueId();
        req.to = to.getUniqueId();
        req.here = here;
        req.expireAt = exp;
        pendingOutgoing.put(from.getUniqueId(), req);
        pendingIncoming.put(to.getUniqueId(), req);

        // Button labels/hover from messages.yml (MiniMessage, already sanitized by our pipeline later)
        String btnAccept = this.messages.getString("tpa.buttons.accept_label", "<green>Annehmen</green>");
        String hvAccept = this.messages.getString("tpa.buttons.accept_hover", "Akzeptieren");
        String btnDeny = this.messages.getString("tpa.buttons.deny_label", "<red>Ablehnen</red>");
        String hvDeny = this.messages.getString("tpa.buttons.deny_hover", "Ablehnen");
        String btnCancel = this.messages.getString("tpa.buttons.cancel_label", "<red>Abbrechen</red>");
        String hvCancel = this.messages.getString("tpa.buttons.cancel_hover", "Abbrechen");

        // Sender message with clickable cancel
        String sentBase = msg("tpa.sent").replace("{target}", to.getName());
        String sentMini = ampersandToMini(sentBase)
            + " <gray>[<click:run_command:'/tpcancel'><hover:show_text:'" + hvCancel + "'>" + btnCancel + "</hover></click>]";
        sendMini(from, sentMini);

        // Receiver message with clickable accept/deny
        String rcvKey = here ? "tpa.received_here" : "tpa.received";
        String recvBase = msg(rcvKey).replace("{source}", from.getName());
        String recvMini = ampersandToMini(recvBase)
            + " <gray>[<click:run_command:'/tpaccept'><hover:show_text:'" + hvAccept + "'>" + btnAccept + "</hover></click>]"
            + " <gray>[<click:run_command:'/tpdeny'><hover:show_text:'" + hvDeny + "'>" + btnDeny + "</hover></click>]";
        sendMini(to, recvMini);
        // schedule expiry cleanup
        Bukkit.getScheduler().runTaskLater(this, () -> {
            TpaRequest cur = pendingIncoming.get(to.getUniqueId());
            if (cur == req && System.currentTimeMillis() >= req.expireAt) {
                pendingIncoming.remove(to.getUniqueId());
                pendingOutgoing.remove(from.getUniqueId());
                from.sendMessage(colorize(msg("tpa.expired_other").replace("{target}", to.getName())));
                to.sendMessage(colorize(msg("tpa.expired")));
            }
        }, timeout * 20L);
    }

    private void sendMini(Player p, String mini) {
        try {
            String out = legacy.serialize(mm.deserialize(mini));
            p.sendMessage(out);
        } catch (Exception ex) {
            // Fallback to string if parsing fails
            p.sendMessage(colorize(mini));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        TpaRequest out = pendingOutgoing.remove(id);
        if (out != null) pendingIncoming.remove(out.to);
        TpaRequest in = pendingIncoming.remove(id);
        if (in != null) pendingOutgoing.remove(in.from);
    }

    private String colorize(String legacyOrMini) {
        // Accept MiniMessage and legacy: prefer legacy ampersand parsing if codes are present, else use MiniMessage
        if (containsLegacyCodes(legacyOrMini)) {
            net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer amp = net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacyAmpersand();
            return legacy.serialize(amp.deserialize(legacyOrMini));
        }
        return legacy.serialize(mm.deserialize(legacyOrMini));
    }

    private boolean containsLegacyCodes(String s) {
        return s != null && s.matches(".*&[0-9a-fk-orA-FK-OR].*");
    }

    private String msg(String path) {
        return messages.getString(path, "");
    }

    private String renderConfiguredFormat(String key, Player player, String message) {
        String fmt = msg(key);
        String raw = applyPlaceholders(player, message);
        String msgMini = containsLegacyCodes(raw) ? toMiniFromLegacy(raw) : raw;
        fmt = fmt.replace("<message>", msgMini);
        if (player != null) fmt = applyPlaceholders(player, fmt);
        return legacy(fmt);
    }

    // Support "announce" with optional parts arrays in messages.yml
    // Example:
    // announce:
    //   type: parts
    //   parts:
    //     - "<gradient:#00c6ff:#0072ff>[ANNOUNCE]</gradient> "
    //     - "<message>"
    //   line: "&6[ANNOUNCE]&r <message>"  # used when type != parts
    private String renderBroadcastLike(String section, Player player, String message) {
        // Prefer section.type/parts; else fallback to <section>-format single line
        org.bukkit.configuration.ConfigurationSection sec = this.messages.getConfigurationSection(section);
        String built;
        String rawMsg = applyPlaceholders(player, message);
        String msgMini = containsLegacyCodes(rawMsg) ? toMiniFromLegacy(rawMsg) : rawMsg;
        if (sec != null && "parts".equalsIgnoreCase(sec.getString("type"))) {
            java.util.List<String> parts = sec.getStringList("parts");
            StringBuilder sb = new StringBuilder();
            for (String part : parts) sb.append(part);
            built = sb.toString().replace("<message>", msgMini);
        } else {
            // fallback to legacy single key: <section>-format
            String key = section + "-format";
            String fmt = msg(key);
            built = fmt.replace("<message>", msgMini);
        }
        if (player != null) built = applyPlaceholders(player, built);
        return legacy(built);
    }
}
