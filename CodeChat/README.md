# CodeChat

A Paper/Folia chat plugin with flexible formats, MiniMessage + legacy support, PlaceholderAPI + Vault, ignore system, /color book, cross-server /msg via Waterfall proxy plugin, and extras: /chatclear, /announce.

## Modules
- `common`: Shared messaging DTOs and helpers
- `chat-paper`: Server plugin for Paper/Folia
- `proxy-waterfall`: Proxy plugin for Waterfall

## Requirements
- Java 17
- Paper or Folia (server)
- Waterfall (proxy) for cross-server features
- Vault + a permissions plugin (LuckPerms recommended)
- PlaceholderAPI (optional but supported)

## Build
Use Maven:

```powershell
mvn -q -DskipTests package
```

Artifacts:
- `chat-paper/target/codechat-paper-0.1.0.jar`
- `proxy-waterfall/target/codechat-proxy-waterfall-0.1.0.jar`

## Install
- Put CodeChat JAR into your Paper/Folia `plugins/` folder.
- Put CodeChatProxy JAR into your Waterfall `plugins/` folder.
- Restart proxy first, then servers.

## Permissions (short)
- `codechat.*` (all)
- `codechat.color.legacy.*` – allow legacy `&` codes
- `codechat.color.hex` – allow HEX
- `codechat.mm.color.*` – allow MiniMessage colors
- `codechat.mm.decorations.*` – allow MiniMessage decorations
- `codechat.mm.tags.*` – allow advanced tags (hover, click, gradient, rainbow)
- `codechat.chatclear` – use /chatclear
- `codechat.announce` – use /announce

## Config
See `chat-paper/src/main/resources/config.yml` for format options (global vs per-group, line vs parts) and PM formats.