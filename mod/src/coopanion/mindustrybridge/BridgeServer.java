package coopanion.mindustrybridge;

import arc.Core;
import arc.Events;
import arc.func.Boolp;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.serialization.JsonReader;
import arc.util.serialization.JsonValue;
import arc.util.serialization.JsonWriter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import mindustry.Vars;
import mindustry.ai.ControlPathfinder;
import mindustry.content.TechTree;
import mindustry.content.TechTree.TechNode;
import mindustry.core.GameState;
import mindustry.entities.bullet.BulletType;
import mindustry.entities.units.BuildPlan;
import mindustry.game.EventType.ResearchEvent;
import mindustry.game.Gamemode;
import mindustry.game.Rules;
import mindustry.game.Team;
import mindustry.game.Teams.TeamData;
import mindustry.gen.Building;
import mindustry.gen.Call;
import mindustry.gen.Groups;
import mindustry.gen.Player;
import mindustry.gen.Unit;
import mindustry.maps.Map;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.type.Liquid;
import mindustry.type.LiquidStack;
import mindustry.type.Planet;
import mindustry.type.UnitType;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock;
import mindustry.world.blocks.ConstructBlock.ConstructBuild;
import mindustry.world.blocks.defense.MendProjector;
import mindustry.world.blocks.defense.turrets.ItemTurret;
import mindustry.world.blocks.defense.turrets.ItemTurret.ItemEntry;
import mindustry.world.blocks.defense.turrets.ItemTurret.ItemTurretBuild;
import mindustry.world.blocks.defense.turrets.LiquidTurret;
import mindustry.world.blocks.defense.turrets.Turret;
import mindustry.world.blocks.defense.turrets.Turret.TurretBuild;
import mindustry.world.blocks.distribution.OverflowGate;
import mindustry.world.blocks.power.ConsumeGenerator;
import mindustry.world.blocks.power.PowerGenerator;
import mindustry.world.blocks.power.PowerGraph;
import mindustry.world.blocks.production.Drill;
import mindustry.world.blocks.production.GenericCrafter;
import mindustry.world.blocks.sandbox.PowerSource;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.consumers.Consume;
import mindustry.world.consumers.ConsumeItemExplode;
import mindustry.world.consumers.ConsumeItemFilter;
import mindustry.world.consumers.ConsumeItemFlammable;
import mindustry.world.consumers.ConsumeItems;
import mindustry.world.consumers.ConsumeLiquid;
import mindustry.world.consumers.ConsumeLiquids;
import mindustry.world.consumers.ConsumePower;
import mindustry.world.meta.BlockStatus;
import mindustry.world.modules.ItemModule;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Localhost JSON bridge for Mindustry.
 *
 * The HTTP server runs on its own daemon threads. Every read or write of mindustry.Vars is
 * posted to the game thread with Core.app.post and awaited by the request thread, so the
 * game's state is never mutated from an HTTP thread. The only exception is the event ring,
 * which is synchronized.
 */
public class BridgeServer{
    public static final String SERVICE = "mindustry-bridge";
    public static final String VERSION = "0.1.3";

    private static final int DEFAULT_PORT = 8095;
    /** Try 8095-8104; older Mindustry instances can otherwise hold all five legacy ports. */
    private static final int PORT_TRIES = 10;
    private static final long STATE_TIMEOUT_MS = 5000L;
    private static final long ACTION_TIMEOUT_MS = 8000L;
    private static final long MAP_TIMEOUT_MS = 20000L;
    private static final int MAX_BODY = 1024 * 1024;
    private static final int MAX_EVENTS = 400;
    private static final int MAX_LIST = 64;
    private static final int MAX_CORES = 16;
    private static final float NEARBY_RADIUS = 900f;
    private static final float ARRIVE_DISTANCE = 12f;

    private final Object eventLock = new Object();
    private final ArrayDeque<BridgeEvent> events = new ArrayDeque<>();
    private long eventSeq = 0L;

    private HttpServer http;
    private ExecutorService executor;
    private int port;
    private Path endpointFile;
    private volatile boolean running = false;

    // ---- main-thread control state -------------------------------------------------------
    private volatile boolean botControl = false;
    private final Boolp inputLock = () -> botControl;
    private Vec2 moveTarget;
    private int shootTargetId = -1;
    private boolean shootAtPoint = false;
    private float shootX, shootY;
    private boolean shooting = false;
    private boolean aimActive = false;
    private Tile mineTarget;
    /** Build plans removed from unit.plans by pause_build; re-added by resume_build. */
    private final java.util.Map<String, BuildPlan> pausedBuilds = new LinkedHashMap<>();
    private boolean coreLowNotified = false;
    private boolean playerDeadNotified = false;
    private boolean playerWasAlive = false;

    private static final class BridgeEvent{
        final long seq;
        final String type;
        final String ts;
        final String dataJson;

        BridgeEvent(long seq, String type, String ts, String dataJson){
            this.seq = seq;
            this.type = type;
            this.ts = ts;
            this.dataJson = dataJson;
        }
    }

    // ---- lifecycle -----------------------------------------------------------------------

    public void start() throws IOException{
        int base = configuredPort();
        IOException last = null;
        for(int i = 0; i < PORT_TRIES; i++){
            int candidate = base + i;
            try{
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", candidate), 0);
                ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
                    Thread thread = new Thread(r, "mindustry-bridge-http");
                    thread.setDaemon(true);
                    return thread;
                });
                server.setExecutor(pool);
                register(server);
                server.start();
                this.http = server;
                this.executor = pool;
                this.port = candidate;
                this.running = true;
                writeEndpoint();
                Log.info("[mindustry-bridge] listening on 127.0.0.1:@", candidate);
                return;
            }catch(IOException e){
                last = e;
                try{
                    if(http != null) http.stop(0);
                }catch(Throwable ignored){
                }
            }
        }
        throw new IOException("no free port in " + base + "-" + (base + PORT_TRIES - 1)
            + "; close other Mindustry instances or set MINDUSTRY_BRIDGE_PORT", last);
    }

    private void register(HttpServer server){
        server.createContext("/health", exchange -> respond(exchange, () -> onMain(this::healthJson, STATE_TIMEOUT_MS)));
        server.createContext("/state", exchange -> {
            String query = queryOf(exchange);
            respond(exchange, () -> onMain(() -> snapshotJson(query), STATE_TIMEOUT_MS));
        });
        server.createContext("/events", exchange -> respond(exchange, () -> eventsJson(queryOf(exchange))));
        server.createContext("/act", this::handleAct);
        server.createContext("/maps", exchange -> respond(exchange, () -> onMain(this::mapsJson, STATE_TIMEOUT_MS)));
        server.createContext("/tiles", exchange -> {
            String query = queryOf(exchange);
            respond(exchange, () -> onMain(() -> tilesJson(query), STATE_TIMEOUT_MS));
        });
        server.createContext("/block", exchange -> {
            String query = queryOf(exchange);
            respond(exchange, () -> onMain(() -> blockDetailsJson(query), STATE_TIMEOUT_MS));
        });
        server.createContext("/map.png", this::handleMapPng);
    }

    private void handleMapPng(HttpExchange exchange){
        try{
            String query = queryOf(exchange);
            byte[] png = onMain(() -> MapRenderer.render(query), MAP_TIMEOUT_MS);
            exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, png.length);
            try(OutputStream out = exchange.getResponseBody()){
                out.write(png);
            }
        }catch(Throwable t){
            Log.err("[mindustry-bridge] /map.png failed", t);
            try{
                writeJson(exchange, 500, errorJson("map render failed: " + message(t)));
            }catch(Throwable ignored){
            }
        }finally{
            exchange.close();
        }
    }

    public void stop(){
        running = false;
        clearCommandsNoGame();
        if(endpointFile != null){
            try{
                Files.deleteIfExists(endpointFile);
            }catch(Throwable ignored){
            }
        }
        if(http != null){
            try{
                http.stop(0);
            }catch(Throwable ignored){
            }
            http = null;
        }
        if(executor != null){
            executor.shutdownNow();
            executor = null;
        }
    }

    private static int configuredPort(){
        String raw = System.getProperty("mindustry.bridge.port");
        if(raw == null || raw.isEmpty()) raw = System.getenv("MINDUSTRY_BRIDGE_PORT");
        if(raw != null && !raw.isEmpty()){
            try{
                int p = Integer.parseInt(raw.trim());
                if(p > 0 && p < 65536) return p;
            }catch(NumberFormatException ignored){
            }
        }
        return DEFAULT_PORT;
    }

    private static Path endpointDir(){
        String local = System.getenv("LOCALAPPDATA");
        if(local == null || local.isEmpty()){
            local = Path.of(System.getProperty("user.home"), "AppData", "Local").toString();
        }
        return Path.of(local, "MindustryBridge", "endpoints");
    }

    private void writeEndpoint(){
        try{
            Path dir = endpointDir();
            Files.createDirectories(dir);
            endpointFile = dir.resolve("mindustry-" + ProcessHandle.current().pid() + ".json");
            JsonValue meta = obj();
            put(meta, "service", str(SERVICE));
            put(meta, "version", str(VERSION));
            put(meta, "port", num((long)port));
            put(meta, "pid", num(ProcessHandle.current().pid()));
            put(meta, "role", str(role()));
            put(meta, "startedAt", str(Instant.now().toString()));
            Files.writeString(endpointFile, json(meta), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        }catch(Throwable t){
            Log.warn("[mindustry-bridge] could not write endpoint file", t);
        }
    }

    private String role(){
        try{
            if(Vars.net != null && Vars.net.client()) return "client";
            if(Vars.net != null && Vars.net.active()) return "host";
        }catch(Throwable ignored){
        }
        return Vars.headless ? "server" : "singleplayer";
    }

    // ---- HTTP plumbing -------------------------------------------------------------------

    private <T> T onMain(Callable<T> call, long timeoutMs) throws Exception{
        if(Core.app == null) throw new IllegalStateException("Mindustry application is not running");
        CompletableFuture<T> future = new CompletableFuture<>();
        Core.app.post(() -> {
            try{
                future.complete(call.call());
            }catch(Throwable t){
                future.completeExceptionally(t);
            }
        });
        return future.get(timeoutMs, TimeUnit.MILLISECONDS);
    }

    private void respond(HttpExchange exchange, Callable<String> call){
        try{
            String body = call.call();
            writeJson(exchange, 200, body);
        }catch(Throwable t){
            Log.err("[mindustry-bridge] request failed: @", exchange.getRequestURI());
            Log.err(t);
            try{
                writeJson(exchange, 500, errorJson("internal error: " + message(t)));
            }catch(Throwable ignored){
            }
        }finally{
            exchange.close();
        }
    }

    private void handleAct(HttpExchange exchange){
        try{
            String body = readBody(exchange);
            if(body.trim().isEmpty()){
                writeJson(exchange, 400, errorJson("empty body"));
                return;
            }
            JsonValue request;
            try{
                request = new JsonReader().parse(body);
            }catch(Throwable t){
                writeJson(exchange, 400, errorJson("invalid JSON: " + message(t)));
                return;
            }
            String response = onMain(() -> executeAction(request), ACTION_TIMEOUT_MS);
            writeJson(exchange, 200, response);
        }catch(Throwable t){
            Log.err("[mindustry-bridge] /act failed", t);
            try{
                writeJson(exchange, 500, errorJson("internal error: " + message(t)));
            }catch(Throwable ignored){
            }
        }finally{
            exchange.close();
        }
    }

    private static String readBody(HttpExchange exchange) throws IOException{
        try(InputStream in = exchange.getRequestBody()){
            byte[] bytes = in.readAllBytes();
            if(bytes.length > MAX_BODY) throw new IOException("request body too large");
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static void writeJson(HttpExchange exchange, int status, String body) throws IOException{
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try(OutputStream out = exchange.getResponseBody()){
            out.write(bytes);
        }
    }

    private static String errorJson(String message){
        JsonValue out = obj();
        put(out, "ok", bool(false));
        put(out, "error", str(message));
        return json(out);
    }

    private static String queryOf(HttpExchange exchange){
        String query = exchange.getRequestURI().getRawQuery();
        return query == null ? "" : query;
    }

    private static String queryParam(String query, String name){
        if(query == null || query.isEmpty()) return null;
        for(String part : query.split("&")){
            int eq = part.indexOf('=');
            String key = eq < 0 ? part : part.substring(0, eq);
            if(!key.equals(name)) continue;
            String value = eq < 0 ? "" : part.substring(eq + 1);
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        }
        return null;
    }

    private static int queryInt(String query, String name, int fallback){
        String raw = queryParam(query, name);
        if(raw == null) return fallback;
        try{
            return Integer.parseInt(raw.trim());
        }catch(NumberFormatException e){
            return fallback;
        }
    }

    // ---- events --------------------------------------------------------------------------

    public void onWave(){
        if(Vars.state == null || !Vars.state.isGame() || Vars.player == null) return;
        JsonValue data = obj();
        put(data, "wave", num((long)Vars.state.wave));
        put(data, "enemies", num((long)Vars.state.enemies));
        addCoreHealth(data, Vars.player.team());
        pushEvent("wave", data);
    }

    public void onGameOver(Team winner){
        JsonValue data = obj();
        put(data, "winner", str(winner != null ? winner.name : "unknown"));
        put(data, "won", bool(Vars.player != null && winner == Vars.player.team()));
        put(data, "wave", num((long)(Vars.state != null ? Vars.state.wave : 0)));
        pushEvent("game_over", data);
        clearCommandsOnMain();
    }

    public void onStateChange(GameState.State from, GameState.State to){
        // Do not push every background-focus pause/resume: switching windows toggles
        // paused<->playing constantly and would flood the event ring. Menu transitions are
        // useful; the live paused/playing state is already in /state.
        if(from == GameState.State.menu || to == GameState.State.menu){
            JsonValue data = obj();
            put(data, "from", str(from != null ? from.name() : "unknown"));
            put(data, "to", str(to != null ? to.name() : "unknown"));
            pushEvent("state", data);
        }
        if(to == GameState.State.menu){
            clearCommandsOnMain();
            pausedBuilds.clear();
        }
    }

    public void onWorldLoad(){
        clearCommandsOnMain();
        pausedBuilds.clear();
        coreLowNotified = false;
        playerDeadNotified = false;
        playerWasAlive = false;
        // WorldLoadEvent fires before World.loadMap assigns state.map; read the map on the next
        // main-thread turn so the event carries the real map name and size.
        Core.app.post(this::emitWorldLoad);
    }

    private void emitWorldLoad(){
        if(!running) return;
        JsonValue data = obj();
        GameState state = Vars.state;
        if(state != null){
            put(data, "map", str(safeMapName(state)));
            put(data, "mode", str(state.rules != null && state.rules.editor ? "editor" : "game"));
        }
        put(data, "width", num((long)(Vars.world != null ? Vars.world.width() : 0)));
        put(data, "height", num((long)(Vars.world != null ? Vars.world.height() : 0)));
        pushEvent("world_load", data);
    }

    private void pushEvent(String type, JsonValue data){
        String dataJson = json(data == null ? obj() : data);
        String ts = Instant.now().toString();
        synchronized(eventLock){
            BridgeEvent event = new BridgeEvent(++eventSeq, type, ts, dataJson);
            events.addLast(event);
            while(events.size() > MAX_EVENTS) events.removeFirst();
        }
    }

    private long lastSeq(){
        synchronized(eventLock){
            return eventSeq;
        }
    }

    private String eventsJson(String query){
        long since = 0L;
        String raw = queryParam(query, "since");
        if(raw != null){
            try{
                since = Math.max(0L, Long.parseLong(raw.trim()));
            }catch(NumberFormatException ignored){
            }
        }
        JsonValue root = obj();
        JsonValue list = arr();
        long last;
        synchronized(eventLock){
            last = eventSeq;
            for(BridgeEvent event : events){
                if(event.seq <= since) continue;
                JsonValue item = obj();
                put(item, "seq", num(event.seq));
                put(item, "type", str(event.type));
                put(item, "ts", str(event.ts));
                try{
                    put(item, "data", new JsonReader().parse(event.dataJson));
                }catch(Throwable t){
                    put(item, "data", obj());
                }
                list.addChild(item);
            }
        }
        put(root, "last_seq", num(last));
        put(root, "events", list);
        return json(root);
    }

    // ---- state snapshots -----------------------------------------------------------------

    private String healthJson(){
        JsonValue root = obj();
        put(root, "service", str(SERVICE));
        put(root, "version", str(VERSION));
        put(root, "pid", num(ProcessHandle.current().pid()));
        put(root, "port", num((long)port));
        put(root, "role", str(role()));
        GameState state = Vars.state;
        if(state != null){
            put(root, "gameState", str(stateName(state)));
            put(root, "paused", bool(state.isPaused()));
            put(root, "menu", bool(state.isMenu()));
            put(root, "wave", num((long)state.wave));
            put(root, "map", str(safeMapName(state)));
            put(root, "player", bool(Vars.player != null));
            put(root, "playerDead", bool(Vars.player != null && Vars.player.dead()));
        }
        put(root, "last_seq", num(lastSeq()));
        return json(root);
    }

    private String snapshotJson(String query){
        String detailed = queryParam(query, "detailed");
        boolean includeDetails = detailed != null && (detailed.equals("1") || detailed.equalsIgnoreCase("true"));
        return json(snapshot(includeDetails));
    }

    private JsonValue snapshot(){
        return snapshot(false);
    }

    private JsonValue snapshot(boolean detailed){
        JsonValue root = obj();
        put(root, "service", str(SERVICE));
        put(root, "version", str(VERSION));
        put(root, "detailed", bool(detailed));
        GameState state = Vars.state;
        if(state == null){
            put(root, "error", str("game state unavailable"));
            return root;
        }

        JsonValue game = obj();
        put(game, "state", str(stateName(state)));
        put(game, "paused", bool(state.isPaused()));
        put(game, "menu", bool(state.isMenu()));
        put(game, "wave", num((long)state.wave));
        put(game, "waveTime", num(seconds(state.wavetime)));
        put(game, "enemies", num((long)state.enemies));
        put(game, "gameOver", bool(state.gameOver));
        put(game, "won", bool(state.won));
        put(game, "tick", num(state.updateId));
        put(game, "map", str(safeMapName(state)));
        put(game, "width", num((long)(Vars.world != null ? Vars.world.width() : 0)));
        put(game, "height", num((long)(Vars.world != null ? Vars.world.height() : 0)));
        put(root, "game", game);

        Rules rules = state.rules;
        JsonValue ruleJson = obj();
        if(rules != null){
            put(ruleJson, "waves", bool(rules.waves));
            put(ruleJson, "waveTimer", bool(rules.waveTimer));
            put(ruleJson, "waveSpacing", num(seconds(rules.waveSpacing)));
            put(ruleJson, "winWave", num((long)rules.winWave));
            put(ruleJson, "instantBuild", bool(rules.instantBuild));
            put(ruleJson, "pauseDisabled", bool(rules.pauseDisabled));
            put(ruleJson, "unitCap", num((long)rules.unitCap));
            put(ruleJson, "infiniteResources", bool(rules.infiniteResources));
            put(ruleJson, "attackMode", bool(rules.attackMode));
            put(ruleJson, "pvp", bool(rules.pvp));
            put(ruleJson, "defaultTeam", str(rules.defaultTeam != null ? rules.defaultTeam.name : "?"));
            put(ruleJson, "waveTeam", str(rules.waveTeam != null ? rules.waveTeam.name : "?"));
        }
        put(root, "rules", ruleJson);

        Player player = Vars.player;
        Team team = player != null ? player.team() : (rules != null ? rules.defaultTeam : null);
        if(player != null){
            JsonValue playerJson = obj();
            put(playerJson, "name", str(player.name()));
            put(playerJson, "team", str(player.team().name));
            put(playerJson, "dead", bool(player.dead()));
            put(playerJson, "x", num(player.x));
            put(playerJson, "y", num(player.y));
            put(playerJson, "isBuilder", bool(player.isBuilder()));
            Unit unit = player.unit();
            put(playerJson, "unit", unit != null ? unitJson(unit) : nil());
            put(root, "player", playerJson);
        }else{
            put(root, "player", nil());
        }

        CoreBuild primaryCore = team != null ? team.core() : null;
        if(primaryCore != null){
            JsonValue coreJson = obj();
            put(coreJson, "team", str(primaryCore.team.name));
            put(coreJson, "x", num(primaryCore.x));
            put(coreJson, "y", num(primaryCore.y));
            put(coreJson, "tx", num((long)primaryCore.tileX()));
            put(coreJson, "ty", num((long)primaryCore.tileY()));
            put(coreJson, "health", num(primaryCore.health));
            put(coreJson, "maxHealth", num(primaryCore.maxHealth));
            put(coreJson, "items", itemsJson(primaryCore.items));
            put(coreJson, "itemTotal", num(primaryCore.items != null ? (long)primaryCore.items.total() : 0L));
            put(coreJson, "itemCapacity", num((long)primaryCore.block.itemCapacity));
            put(root, "core", coreJson);
        }else{
            put(root, "core", nil());
        }
        put(root, "resources", itemsJson(primaryCore != null ? primaryCore.items : null));

        JsonValue cores = arr();
        int coreCount = 0;
        if(team != null){
            Seq<CoreBuild> teamCores = team.cores();
            if(teamCores != null){
                coreCount = teamCores.size;
                int listed = 0;
                for(CoreBuild core : teamCores){
                    if(listed >= MAX_CORES) break;
                    JsonValue c = obj();
                    put(c, "team", str(core.team.name));
                    put(c, "x", num(core.x));
                    put(c, "y", num(core.y));
                    put(c, "tx", num((long)core.tileX()));
                    put(c, "ty", num((long)core.tileY()));
                    put(c, "health", num(core.health));
                    put(c, "maxHealth", num(core.maxHealth));
                    cores.addChild(c);
                    listed++;
                }
            }
        }
        put(root, "cores", cores);
        put(root, "coreCount", num((long)coreCount));

        TeamData data = team != null && state.teams != null ? state.teams.getOrNull(team) : null;
        JsonValue units = arr();
        long unitCount = 0;
        if(data != null){
            unitCount = data.units.size;
            int listed = 0;
            for(Unit unit : data.units){
                if(listed >= MAX_LIST) break;
                if(unit == null || unit.dead()) continue;
                units.addChild(unitJson(unit));
                listed++;
            }
        }
        put(root, "units", units);
        put(root, "unitCount", num(unitCount));
        put(root, "unitCap", num((long)(data != null ? data.unitCap : 0)));

        float centerX = player != null ? player.x : (primaryCore != null ? primaryCore.x : 0f);
        float centerY = player != null ? player.y : (primaryCore != null ? primaryCore.y : 0f);

        List<Unit> enemies = new ArrayList<>();
        for(Unit unit : Groups.unit){
            if(unit == null || unit.dead() || unit.team == null || team == null) continue;
            if(unit.team == team || unit.team == Team.derelict) continue;
            enemies.add(unit);
        }
        enemies.sort(Comparator.comparingDouble(u -> Mathf.dst2(centerX, centerY, u.x, u.y)));
        JsonValue enemyJson = arr();
        int enemyListed = 0;
        for(Unit unit : enemies){
            if(enemyListed >= MAX_LIST) break;
            enemyJson.addChild(unitJson(unit));
            enemyListed++;
        }
        put(root, "enemies", enemyJson);
        put(root, "enemyCount", num((long)enemies.size()));

        JsonValue buildings = arr();
        long buildingCount = 0;
        int buildingListed = 0;
        if(data != null){
            buildingCount = data.buildings.size;
            for(Building building : data.buildings){
                if(buildingListed >= MAX_LIST) break;
                if(building == null || building.dead || building instanceof CoreBuild) continue;
                if(Mathf.dst2(centerX, centerY, building.x, building.y) > NEARBY_RADIUS * NEARBY_RADIUS) continue;
                JsonValue b = obj();
                Block shownBlock = building.block;
                if(building instanceof ConstructBuild cb){
                    if(cb.current != null) shownBlock = cb.current;
                    put(b, "planned", bool(true));
                    put(b, "constructing", bool(!cb.activeDeconstruct));
                    put(b, "deconstructing", bool(cb.activeDeconstruct));
                    put(b, "progress", num(cb.progress));
                }
                put(b, "block", str(shownBlock != null ? shownBlock.name : "?"));
                put(b, "team", str(building.team != null ? building.team.name : "?"));
                put(b, "x", num(building.x));
                put(b, "y", num(building.y));
                put(b, "tx", num((long)building.tileX()));
                put(b, "ty", num((long)building.tileY()));
                put(b, "rotation", num((long)building.rotation));
                put(b, "rotatable", bool(shownBlock != null && shownBlock.rotate));
                put(b, "health", num(building.health));
                put(b, "maxHealth", num(building.maxHealth));
                if(detailed) putBuildingDetail(b, building);
                buildings.addChild(b);
                buildingListed++;
            }
        }
        put(root, "buildings", buildings);
        put(root, "buildingCount", num(buildingCount));
        put(root, "nearbyRadius", num(NEARBY_RADIUS));
        if(detailed) putPowerGrids(root, data);

        putBuildPlans(root, team, data);
        putResearch(root, team);
        putOreSummary(root, team);

        return root;
    }

    private static double round3(float value){
        if(!Float.isFinite(value)) return 0.0;
        return Math.round(value * 1000.0) / 1000.0;
    }

    private void putBuildingDetail(JsonValue out, Building building){
        Block block = building.block;
        if(block == null) return;

        if(block instanceof OverflowGate) put(out, "rotationRole", str("internal-routing"));
        put(out, "enabled", bool(building.enabled));
        BlockStatus status = building.status();
        put(out, "status", str(status != null ? status.name() : "?"));
        put(out, "efficiency", num(round3(building.efficiency)));
        boolean working = building.enabled && (building.getPowerProduction() > 0.0001f
            || (building.efficiency > 0.0001f && building.productionValid()));
        put(out, "working", bool(working));
        float warmup = building.warmup();
        if(warmup > 0.001f) put(out, "warmup", num(round3(warmup)));
        float progress = building.progress();
        if(progress > 0.001f) put(out, "progress", num(round3(progress)));

        if(building.items != null && building.items.total() > 0){
            JsonValue items = obj();
            for(Item item : Vars.content.items()){
                int amount = building.items.get(item);
                if(amount > 0) put(items, item.name, num((long)amount));
            }
            put(out, "items", items);
            put(out, "itemTotal", num((long)building.items.total()));
            if(block.itemCapacity > 0) put(out, "itemCapacity", num((long)block.itemCapacity));
        }

        if(building.liquids != null){
            JsonValue liquids = obj();
            float total = 0f;
            for(Liquid liquid : Vars.content.liquids()){
                float amount = building.liquids.get(liquid);
                if(amount > 0.0001f){
                    put(liquids, liquid.name, num(round3(amount)));
                    total += amount;
                }
            }
            if(total > 0.0001f){
                put(out, "liquids", liquids);
                put(out, "liquidTotal", num(round3(total)));
                if(block.liquidCapacity > 0) put(out, "liquidCapacity", num(round3(block.liquidCapacity)));
            }
        }

        if(building instanceof TurretBuild turret){
            put(out, "shooting", bool(turret.isShooting));
            if(turret instanceof ItemTurretBuild itemTurret){
                put(out, "ammoTotal", num((long)itemTurret.totalAmmo));
                if(block instanceof Turret turretBlock) put(out, "maxAmmo", num((long)turretBlock.maxAmmo));
                if(itemTurret.ammo != null && itemTurret.ammo.size > 0){
                    JsonValue ammo = obj();
                    for(Turret.AmmoEntry entry : itemTurret.ammo){
                        if(entry instanceof ItemEntry itemEntry && itemEntry.item != null){
                            put(ammo, itemEntry.item.name, num((long)itemEntry.amount));
                        }
                    }
                    put(out, "ammo", ammo);
                }
            }
        }

        if(building.power != null){
            JsonValue power = obj();
            put(power, "status", num(round3(building.power.status)));
            if(building.power.graph != null) put(power, "grid", num((long)building.power.graph.getID()));
            if(block.consPower != null && block.consPower.usage > 0.0001f){
                put(power, "use", num(round3(block.consPower.usage)));
                put(power, "usePerSecond", num(round3(block.consPower.usage * 60f)));
            }
            float production = building.getPowerProduction();
            if(block instanceof PowerGenerator generator){
                put(power, "production", num(round3(production)));
                put(power, "productionPerSecond", num(round3(production * 60f)));
                put(power, "maxProduction", num(round3(generator.powerProduction)));
                put(power, "maxProductionPerSecond", num(round3(generator.powerProduction * 60f)));
            }else if(production > 0.0001f){
                put(power, "production", num(round3(production)));
                put(power, "productionPerSecond", num(round3(production * 60f)));
            }
            if(block.consPower != null && block.consPower.buffered){
                JsonValue storage = obj();
                float capacity = block.consPower.capacity;
                put(storage, "stored", num(round3(building.power.status * capacity)));
                put(storage, "capacity", num(round3(capacity)));
                put(power, "storage", storage);
            }
            put(out, "power", power);
        }

        Set<String> missing = new LinkedHashSet<>();
        collectMissing(building, missing);
        if(!missing.isEmpty()){
            JsonValue arr = arr();
            for(String item : missing) arr.addChild(str(item));
            put(out, "missing", arr);
        }
    }

    private void collectMissing(Building building, Set<String> missing){
        if(building == null || building.block == null) return;
        Consume[] consumers = building.block.nonOptionalConsumers;
        if(consumers != null){
            for(Consume consumer : consumers){
                if(consumer == null) continue;
                if(consumer instanceof ConsumeItems consumeItems){
                    if(consumeItems.items != null){
                        for(ItemStack stack : consumeItems.items){
                            if(building.items == null || building.items.get(stack.item) <= 0) missing.add(stack.item.name);
                        }
                    }
                }else if(consumer instanceof ConsumeLiquids consumeLiquids){
                    if(consumeLiquids.liquids != null){
                        for(LiquidStack stack : consumeLiquids.liquids){
                            if(building.liquids == null || building.liquids.get(stack.liquid) <= 0) missing.add(stack.liquid.name);
                        }
                    }
                }else if(consumer instanceof ConsumeLiquid consumeLiquid){
                    if(building.liquids == null || building.liquids.get(consumeLiquid.liquid) <= 0) missing.add(consumeLiquid.liquid.name);
                }else if(consumer instanceof ConsumePower consumePower){
                    if(!consumePower.buffered && building.power != null && building.power.status < 0.99f) missing.add("power");
                }else if(consumer instanceof ConsumeItemFlammable){
                    if(consumer.efficiency(building) <= 0.0001f) missing.add("fuel");
                }else if(consumer instanceof ConsumeItemExplode){
                    if(consumer.efficiency(building) <= 0.0001f) missing.add("explosive");
                }else if(consumer instanceof ConsumeItemFilter){
                    if(!(building instanceof ItemTurretBuild) && consumer.efficiency(building) <= 0.0001f) missing.add("item");
                }
            }
        }
        if(building instanceof ItemTurretBuild itemTurret && itemTurret.totalAmmo == 0){
            missing.add("ammo");
        }
    }

    private void putPowerGrids(JsonValue root, TeamData data){
        if(data == null || data.buildings == null) return;
        java.util.Map<Integer, PowerGraph> graphs = new LinkedHashMap<>();
        for(Building building : data.buildings){
            if(building != null && building.power != null && building.power.graph != null){
                graphs.putIfAbsent(building.power.graph.getID(), building.power.graph);
            }
        }
        if(graphs.isEmpty()) return;
        JsonValue arr = arr();
        for(PowerGraph graph : graphs.values()){
            JsonValue out = obj();
            float producedPerSecond = graph.getLastScaledPowerIn() * 60f;
            float neededPerSecond = graph.getLastScaledPowerOut() * 60f;
            float satisfaction = graph.getSatisfaction();
            // lastPowerProduced is a raw per-frame value and cannot be converted safely with
            // the *current* Time.delta (the frame delta may differ from the update frame).
            // Reconstruct available power from last-tick production/demand and satisfaction.
            float availablePerSecond = producedPerSecond;
            if(neededPerSecond > producedPerSecond){
                availablePerSecond = Math.max(producedPerSecond, Math.min(neededPerSecond, satisfaction * neededPerSecond));
            }
            put(out, "id", num((long)graph.getID()));
            put(out, "producedPerSecond", num(round3(producedPerSecond)));
            put(out, "neededPerSecond", num(round3(neededPerSecond)));
            put(out, "availablePerSecond", num(round3(availablePerSecond)));
            put(out, "batteryUsedPerSecond", num(round3(Math.max(0f, availablePerSecond - producedPerSecond))));
            put(out, "balancePerSecond", num(round3(graph.getPowerBalance() * 60f)));
            put(out, "satisfaction", num(round3(satisfaction)));
            put(out, "stored", num(round3(graph.getLastPowerStored())));
            put(out, "capacity", num(round3(graph.getLastCapacity())));
            put(out, "producers", num((long)(graph.producers != null ? graph.producers.size : 0)));
            put(out, "consumers", num((long)(graph.consumers != null ? graph.consumers.size : 0)));
            put(out, "batteries", num((long)(graph.batteries != null ? graph.batteries.size : 0)));
            arr.addChild(out);
        }
        put(root, "powerGrids", arr);
    }

    private void putBuildPlans(JsonValue root, Team team, TeamData data){
        prunePausedBuilds();
        Unit unit = Vars.player != null ? Vars.player.unit() : null;
        JsonValue plans = arr();
        Set<String> seen = new HashSet<>();
        int total = 0;
        int listed = 0;

        if(unit != null && unit.plans != null){
            for(BuildPlan plan : unit.plans){
                if(plan == null || plan.breaking || plan.block == null) continue;
                String id = buildPlanId(plan);
                if(!seen.add(id)) continue;
                total++;
                if(listed < MAX_LIST){
                    plans.addChild(buildPlanJson(plan, unit, team, planTileState(plan), false, true));
                    listed++;
                }
            }
        }

        for(java.util.Map.Entry<String, BuildPlan> entry : pausedBuilds.entrySet()){
            BuildPlan plan = entry.getValue();
            if(plan == null || plan.breaking || plan.block == null) continue;
            if(!seen.add(entry.getKey())) continue;
            total++;
            if(listed < MAX_LIST){
                plans.addChild(buildPlanJson(plan, unit, team, "paused", true, false));
                listed++;
            }
        }

        // A half-built ConstructBuild can outlive unit.plans (for example after a bridge or
        // game restart, or after an older bridge version left an orphan). Expose it as an
        // orphaned/resumable plan so resume_build can reconstruct a BuildPlan from the tile.
        if(data != null){
            for(Building building : data.buildings){
                if(!(building instanceof ConstructBuild cb) || cb.activeDeconstruct || cb.current == null) continue;
                BuildPlan plan = new BuildPlan(building.tileX(), building.tileY(), cb.rotation, cb.current, cb.lastConfig);
                String id = buildPlanId(plan);
                if(!seen.add(id)) continue;
                total++;
                if(listed < MAX_LIST){
                    plans.addChild(buildPlanJson(plan, unit, team, "orphaned", false, false));
                    listed++;
                }
            }
        }

        put(root, "buildPlans", plans);
        put(root, "buildPlanCount", num((long)total));
    }

    private static final class OrePatch{
        final Item item;
        final int minX, minY, maxX, maxY, tiles, nearestX, nearestY;
        final long distance2;

        OrePatch(Item item, int minX, int minY, int maxX, int maxY, int tiles, int nearestX, int nearestY, long distance2){
            this.item = item;
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
            this.tiles = tiles;
            this.nearestX = nearestX;
            this.nearestY = nearestY;
            this.distance2 = distance2;
        }
    }

    private void putOreSummary(JsonValue root, Team team){
        JsonValue out = obj();
        int centerX = 0;
        int centerY = 0;
        String source = "none";
        Unit unit = Vars.player != null ? Vars.player.unit() : null;
        if(unit != null && !unit.dead()){
            centerX = Mathf.floor(unit.x / Vars.tilesize);
            centerY = Mathf.floor(unit.y / Vars.tilesize);
            source = "player";
        }else{
            CoreBuild core = team != null ? team.core() : null;
            if(core != null){
                centerX = core.tileX();
                centerY = core.tileY();
                source = "core";
            }else if(Vars.world != null){
                centerX = Vars.world.width() / 2;
                centerY = Vars.world.height() / 2;
                source = "mapCenter";
            }
        }
        put(out, "centerX", num((long)centerX));
        put(out, "centerY", num((long)centerY));
        put(out, "centerSource", str(source));

        JsonValue items = arr();
        if(Vars.world != null){
            int width = Vars.world.width();
            int height = Vars.world.height();
            boolean[] visited = new boolean[width * height];
            int[] queueX = new int[width * height];
            int[] queueY = new int[width * height];
            java.util.Map<Item, OrePatch> best = new java.util.HashMap<>();
            java.util.Map<Item, Integer> counts = new java.util.HashMap<>();

            for(int y = 0; y < height; y++){
                for(int x = 0; x < width; x++){
                    int index = y * width + x;
                    if(visited[index]) continue;
                    Tile tile = Vars.world.tile(x, y);
                    Item ore = tile != null && tile.build == null ? MapRenderer.oreAt(tile) : null;
                    if(ore == null) continue;

                    int head = 0;
                    int tail = 0;
                    queueX[tail] = x;
                    queueY[tail] = y;
                    tail++;
                    visited[index] = true;
                    int minX = x, maxX = x, minY = y, maxY = y;
                    int tiles = 0;
                    int nearestX = x, nearestY = y;
                    long nearestDistance = Long.MAX_VALUE;

                    while(head < tail){
                        int cx = queueX[head];
                        int cy = queueY[head];
                        head++;
                        tiles++;
                        if(cx < minX) minX = cx;
                        if(cx > maxX) maxX = cx;
                        if(cy < minY) minY = cy;
                        if(cy > maxY) maxY = cy;
                        long dx = (long)cx - centerX;
                        long dy = (long)cy - centerY;
                        long distance = dx * dx + dy * dy;
                        if(distance < nearestDistance){
                            nearestDistance = distance;
                            nearestX = cx;
                            nearestY = cy;
                        }

                        for(int oy = -1; oy <= 1; oy++){
                            for(int ox = -1; ox <= 1; ox++){
                                if(ox == 0 && oy == 0) continue;
                                int nx = cx + ox;
                                int ny = cy + oy;
                                if(nx < 0 || ny < 0 || nx >= width || ny >= height) continue;
                                int ni = ny * width + nx;
                                if(visited[ni]) continue;
                                Tile neighbor = Vars.world.tile(nx, ny);
                                Item other = neighbor != null && neighbor.build == null ? MapRenderer.oreAt(neighbor) : null;
                                if(other != ore) continue;
                                visited[ni] = true;
                                queueX[tail] = nx;
                                queueY[tail] = ny;
                                tail++;
                            }
                        }
                    }

                    Integer count = counts.get(ore);
                    counts.put(ore, count == null ? 1 : count + 1);
                    OrePatch patch = new OrePatch(ore, minX, minY, maxX, maxY, tiles, nearestX, nearestY, nearestDistance);
                    OrePatch current = best.get(ore);
                    if(current == null || patch.distance2 < current.distance2){
                        best.put(ore, patch);
                    }
                }
            }

            for(Item item : Vars.content.items()){
                OrePatch patch = best.get(item);
                if(patch == null) continue;
                JsonValue entry = obj();
                put(entry, "item", str(item.name));
                put(entry, "nearestX", num((long)patch.nearestX));
                put(entry, "nearestY", num((long)patch.nearestY));
                put(entry, "distance", num(Math.round(Math.sqrt(patch.distance2) * 10.0) / 10.0));
                put(entry, "x1", num((long)patch.minX));
                put(entry, "y1", num((long)patch.minY));
                put(entry, "x2", num((long)patch.maxX));
                put(entry, "y2", num((long)patch.maxY));
                put(entry, "tiles", num((long)patch.tiles));
                put(entry, "patchCount", num((long)counts.getOrDefault(item, 0)));
                items.addChild(entry);
            }
        }
        put(out, "items", items);
        put(root, "oreSummary", out);
    }

    private void putResearch(JsonValue root, Team team){
        JsonValue out = obj();
        boolean campaign = Vars.state != null && Vars.state.isCampaign();
        TechNode tree = currentTechTree();
        put(out, "campaign", bool(campaign));
        put(out, "allUnlocked", bool(!campaign));
        if(tree == null){
            put(out, "planet", str(Vars.state != null && Vars.state.rules != null && Vars.state.rules.planet != null ? Vars.state.rules.planet.name : "?"));
            put(out, "researchable", arr());
            put(out, "researchableCount", num(0L));
            put(out, "unlocked", arr());
            put(out, "unlockedCount", num(0L));
            put(out, "note", str("当前没有可用科技树"));
            put(root, "research", out);
            return;
        }

        put(out, "planet", str(Vars.state != null && Vars.state.rules != null && Vars.state.rules.planet != null ? Vars.state.rules.planet.name : "?"));
        Seq<TechNode> nodes = new Seq<>();
        collectTechNodes(tree, nodes);
        CoreBuild core = team != null ? team.core() : null;
        JsonValue researchable = arr();
        JsonValue unlocked = arr();
        int researchableCount = 0;
        int unlockedCount = 0;
        int researchableListed = 0;
        int unlockedListed = 0;
        for(TechNode node : nodes){
            if(node == null || node.content == null) continue;
            boolean isUnlocked = campaign ? node.content.unlockedHost() : true;
            if(isUnlocked){
                unlockedCount++;
                if(unlockedListed < MAX_LIST){
                    unlocked.addChild(str(node.content.name));
                    unlockedListed++;
                }
            }else if(canResearchNow(node)){
                researchableCount++;
                if(researchableListed < MAX_LIST){
                    researchable.addChild(researchEntry(node, core));
                    researchableListed++;
                }
            }
        }
        put(out, "researchable", researchable);
        put(out, "researchableCount", num((long)researchableCount));
        put(out, "unlocked", unlocked);
        put(out, "unlockedCount", num((long)unlockedCount));
        put(root, "research", out);
    }

    private JsonValue researchEntry(TechNode node, CoreBuild core){
        JsonValue out = obj();
        put(out, "name", str(node.content.name));
        put(out, "type", str(node.content.getContentType().name()));
        JsonValue cost = arr();
        JsonValue missing = arr();
        boolean ready = true;
        int total = node.requirements != null ? node.requirements.length : 0;
        for(int i = 0; i < total; i++){
            ItemStack req = node.requirements[i];
            ItemStack done = node.finishedRequirements != null && i < node.finishedRequirements.length ? node.finishedRequirements[i] : null;
            int remaining = Math.max(0, req.amount - (done != null ? done.amount : 0));
            int have = core != null && core.items != null ? core.items.get(req.item) : 0;
            JsonValue c = obj();
            put(c, "item", str(req.item.name));
            put(c, "need", num((long)remaining));
            put(c, "finished", num((long)(done != null ? done.amount : 0)));
            cost.addChild(c);
            if(remaining > have){
                JsonValue m = obj();
                put(m, "item", str(req.item.name));
                put(m, "need", num((long)remaining));
                put(m, "have", num((long)have));
                missing.addChild(m);
                ready = false;
            }
        }
        put(out, "cost", cost);
        put(out, "missing", missing);
        put(out, "ready", bool(ready));
        return out;
    }

    private TechNode currentTechTree(){
        if(Vars.state == null || Vars.state.rules == null) return null;
        Planet planet = Vars.state.rules.planet;
        if(planet == null) return null;
        if(planet.techTree != null) return planet.techTree;
        for(TechNode root : TechTree.roots){
            if(root.planet == planet) return root;
        }
        return null;
    }

    private void collectTechNodes(TechNode node, Seq<TechNode> out){
        if(node == null) return;
        out.add(node);
        if(node.children != null){
            for(TechNode child : node.children) collectTechNodes(child, out);
        }
    }

    private TechNode findTechNode(TechNode node, String name){
        if(node == null || name == null) return null;
        if(node.content != null && node.content.name.equalsIgnoreCase(name)) return node;
        if(node.children != null){
            for(TechNode child : node.children){
                TechNode found = findTechNode(child, name);
                if(found != null) return found;
            }
        }
        return null;
    }

    private boolean canResearchNow(TechNode node){
        if(node == null) return false;
        TechNode parent = node.parent;
        while(parent != null){
            if(parent.content == null || !parent.content.unlockedHost()) return false;
            parent = parent.parent;
        }
        if(node.objectives != null){
            for(var objective : node.objectives){
                if(objective != null && !objective.complete()) return false;
            }
        }
        return true;
    }

    private JsonValue buildPlanJson(BuildPlan plan, Unit unit, Team team, String stateName, boolean paused, boolean inQueue){
        JsonValue out = obj();
        put(out, "id", str(buildPlanId(plan)));
        put(out, "block", str(plan.block != null ? plan.block.name : "?"));
        put(out, "tx", num((long)plan.x));
        put(out, "ty", num((long)plan.y));
        put(out, "rotation", num((long)plan.rotation));
        put(out, "rotatable", bool(plan.block != null && plan.block.rotate));
        put(out, "state", str(stateName));
        put(out, "paused", bool(paused));
        put(out, "inQueue", bool(inQueue));
        put(out, "resumable", bool(!inQueue));
        Tile tile = Vars.world != null ? Vars.world.tile(plan.x, plan.y) : null;
        ConstructBuild cb = tile != null && tile.build instanceof ConstructBuild c && !c.activeDeconstruct && c.current == plan.block ? c : null;
        float progress = cb != null ? cb.progress : 0f;
        put(out, "progress", num(progress));
        if(cb != null){
            put(out, "health", num(cb.health));
            put(out, "maxHealth", num(cb.maxHealth));
        }
        put(out, "inRange", bool(unit != null && unit.within(plan, buildRangeFor(unit))));
        JsonValue missing = arr();
        boolean waiting = collectMissing(plan.block, team, progress, missing);
        put(out, "missing", missing);
        put(out, "waiting", bool(waiting));
        return out;
    }

    private String planTileState(BuildPlan plan){
        Tile tile = Vars.world != null ? Vars.world.tile(plan.x, plan.y) : null;
        if(tile != null && tile.build instanceof ConstructBuild cb && !cb.activeDeconstruct && cb.current == plan.block){
            return "building";
        }
        return "queued";
    }

    private float buildRangeFor(Unit unit){
        if(unit == null) return 0f;
        return Vars.state != null && Vars.state.rules != null && Vars.state.rules.infiniteResources
            ? Float.MAX_VALUE : unit.type.buildRange;
    }

    private boolean collectMissing(Block block, Team team, float progress, JsonValue missing){
        if(block == null || Vars.state == null || Vars.state.rules == null) return true;
        if(Vars.state.rules.infiniteResources || (team != null && team.rules() != null && team.rules().infiniteResources)) return false;
        CoreBuild core = team != null ? team.core() : null;
        boolean waiting = core == null || core.items == null;
        float remainingFraction = 1f - Mathf.clamp(progress);
        if(block.requirements != null){
            for(ItemStack req : block.requirements){
                if(req == null || req.item == null) continue;
                int full = Mathf.round(req.amount * Vars.state.rules.buildCostMultiplier);
                int need = Math.max(0, Mathf.round(full * remainingFraction));
                int have = core != null && core.items != null ? core.items.get(req.item) : 0;
                if(need > have){
                    JsonValue item = obj();
                    put(item, "item", str(req.item.name));
                    put(item, "need", num((long)need));
                    put(item, "have", num((long)have));
                    missing.addChild(item);
                    waiting = true;
                }
            }
        }
        return waiting;
    }

    private void prunePausedBuilds(){
        if(Vars.world == null){
            pausedBuilds.clear();
            return;
        }
        Iterator<java.util.Map.Entry<String, BuildPlan>> it = pausedBuilds.entrySet().iterator();
        while(it.hasNext()){
            java.util.Map.Entry<String, BuildPlan> entry = it.next();
            BuildPlan plan = entry.getValue();
            Tile tile = Vars.world.tile(plan.x, plan.y);
            if(tile == null){
                it.remove();
                continue;
            }
            if(tile.build instanceof ConstructBuild cb){
                if(cb.activeDeconstruct || cb.current != plan.block) it.remove();
            }else if(tile.build != null){
                it.remove();
            }else if(plan.block != null && ((plan.block.isFloor() && tile.floor() == plan.block) || (plan.block.isOverlay() && tile.overlay() == plan.block))){
                it.remove();
            }
        }
    }

    private BuildPlan planFromConstruct(Tile tile){
        if(tile == null || !(tile.build instanceof ConstructBuild cb) || cb.activeDeconstruct || cb.current == null) return null;
        BuildPlan plan = new BuildPlan(tile.x, tile.y, cb.rotation, cb.current, cb.lastConfig);
        plan.progress = cb.progress;
        return plan;
    }

    private static String buildPlanId(BuildPlan plan){
        return buildPlanId(plan.x, plan.y);
    }

    private static String buildPlanId(int x, int y){
        return "build-" + x + "-" + y;
    }

    private static int[] parseBuildPlanId(String id){
        if(id == null || !id.startsWith("build-")) return null;
        String[] parts = id.substring(6).split("-");
        if(parts.length != 2) return null;
        try{
            return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
        }catch(NumberFormatException e){
            return null;
        }
    }

    private BuildPlan findActivePlan(Unit unit, String id, int[] pos){
        if(unit == null || unit.plans == null) return null;
        for(BuildPlan plan : unit.plans){
            if(plan == null || plan.breaking) continue;
            if(id != null && !id.isEmpty() && buildPlanId(plan).equals(id)) return plan;
            if(pos != null && plan.x == pos[0] && plan.y == pos[1]) return plan;
        }
        return null;
    }

    private void removeActivePlan(Unit unit, BuildPlan target){
        if(unit == null || unit.plans == null || target == null) return;
        Iterator<BuildPlan> it = unit.plans.iterator();
        while(it.hasNext()){
            if(it.next() == target){
                it.remove();
                return;
            }
        }
    }


    private String mapsJson(){
        JsonValue root = obj();
        JsonValue maps = arr();
        if(Vars.maps != null){
            for(Map map : Vars.maps.all()){
                if(map == null) continue;
                JsonValue m = obj();
                put(m, "name", str(map.plainName()));
                put(m, "width", num((long)map.width));
                put(m, "height", num((long)map.height));
                JsonValue modes = arr();
                for(Gamemode mode : new Gamemode[]{Gamemode.survival, Gamemode.sandbox, Gamemode.attack}){
                    if(mode.valid(map)) modes.addChild(str(mode.name()));
                }
                put(m, "modes", modes);
                maps.addChild(m);
            }
        }
        put(root, "maps", maps);
        return json(root);
    }

    private static Float publicFloat(Object target, String fieldName){
        if(target == null) return null;
        try{
            Field field = target.getClass().getField(fieldName);
            if(field.getType() == float.class) return field.getFloat(target);
        }catch(Throwable ignored){
        }
        return null;
    }

    private static void putItemStackList(JsonValue root, String key, ItemStack[] stacks){
        if(stacks == null || stacks.length == 0) return;
        JsonValue arr = arr();
        for(ItemStack stack : stacks){
            if(stack == null || stack.item == null) continue;
            JsonValue entry = obj();
            put(entry, "item", str(stack.item.name));
            put(entry, "amount", num((long)stack.amount));
            arr.addChild(entry);
        }
        if(arr.child != null) put(root, key, arr);
    }

    private String blockDetailsJson(String query){
        JsonValue out = obj();
        String wanted = queryParam(query, "name");
        Block block = null;
        String source = null;
        if(wanted != null && !wanted.trim().isEmpty()){
            block = Vars.content.block(wanted.trim());
            source = "name";
        }else{
            String rawX = queryParam(query, "tx");
            String rawY = queryParam(query, "ty");
            if(rawX != null && rawY != null && Vars.world != null){
                int tx = parseAxis(rawX, Integer.MIN_VALUE);
                int ty = parseAxis(rawY, Integer.MIN_VALUE);
                if(tx != Integer.MIN_VALUE && ty != Integer.MIN_VALUE){
                    Tile tile = Vars.world.tile(tx, ty);
                    if(tile != null){
                        if(tile.build != null){
                            block = tile.build.block;
                            if(tile.build instanceof ConstructBuild cb && cb.current != null) block = cb.current;
                        }else{
                            block = tile.block();
                        }
                        source = "tile";
                    }
                }
            }
        }
        if(block == null){
            if(wanted != null && !wanted.trim().isEmpty()){
                fail(out, "找不到方块: " + wanted.trim());
            }else{
                fail(out, "block 需要 name=<方块 id> 或 tx/ty=<地块坐标>");
            }
            return json(out);
        }

        put(out, "source", str(source));
        put(out, "id", str(block.name));
        put(out, "name", str(block.localizedName != null && !block.localizedName.isEmpty() ? block.localizedName : block.name));
        if(block.description != null && !block.description.trim().isEmpty()) put(out, "description", str(block.description));
        if(block.details != null && !block.details.trim().isEmpty()) put(out, "details", str(block.details));
        put(out, "category", str(block.category != null ? block.category.name() : "?"));
        put(out, "size", num((long)block.size));
        if(block.health > 0) put(out, "health", num((long)block.health));
        if(block.armor != 0f) put(out, "armor", num(round3(block.armor)));
        if(block.buildTime >= 0f){
            put(out, "buildTimeTicks", num(round3(block.buildTime)));
            put(out, "buildTimeSeconds", num(round3(block.buildTime / 60f)));
        }
        put(out, "rotatable", bool(block.rotate));
        put(out, "lockRotation", bool(block.lockRotation));
        put(out, "rotationRole", str(block instanceof OverflowGate ? "internal-routing" : block.rotate ? "player" : "fixed"));
        put(out, "hasItems", bool(block.hasItems));
        if(block.itemCapacity > 0) put(out, "itemCapacity", num((long)block.itemCapacity));
        put(out, "hasLiquids", bool(block.hasLiquids));
        if(block.liquidCapacity > 0f) put(out, "liquidCapacity", num(round3(block.liquidCapacity)));
        put(out, "hasPower", bool(block.hasPower));
        put(out, "outputsPower", bool(block.outputsPower));
        putItemStackList(out, "requirements", block.requirements);

        putBlockPower(out, block);
        Float range = publicFloat(block, "range");
        if(range != null && range > 0f){
            put(out, "range", num(round3(range)));
            put(out, "rangeTiles", num(round3(range / Vars.tilesize)));
        }
        putBlockRecipe(out, block);
        putBlockAmmo(out, block);
        putDrillDetails(out, block);
        putRepairDetails(out, block);
        return json(out);
    }

    private void putBlockPower(JsonValue out, Block block){
        ConsumePower consume = block.consPower;
        float use = consume != null ? consume.usage : 0f;
        float production = 0f;
        if(block instanceof PowerGenerator generator) production = generator.powerProduction;
        else if(block instanceof PowerSource source) production = source.powerProduction;
        if(!block.hasPower && !block.outputsPower && consume == null && production <= 0f) return;

        JsonValue power = obj();
        if(block.outputsPower || production > 0f) put(power, "outputs", bool(true));
        if(use > 0.0001f){
            put(power, "use", num(round3(use)));
            put(power, "usePerSecond", num(round3(use * 60f)));
        }
        if(production > 0.0001f){
            put(power, "production", num(round3(production)));
            put(power, "productionPerSecond", num(round3(production * 60f)));
        }
        if(consume != null && consume.capacity > 0f) put(power, "capacity", num(round3(consume.capacity)));
        if(consume != null) put(power, "buffered", bool(consume.buffered));
        if(power.child != null) put(out, "power", power);
    }

    private void addRecipeInputs(JsonValue inputs, Consume[] consumers, boolean optional){
        if(consumers == null) return;
        for(Consume consumer : consumers){
            if(consumer == null) continue;
            if(consumer instanceof ConsumeItems items){
                if(items.items == null) continue;
                for(ItemStack stack : items.items){
                    if(stack == null || stack.item == null) continue;
                    JsonValue entry = obj();
                    put(entry, "item", str(stack.item.name));
                    put(entry, "amount", num((long)stack.amount));
                    if(optional) put(entry, "optional", bool(true));
                    inputs.addChild(entry);
                }
            }else if(consumer instanceof ConsumeLiquids liquids){
                if(liquids.liquids == null) continue;
                for(LiquidStack stack : liquids.liquids){
                    if(stack == null || stack.liquid == null) continue;
                    JsonValue entry = obj();
                    put(entry, "liquid", str(stack.liquid.name));
                    put(entry, "amount", num(round3(stack.amount)));
                    if(optional) put(entry, "optional", bool(true));
                    inputs.addChild(entry);
                }
            }else if(consumer instanceof ConsumeLiquid liquid){
                if(liquid.liquid == null) continue;
                JsonValue entry = obj();
                put(entry, "liquid", str(liquid.liquid.name));
                put(entry, "amount", num(round3(liquid.amount)));
                if(optional) put(entry, "optional", bool(true));
                inputs.addChild(entry);
            }
        }
    }

    private void addItemOutputs(JsonValue outputs, ItemStack[] stacks, ItemStack single){
        if(stacks != null && stacks.length > 0){
            for(ItemStack stack : stacks){
                if(stack == null || stack.item == null) continue;
                JsonValue entry = obj();
                put(entry, "item", str(stack.item.name));
                put(entry, "amount", num((long)stack.amount));
                outputs.addChild(entry);
            }
        }else if(single != null && single.item != null){
            JsonValue entry = obj();
            put(entry, "item", str(single.item.name));
            put(entry, "amount", num((long)single.amount));
            outputs.addChild(entry);
        }
    }

    private void addLiquidOutputs(JsonValue outputs, LiquidStack[] stacks, LiquidStack single){
        if(stacks != null && stacks.length > 0){
            for(LiquidStack stack : stacks){
                if(stack == null || stack.liquid == null) continue;
                JsonValue entry = obj();
                put(entry, "liquid", str(stack.liquid.name));
                put(entry, "amount", num(round3(stack.amount)));
                outputs.addChild(entry);
            }
        }else if(single != null && single.liquid != null){
            JsonValue entry = obj();
            put(entry, "liquid", str(single.liquid.name));
            put(entry, "amount", num(round3(single.amount)));
            outputs.addChild(entry);
        }
    }

    private void putBlockRecipe(JsonValue out, Block block){
        JsonValue inputs = arr();
        addRecipeInputs(inputs, block.nonOptionalConsumers, false);
        addRecipeInputs(inputs, block.optionalConsumers, true);
        JsonValue outputs = arr();
        JsonValue recipe = obj();

        if(block instanceof GenericCrafter crafter){
            if(crafter.craftTime > 0f){
                put(recipe, "craftTimeTicks", num(round3(crafter.craftTime)));
                put(recipe, "craftTimeSeconds", num(round3(crafter.craftTime / 60f)));
            }
            addItemOutputs(outputs, crafter.outputItems, crafter.outputItem);
            addLiquidOutputs(outputs, crafter.outputLiquids, crafter.outputLiquid);
        }else if(block instanceof ConsumeGenerator generator){
            if(generator.itemDuration > 0f){
                put(recipe, "fuelDurationTicks", num(round3(generator.itemDuration)));
                put(recipe, "fuelDurationSeconds", num(round3(generator.itemDuration / 60f)));
            }
            if(generator.outputLiquid != null && generator.outputLiquid.liquid != null){
                addLiquidOutputs(outputs, null, generator.outputLiquid);
            }
            putFuels(out, generator);
        }

        if(inputs.child != null) put(recipe, "inputs", inputs);
        if(outputs.child != null) put(recipe, "outputs", outputs);
        if(recipe.child != null) put(out, "recipe", recipe);
    }

    private void putFuels(JsonValue out, ConsumeGenerator generator){
        if(generator.filterItem == null || generator.filterItem.filter == null) return;
        JsonValue fuels = arr();
        int count = 0;
        for(Item item : Vars.content.items()){
            if(item != null && generator.filterItem.filter.get(item)){
                fuels.addChild(str(item.name));
                count++;
                if(count >= 64) break;
            }
        }
        if(count > 0){
            put(out, "fuels", fuels);
            if(count >= 64) put(out, "fuelsTruncated", bool(true));
        }
    }

    private void putBlockAmmo(JsonValue out, Block block){
        if(!(block instanceof Turret turret)) return;
        JsonValue turretJson = obj();
        if(turret.maxAmmo > 0) put(turretJson, "maxAmmo", num((long)turret.maxAmmo));
        if(turret.ammoPerShot > 0) put(turretJson, "ammoPerShot", num((long)turret.ammoPerShot));
        if(turret.reload > 0f){
            put(turretJson, "reloadTicks", num(round3(turret.reload)));
            put(turretJson, "reloadSeconds", num(round3(turret.reload / 60f)));
        }
        put(turretJson, "targetAir", bool(turret.targetAir));
        put(turretJson, "targetGround", bool(turret.targetGround));

        JsonValue ammo = arr();
        if(block instanceof ItemTurret itemTurret && itemTurret.ammoTypes != null){
            for(var entry : itemTurret.ammoTypes.entries()){
                if(entry == null || entry.key == null || entry.value == null) continue;
                JsonValue item = obj();
                put(item, "item", str(entry.key.name));
                putBulletStats(item, entry.value);
                ammo.addChild(item);
            }
        }else if(block instanceof LiquidTurret liquidTurret && liquidTurret.ammoTypes != null){
            for(var entry : liquidTurret.ammoTypes.entries()){
                if(entry == null || entry.key == null || entry.value == null) continue;
                JsonValue liquid = obj();
                put(liquid, "liquid", str(entry.key.name));
                putBulletStats(liquid, entry.value);
                ammo.addChild(liquid);
            }
        }
        if(ammo.child != null) put(turretJson, "ammo", ammo);
        put(out, "turret", turretJson);
    }

    private void putBulletStats(JsonValue out, BulletType bullet){
        put(out, "ammoMultiplier", num(round3(bullet.ammoMultiplier)));
        put(out, "damage", num(round3(bullet.damage)));
        if(bullet.rangeChange != 0f) put(out, "rangeChange", num(round3(bullet.rangeChange)));
        if(bullet.reloadMultiplier != 1f) put(out, "reloadMultiplier", num(round3(bullet.reloadMultiplier)));
    }

    private void putDrillDetails(JsonValue out, Block block){
        if(!(block instanceof Drill drill)) return;
        JsonValue drillJson = obj();
        put(drillJson, "tier", num((long)drill.tier));
        if(drill.drillTime > 0f){
            put(drillJson, "drillTimeTicks", num(round3(drill.drillTime)));
            put(drillJson, "drillTimeSeconds", num(round3(drill.drillTime / 60f)));
        }
        if(drill.hardnessDrillMultiplier > 0f) put(drillJson, "hardnessDrillMultiplier", num(round3(drill.hardnessDrillMultiplier)));
        if(drill.liquidBoostIntensity > 1f) put(drillJson, "liquidBoostIntensity", num(round3(drill.liquidBoostIntensity)));
        put(out, "drill", drillJson);
    }

    private void putRepairDetails(JsonValue out, Block block){
        if(!(block instanceof MendProjector mender)) return;
        JsonValue repair = obj();
        put(repair, "healPercent", num(round3(mender.healPercent)));
        put(repair, "reloadTicks", num(round3(mender.reload)));
        put(repair, "reloadSeconds", num(round3(mender.reload / 60f)));
        put(repair, "phaseBoost", num(round3(mender.phaseBoost)));
        put(repair, "phaseRangeBoost", num(round3(mender.phaseRangeBoost)));
        put(out, "repair", repair);
    }

    private String tilesJson(String query){
        int r = Math.max(1, Math.min(16, queryInt(query, "r", 8)));
        int centerX;
        int centerY;
        String rawX = queryParam(query, "cx");
        String rawY = queryParam(query, "cy");
        if(rawX != null && rawY != null){
            centerX = parseAxis(rawX, 0);
            centerY = parseAxis(rawY, 0);
        }else if(Vars.player != null){
            centerX = Vars.player.tileX();
            centerY = Vars.player.tileY();
        }else{
            Team team = Vars.state != null && Vars.state.rules != null ? Vars.state.rules.defaultTeam : null;
            CoreBuild core = team != null ? team.core() : null;
            centerX = core != null ? core.tileX() : 0;
            centerY = core != null ? core.tileY() : 0;
        }

        int x1 = centerX - r, y1 = centerY - r, x2 = centerX + r, y2 = centerY + r;
        JsonValue root = obj();
        put(root, "centerX", num((long)centerX));
        put(root, "centerY", num((long)centerY));
        put(root, "radius", num((long)r));
        put(root, "x1", num((long)x1));
        put(root, "y1", num((long)y1));
        put(root, "x2", num((long)x2));
        put(root, "y2", num((long)y2));
        JsonValue tiles = arr();
        if(Vars.world != null){
            for(int y = y1; y <= y2; y++){
                for(int x = x1; x <= x2; x++){
                    Tile tile = Vars.world.tile(x, y);
                    if(tile == null) continue;
                    JsonValue t = obj();
                    put(t, "x", num((long)x));
                    put(t, "y", num((long)y));
                    Block shownBlock = tile.block();
                    if(tile.build instanceof ConstructBuild cb){
                        if(cb.current != null) shownBlock = cb.current;
                        put(t, "planned", bool(true));
                        put(t, "constructing", bool(!cb.activeDeconstruct));
                        put(t, "deconstructing", bool(cb.activeDeconstruct));
                        put(t, "progress", num(cb.progress));
                    }
                    put(t, "block", str(shownBlock != null ? shownBlock.name : "air"));
                    put(t, "rotatable", bool(shownBlock != null && shownBlock.rotate));
                    put(t, "floor", str(tile.floor() != null ? tile.floor().name : "?"));
                    put(t, "overlay", str(tile.overlay() != null ? tile.overlay().name : "?"));
                    Item ore = MapRenderer.oreAt(tile);
                    put(t, "ore", ore != null ? str(ore.name) : nil());
                    put(t, "team", str(tile.team() != null ? tile.team().name : "?"));
                    if(tile.build != null){
                        put(t, "rotation", num((long)tile.build.rotation));
                        put(t, "health", num(tile.build.health));
                        put(t, "maxHealth", num(tile.build.maxHealth));
                    }
                    tiles.addChild(t);
                }
            }
        }
        put(root, "tiles", tiles);
        return json(root);
    }

    private static int parseAxis(String raw, int fallback){
        try{
            return Integer.parseInt(raw.trim());
        }catch(NumberFormatException e){
            return fallback;
        }
    }

    private JsonValue unitJson(Unit unit){
        JsonValue out = obj();
        put(out, "id", num((long)unit.id));
        put(out, "type", str(unit.type != null ? unit.type.name : "?"));
        put(out, "team", str(unit.team != null ? unit.team.name : "?"));
        put(out, "x", num(unit.x));
        put(out, "y", num(unit.y));
        put(out, "tx", num((long)Mathf.floor(unit.x / Vars.tilesize)));
        put(out, "ty", num((long)Mathf.floor(unit.y / Vars.tilesize)));
        put(out, "rotation", num(unit.rotation));
        put(out, "health", num(unit.health));
        put(out, "maxHealth", num(unit.maxHealth));
        put(out, "dead", bool(unit.dead()));
        put(out, "shooting", bool(unit.isShooting()));
        put(out, "mining", bool(unit.mineTile != null));
        put(out, "plans", num((long)(unit.plans != null ? unit.plans.size : 0)));
        put(out, "spawnedByCore", bool(unit.spawnedByCore));
        put(out, "canBuild", bool(unit.canBuild()));
        put(out, "canMine", bool(unit.canMine()));
        return out;
    }

    private JsonValue itemsJson(ItemModule module){
        JsonValue out = obj();
        if(module == null || Vars.content == null) return out;
        for(Item item : Vars.content.items()){
            int amount = module.get(item);
            if(amount > 0) put(out, item.name, num((long)amount));
        }
        return out;
    }

    private static String safeMapName(GameState state){
        try{
            return state.map != null ? state.map.plainName() : "";
        }catch(Throwable ignored){
            return "";
        }
    }

    private static String stateName(GameState state){
        if(state.isMenu()) return "menu";
        if(state.isPaused()) return "paused";
        return "playing";
    }

    // ---- main-thread bot control ---------------------------------------------------------

    public void onUpdate(){
        if(!running) return;
        if(Vars.player == null || Vars.control == null){
            botControl = false;
            return;
        }
        if(botControl) ensureInputLock();

        Player player = Vars.player;
        Unit unit = player.unit();
        if(unit == null || unit.dead()){
            if(hasCommands()) clearCommandsOnMain();
            botControl = false;
            monitor(player);
            return;
        }

        boolean active = false;
        if(moveTarget != null) active |= driveMove(unit);
        if(mineTarget != null) active |= driveMine(unit);
        if(aimActive) active |= driveAim(player, unit);
        botControl = active;
        if(botControl) followCamera(unit);
        monitor(player);
    }

    /**
     * DesktopInput updates the camera inside the same !locked block as player movement.
     * The bridge's input lock therefore stops the camera from following while AI commands
     * are active even though the unit itself moves. Reproduce the normal follow behavior here.
     */
    private void followCamera(Unit unit){
        try{
            if(Core.camera == null || unit == null || unit.dead()) return;
            float speed = Core.settings.getBool("smoothcamera") ? 0.08f : 1f;
            Core.camera.position.lerpDelta(unit, speed);
        }catch(Throwable ignored){
        }
    }

    private void ensureInputLock(){
        try{
            if(Vars.control == null || Vars.control.input == null) return;
            Seq<Boolp> locks = Vars.control.input.inputLocks;
            if(locks != null && !locks.contains(inputLock, true)) locks.add(inputLock);
        }catch(Throwable ignored){
        }
    }

    private boolean hasCommands(){
        return moveTarget != null || mineTarget != null || aimActive;
    }

    private boolean driveMove(Unit unit){
        Vec2 target = moveTarget;
        if(target == null) return false;
        if(Mathf.dst(unit.x, unit.y, target.x, target.y) <= ARRIVE_DISTANCE){
            moveTarget = null;
            unit.movePref(Vec2.ZERO);
            if(unit.vel != null) unit.vel.scl(0.2f);
            JsonValue data = obj();
            put(data, "x", num(unit.x));
            put(data, "y", num(unit.y));
            pushEvent("move_arrived", data);
            return false;
        }
        Vec2 goal = target;
        try{
            if(Vars.controlPath != null){
                ControlPathfinder.PathfindResult result = Vars.controlPath.getPathPosition(unit, target);
                if(result != null && result.move && result.dest != null) goal = result.dest;
            }
        }catch(Throwable ignored){
        }
        Vec2 dir = new Vec2(goal.x - unit.x, goal.y - unit.y);
        if(dir.len2() > 0.01f){
            dir.nor().scl(unit.speed());
            unit.movePref(dir);
        }
        return true;
    }

    private boolean driveMine(Unit unit){
        Tile tile = mineTarget;
        if(tile == null) return false;
        if(Vars.world == null || Vars.world.tile(tile.x, tile.y) != tile || !unit.validMine(tile)){
            mineTarget = null;
            if(unit.mineTile == tile) unit.mineTile = null;
            JsonValue data = obj();
            put(data, "tx", num((long)tile.x));
            put(data, "ty", num((long)tile.y));
            pushEvent("mine_done", data);
            return false;
        }
        unit.mineTile = tile;
        return true;
    }

    private boolean driveAim(Player player, Unit unit){
        if(!aimActive) return false;
        float ax;
        float ay;
        if(shootTargetId >= 0){
            Unit target = Groups.unit.getByID(shootTargetId);
            if(target == null || target.dead() || !target.isValid() || target.team == player.team()){
                int lost = shootTargetId;
                shootTargetId = -1;
                aimActive = false;
                shooting = false;
                player.shooting = false;
                unit.controlWeapons(false, false);
                JsonValue data = obj();
                put(data, "targetId", num((long)lost));
                pushEvent("target_lost", data);
                return false;
            }
            ax = target.x;
            ay = target.y;
        }else if(shootAtPoint){
            ax = shootX;
            ay = shootY;
        }else{
            aimActive = false;
            shooting = false;
            player.shooting = false;
            unit.controlWeapons(false, false);
            return false;
        }

        unit.aim(ax, ay);
        // Non-rotating weapon mounts (for example the core units' forward weapons) fire along
        // the unit's facing direction. The input lock skips DesktopInput.updateMovement, which
        // normally turns the unit toward the mouse while shooting, so do it here as well.
        if(unit.type.faceTarget){
            unit.lookAt(ax, ay);
        }
        unit.controlWeapons(true, shooting);
        player.mouseX = ax;
        player.mouseY = ay;
        player.shooting = shooting;
        return true;
    }

    private void monitor(Player player){
        if(Vars.state == null || !Vars.state.isGame()) return;
        if(player.dead()){
            // At the start of a map the local player is briefly dead while waiting to spawn.
            // Only report a death after the player has actually been alive once.
            if(playerWasAlive && !playerDeadNotified){
                playerDeadNotified = true;
                JsonValue data = obj();
                put(data, "team", str(player.team().name));
                put(data, "wave", num((long)Vars.state.wave));
                pushEvent("player_dead", data);
            }
        }else{
            playerWasAlive = true;
            playerDeadNotified = false;
        }

        CoreBuild core = player.team().core();
        if(core != null && core.maxHealth > 0f){
            float fraction = core.health / core.maxHealth;
            if(fraction < 0.30f && !coreLowNotified){
                coreLowNotified = true;
                JsonValue data = obj();
                put(data, "team", str(core.team.name));
                put(data, "health", num(core.health));
                put(data, "maxHealth", num(core.maxHealth));
                put(data, "fraction", num(fraction));
                pushEvent("core_low", data);
            }else if(fraction > 0.50f){
                coreLowNotified = false;
            }
        }
    }

    private void addCoreHealth(JsonValue data, Team team){
        CoreBuild core = team != null ? team.core() : null;
        if(core != null){
            put(data, "coreHealth", num(core.health));
            put(data, "coreMaxHealth", num(core.maxHealth));
            put(data, "coreFraction", num(core.maxHealth > 0f ? core.health / core.maxHealth : 0f));
        }
    }

    private void setBotControl(boolean on){
        botControl = on;
        if(on) ensureInputLock();
    }

    private void clearCommandsNoGame(){
        moveTarget = null;
        mineTarget = null;
        aimActive = false;
        shooting = false;
        shootAtPoint = false;
        shootTargetId = -1;
        botControl = false;
    }

    private void clearCommandsOnMain(){
        clearCommandsNoGame();
        try{
            if(Vars.player != null){
                Vars.player.shooting = false;
                Unit unit = Vars.player.unit();
                if(unit != null){
                    unit.mineTile = null;
                    unit.controlWeapons(false, false);
                    if(unit.vel != null) unit.vel.scl(0.2f);
                }
            }
        }catch(Throwable ignored){
        }
    }

    private void stopShootingOnMain(){
        aimActive = false;
        shooting = false;
        shootAtPoint = false;
        shootTargetId = -1;
        try{
            if(Vars.player != null){
                Vars.player.shooting = false;
                Unit unit = Vars.player.unit();
                if(unit != null) unit.controlWeapons(false, false);
            }
        }catch(Throwable ignored){
        }
    }

    // ---- actions -------------------------------------------------------------------------

    private String executeAction(JsonValue args){
        String action = args != null ? args.getString("action", "") : "";
        JsonValue result = obj();
        put(result, "action", str(action));
        boolean ok = false;
        try{
            switch(action){
                case "move" -> ok = actMove(args, result);
                case "stop" -> {
                    clearCommandsOnMain();
                    put(result, "message", str("已停止移动、开火和采矿"));
                    ok = true;
                }
                case "shoot" -> ok = actShoot(args, result);
                case "mine" -> ok = actMine(args, result);
                case "place" -> ok = actPlace(args, result);
                case "break" -> ok = actBreak(args, result);
                case "pause_build" -> ok = actPauseBuild(args, result);
                case "resume_build" -> ok = actResumeBuild(args, result);
                case "cancel_build" -> ok = actCancelBuild(args, result);
                case "research" -> ok = actResearch(args, result);
                case "pause" -> ok = setPaused(true, result);
                case "resume" -> ok = setPaused(false, result);
                case "wave" -> ok = actWave(result);
                case "new_game" -> ok = actNewGame(args, result);
                default -> fail(result, "未知动作: " + action);
            }
        }catch(Throwable t){
            fail(result, message(t));
        }
        put(result, "ok", bool(ok));
        put(result, "state", snapshot());
        return json(result);
    }

    private boolean actMove(JsonValue args, JsonValue result){
        Unit unit = requireUnit(result);
        if(unit == null) return false;
        float[] pos = worldPos(args);
        if(pos == null){
            fail(result, "move 需要 x/y（世界坐标）或 tx/ty（地块坐标）");
            return false;
        }
        moveTarget = new Vec2(pos[0], pos[1]);
        if(mineTarget != null){
            mineTarget = null;
            unit.mineTile = null;
        }
        setBotControl(true);
        put(result, "message", str("正在移动到 (" + round(pos[0]) + ", " + round(pos[1]) + ")"));
        return true;
    }

    private boolean actShoot(JsonValue args, JsonValue result){
        if(!args.getBoolean("on", true)){
            stopShootingOnMain();
            put(result, "message", str("已停止开火"));
            return true;
        }
        Unit unit = requireUnit(result);
        if(unit == null) return false;
        if(!unit.type.hasWeapons()){
            fail(result, "当前单位 " + unit.type.name + " 没有武器，不能执行 shoot；建造/修复/搬运类单位不能开火");
            return false;
        }
        int targetId = args.getInt("target", -1);
        if(targetId >= 0){
            Unit target = Groups.unit.getByID(targetId);
            if(target == null || target.dead() || !target.isValid()){
                fail(result, "目标不存在或已死亡: " + targetId);
                return false;
            }
            if(target.team == Vars.player.team()){
                fail(result, "目标是己方单位，不自动攻击");
                return false;
            }
            shootTargetId = targetId;
            shootAtPoint = false;
            aimActive = true;
            shooting = true;
            setBotControl(true);
            put(result, "message", str("正在瞄准并攻击单位 " + targetId));
            return true;
        }
        float[] pos = worldPos(args);
        if(pos == null){
            fail(result, "shoot 需要 target（单位 id）或 x/y（世界坐标）或 tx/ty（地块坐标）");
            return false;
        }
        shootTargetId = -1;
        shootAtPoint = true;
        shootX = pos[0];
        shootY = pos[1];
        aimActive = true;
        shooting = true;
        setBotControl(true);
        put(result, "message", str("正在瞄准并攻击 (" + round(pos[0]) + ", " + round(pos[1]) + ")"));
        return true;
    }

    private boolean actMine(JsonValue args, JsonValue result){
        Unit unit = requireUnit(result);
        if(unit == null) return false;
        int[] tilePos = tilePos(args);
        if(tilePos == null){
            fail(result, "mine 需要 tx/ty（地块坐标）");
            return false;
        }
        if(Vars.world == null){
            fail(result, "当前没有载入地图");
            return false;
        }
        Tile tile = Vars.world.tile(tilePos[0], tilePos[1]);
        if(tile == null){
            fail(result, "地块超出地图: " + tilePos[0] + "," + tilePos[1]);
            return false;
        }
        if(!unit.validMine(tile)){
            fail(result, "这个地块现在不能采（距离、地形或单位能力不满足）");
            return false;
        }
        mineTarget = tile;
        unit.mineTile = tile;
        setBotControl(true);
        put(result, "message", str("正在开采地块 (" + tilePos[0] + ", " + tilePos[1] + ")"));
        return true;
    }

    private boolean actPlace(JsonValue args, JsonValue result){
        Unit unit = requireUnit(result);
        if(unit == null) return false;
        Player player = Vars.player;
        Team team = player.team();
        String blockName = args.getString("block", "");
        Block block = blockName.isEmpty() ? null : Vars.content.block(blockName);
        if(block == null){
            fail(result, "找不到方块: " + blockName);
            return false;
        }
        String blockError = placeBlockError(block);
        if(blockError != null){
            fail(result, blockError);
            return false;
        }
        int[] tilePos = tilePos(args);
        if(tilePos == null){
            fail(result, "place 需要 tx/ty（地块坐标）");
            return false;
        }
        int rotation = Math.floorMod(args.getInt("rotation", 0), 4);
        if(Vars.world == null){
            fail(result, "当前没有载入地图");
            return false;
        }
        if(!Build.validPlace(block, team, tilePos[0], tilePos[1], rotation)){
            fail(result, "这个位置现在不能放 " + block.name + "（已有建筑、地形、核心范围或单位阻挡）");
            return false;
        }
        boolean instant = args.getBoolean("instant", false);
        if(instant){
            Tile tile = Vars.world.tile(tilePos[0], tilePos[1]);
            if(tile == null){
                fail(result, "地块不存在");
                return false;
            }
            pausedBuilds.remove(buildPlanId(tilePos[0], tilePos[1]));
            Call.constructFinish(tile, block, unit, (byte)block.planRotation(rotation), team, null);
            put(result, "message", str("已瞬间放置 " + block.name + " 于 (" + tilePos[0] + ", " + tilePos[1] + ")"));
        }else{
            if(!unit.canBuild()){
                fail(result, "当前玩家单位不能建造（不是建造单位或建造速度为 0）");
                return false;
            }
            BuildPlan plan = new BuildPlan(tilePos[0], tilePos[1], rotation, block);
            float buildRange = Vars.state != null && Vars.state.rules != null && Vars.state.rules.infiniteResources
                ? Float.MAX_VALUE : unit.type.buildRange;
            if(buildRange <= 0f){
                fail(result, "当前规则/单位没有可用的建造范围");
                return false;
            }
            if(!unit.within(plan, buildRange)){
                fail(result, "目标超出玩家单位的建造范围（buildRange=" + Math.round(unit.type.buildRange) + "）。请先用 move 靠近，再 place。");
                return false;
            }
            // Stop current movement/mining/shooting first. The actual build starts from the
            // unit's BuildPlan queue: BuilderComp calls Call.beginPlace when the unit is in range
            // and has the required resources. Calling Call.beginPlace directly only creates a
            // ConstructBuild and leaves the unit with no plan.
            clearCommandsOnMain();
            pausedBuilds.remove(buildPlanId(tilePos[0], tilePos[1]));
            block.onNewPlan(plan);
            unit.addBuild(plan);
            unit.updateBuilding(true);
            try{
                if(Vars.control != null && Vars.control.input != null){
                    Vars.control.input.isBuilding = true;
                }
            }catch(Throwable ignored){
            }
            put(result, "message", str("已把 " + block.name + " 加入建造队列，位置 (" + tilePos[0] + ", " + tilePos[1] + ")。单位会在建造范围内开始施工。"));
        }
        return true;
    }

    private boolean actCancelBuild(JsonValue args, JsonValue result){
        Unit unit = requireUnit(result);
        if(unit == null) return false;
        String id = args.getString("id", "");
        int[] pos = parseBuildPlanId(id);
        if(pos == null) pos = tilePos(args);
        if(pos == null){
            fail(result, "cancel_build 需要 id（build-<tx>-<ty>）或 tx/ty");
            return false;
        }
        if(Vars.world == null){
            fail(result, "当前没有载入地图");
            return false;
        }
        String key = buildPlanId(pos[0], pos[1]);
        BuildPlan active = findActivePlan(unit, key, null);
        BuildPlan paused = pausedBuilds.get(key);
        Tile tile = Vars.world.tile(pos[0], pos[1]);
        ConstructBuild cb = tile != null && tile.build instanceof ConstructBuild c && !c.activeDeconstruct ? c : null;
        if(active == null && paused == null && cb == null){
            fail(result, "找不到可取消的建造计划或半成品: " + key);
            return false;
        }
        if(active != null) removeActivePlan(unit, active);
        pausedBuilds.remove(key);
        Block block = active != null ? active.block : (paused != null ? paused.block : null);
        if(block == null && cb != null) block = cb.current;
        boolean removedHalf = false;
        if(cb != null && block != null && tile != null && cb.current == block){
            Call.deconstructFinish(tile, block, unit);
            removedHalf = true;
        }
        String name = block != null ? block.name : "?";
        put(result, "message", str("已取消建造 " + name + " 于 (" + pos[0] + ", " + pos[1] + ")"
            + (removedHalf ? "；半成品已移除（已投入材料不退回）" : "")
            + (cb != null && block != null && cb.current != block ? "；该格半成品与计划不一致，未动半成品" : "")
            + "。"));
        return true;
    }

    private boolean actResearch(JsonValue args, JsonValue result){
        if(Vars.state == null || !Vars.state.isCampaign()){
            fail(result, "当前不是战役，科技不需要研究；非战役地图按建造栏解锁");
            return false;
        }
        if(Vars.net != null && Vars.net.active()){
            fail(result, "多人联机时研究由主机/服务器管理，桥接不代为研究");
            return false;
        }
        String name = args.getString("name", args.getString("block", args.getString("tech", ""))).trim();
        if(name.isEmpty()){
            fail(result, "research 需要 name（方块/科技 id）");
            return false;
        }
        TechNode tree = currentTechTree();
        if(tree == null){
            fail(result, "当前没有可用科技树");
            return false;
        }
        TechNode node = findTechNode(tree, name);
        if(node == null || node.content == null){
            fail(result, "当前科技树找不到: " + name);
            return false;
        }
        Team team = Vars.player.team();
        if(node.content.unlockedHost()){
            put(result, "name", str(node.content.name));
            put(result, "message", str("科技已经解锁: " + node.content.name));
            return true;
        }
        if(!canResearchNow(node)){
            fail(result, "前置科技或科技树目标尚未完成，暂时不能研究 " + node.content.name);
            return false;
        }

        CoreBuild core = team.core();
        int total = node.requirements != null ? node.requirements.length : 0;
        boolean hasAll = true;
        JsonValue missing = arr();
        for(int i = 0; i < total; i++){
            ItemStack req = node.requirements[i];
            ItemStack done = node.finishedRequirements != null && i < node.finishedRequirements.length ? node.finishedRequirements[i] : null;
            int remaining = Math.max(0, req.amount - (done != null ? done.amount : 0));
            int have = core != null && core.items != null ? core.items.get(req.item) : 0;
            if(remaining > have){
                JsonValue m = obj();
                put(m, "item", str(req.item.name));
                put(m, "need", num((long)remaining));
                put(m, "have", num((long)have));
                missing.addChild(m);
                hasAll = false;
            }
        }
        if(!hasAll){
            fail(result, "研究材料不足（未消耗材料）；请先补充 missing 中的物品");
            put(result, "missing", missing);
            return false;
        }
        if(core != null && core.items != null){
            for(int i = 0; i < total; i++){
                ItemStack req = node.requirements[i];
                ItemStack done = node.finishedRequirements != null && i < node.finishedRequirements.length ? node.finishedRequirements[i] : null;
                int remaining = Math.max(0, req.amount - (done != null ? done.amount : 0));
                if(remaining > 0){
                    core.items.remove(req.item, remaining);
                    if(done != null) done.amount = req.amount;
                }
            }
        }

        node.content.unlock();
        TechNode parent = node.parent;
        while(parent != null){
            if(parent.content != null) parent.content.unlock();
            parent = parent.parent;
        }
        node.save();
        Events.fire(new ResearchEvent(node.content));
        put(result, "name", str(node.content.name));
        put(result, "unlocked", bool(true));
        put(result, "message", str("已研究并解锁 " + node.content.name + "（消耗核心材料）"));
        return true;
    }

    private boolean actPauseBuild(JsonValue args, JsonValue result){
        Unit unit = requireUnit(result);
        if(unit == null) return false;
        String id = args.getString("id", "");
        int[] pos = parseBuildPlanId(id);
        if(pos == null) pos = tilePos(args);
        boolean targeted = !id.isEmpty() || pos != null;

        if(!targeted){
            int count = 0;
            if(unit.plans != null){
                Iterator<BuildPlan> it = unit.plans.iterator();
                while(it.hasNext()){
                    BuildPlan plan = it.next();
                    if(plan == null || plan.breaking || plan.block == null) continue;
                    it.remove();
                    pausedBuilds.put(buildPlanId(plan), plan);
                    count++;
                }
            }
            if(count == 0){
                fail(result, "当前没有可暂停的建造计划");
                return false;
            }
            put(result, "message", str("已暂停 " + count + " 个建造计划；它们已移出 unit.plans，半成品和进度保留。用 resume_build 按 id 或 tx,ty 恢复。"));
            return true;
        }

        if(pos == null){
            fail(result, "pause_build 的 id 无法解析；需要 build-<tx>-<ty> 或 tx/ty");
            return false;
        }
        String key = buildPlanId(pos[0], pos[1]);
        BuildPlan active = findActivePlan(unit, key, null);
        if(active == null){
            if(pausedBuilds.containsKey(key)){
                put(result, "message", str("该建造计划已经处于暂停状态: " + key));
                return true;
            }
            fail(result, "找不到可暂停的建造计划: " + key);
            return false;
        }
        removeActivePlan(unit, active);
        pausedBuilds.put(key, active);
        put(result, "message", str("已暂停建造 " + (active.block != null ? active.block.name : "?") + " 于 (" + pos[0] + ", " + pos[1] + ")；计划已移出 unit.plans，半成品保留。"));
        return true;
    }

    private boolean actResumeBuild(JsonValue args, JsonValue result){
        Unit unit = requireUnit(result);
        if(unit == null) return false;
        String id = args.getString("id", "");
        int[] pos = parseBuildPlanId(id);
        if(pos == null) pos = tilePos(args);
        if(pos == null){
            fail(result, "resume_build 需要 id（build-<tx>-<ty>）或 tx/ty");
            return false;
        }
        String key = buildPlanId(pos[0], pos[1]);
        BuildPlan active = findActivePlan(unit, key, null);
        if(active != null){
            put(result, "message", str("该计划已经在建造队列中: " + key));
            return true;
        }

        boolean hadPaused = pausedBuilds.containsKey(key);
        prunePausedBuilds();
        BuildPlan plan = pausedBuilds.get(key);
        if(plan == null && hadPaused){
            fail(result, "暂停计划已失效或已经建好: " + key);
            return false;
        }
        Tile tile = Vars.world != null ? Vars.world.tile(pos[0], pos[1]) : null;
        boolean recovered = false;
        if(plan == null){
            if(tile != null && tile.build != null && !(tile.build instanceof ConstructBuild)){
                fail(result, "该地块已经建成或不是半成品: " + key);
                return false;
            }
            plan = planFromConstruct(tile);
            if(plan == null){
                fail(result, "找不到暂停中的建造计划或半成品建筑: " + key);
                return false;
            }
            recovered = true;
        }
        if(plan.block == null){
            fail(result, "计划缺少目标方块: " + key);
            return false;
        }
        String blockError = placeBlockError(plan.block);
        if(blockError != null){
            fail(result, blockError);
            return false;
        }
        if(!unit.canBuild()){
            fail(result, "当前玩家单位不能建造（不是建造单位或建造速度为 0）");
            return false;
        }
        if(tile == null){
            fail(result, "地块不存在");
            return false;
        }
        if(tile.build instanceof ConstructBuild cb){
            if(cb.activeDeconstruct || cb.current != plan.block){
                fail(result, "该地块的半成品与暂停计划不一致");
                return false;
            }
        }else if(tile.build != null){
            fail(result, "该地块已经被其它建筑占用");
            return false;
        }else if(!Build.validPlace(plan.block, Vars.player.team(), plan.x, plan.y, plan.rotation)){
            fail(result, "这个位置现在不能继续建造 " + plan.block.name);
            return false;
        }
        if(!unit.within(plan, buildRangeFor(unit))){
            fail(result, "目标超出玩家单位的建造范围（buildRange=" + Math.round(unit.type.buildRange) + "）。请先用 move 靠近，再 resume_build。");
            return false;
        }

        clearCommandsOnMain();
        if(recovered){
            plan.block.onNewPlan(plan);
        }
        unit.addBuild(plan, false);
        unit.updateBuilding(true);
        try{
            if(Vars.control != null && Vars.control.input != null){
                Vars.control.input.isBuilding = true;
            }
        }catch(Throwable ignored){
        }
        pausedBuilds.remove(key);
        put(result, "message", str("已恢复建造 " + plan.block.name + " 于 (" + pos[0] + ", " + pos[1] + ")，并放到建造队列最前。"));
        return true;
    }

    private String placeBlockError(Block block){
        if(Vars.state == null || Vars.state.rules == null){
            return "当前不在游戏中";
        }
        if(block == null || block.isAir() || block == mindustry.content.Blocks.air){
            return "不支持的方块：不能放置空气/空方块";
        }
        if(block instanceof ConstructBlock){
            return "方块 " + block.name + " 是施工/内部方块，不能直接作为建筑放置";
        }
        // Match the player's build menu: internal/placeholder blocks (build1, build2, editor-only
        // or logic-only blocks) are not in the right-hand build bar and must never be placeable
        // through this action.
        if(!block.placeablePlayer || block.category == null){
            return "方块 " + block.name + " 不是玩家建造栏中的合法方块（内部/占位方块，不能在 place 中创建）";
        }
        if(!block.isVisible()){
            return "方块 " + block.name + " 当前不在玩家建造栏中（隐藏或被禁用）";
        }
        if(!block.environmentBuildable() || !block.supportsEnv(Vars.state.rules.env)){
            return "方块 " + block.name + " 不适用于当前星球/环境";
        }
        if(!block.unlockedNowHost()){
            return "方块 " + block.name + " 尚未解锁，不能放置；请先在战役科技树中研究。";
        }
        if(!block.isPlaceable()){
            return "方块 " + block.name + " 当前不可放置（被禁用或环境不支持）";
        }
        return null;
    }

    private boolean actBreak(JsonValue args, JsonValue result){
        Unit unit = requireUnit(result);
        if(unit == null) return false;
        Team team = Vars.player.team();
        int[] tilePos = tilePos(args);
        if(tilePos == null){
            fail(result, "break 需要 tx/ty（地块坐标）");
            return false;
        }
        if(Vars.world == null){
            fail(result, "当前没有载入地图");
            return false;
        }
        if(!Build.validBreak(team, tilePos[0], tilePos[1])){
            fail(result, "这个地块现在不能拆除");
            return false;
        }
        boolean instant = args.getBoolean("instant", false);
        Tile tile = Vars.world.tile(tilePos[0], tilePos[1]);
        if(tile == null){
            fail(result, "地块不存在");
            return false;
        }
        Tile target = tile.build != null ? tile.build.tile : tile;
        if(target == null){
            fail(result, "找不到可拆除的目标");
            return false;
        }
        pausedBuilds.remove(buildPlanId(tilePos[0], tilePos[1]));
        pausedBuilds.remove(buildPlanId(target.x, target.y));
        if(instant){
            Call.deconstructFinish(target, target.block(), unit);
            put(result, "message", str("已瞬间拆除 (" + tilePos[0] + ", " + tilePos[1] + ")"));
        }else{
            if(!unit.canBuild()){
                fail(result, "当前玩家单位不能建造（不是建造单位或建造速度为 0）");
                return false;
            }
            BuildPlan plan = new BuildPlan(target.x, target.y);
            if(!unit.within(plan, buildRangeFor(unit))){
                fail(result, "目标超出玩家单位的建造范围（buildRange=" + Math.round(unit.type.buildRange) + "）。请先用 move 靠近，再 break。");
                return false;
            }
            clearCommandsOnMain();
            unit.addBuild(plan);
            unit.updateBuilding(true);
            try{
                if(Vars.control != null && Vars.control.input != null){
                    Vars.control.input.isBuilding = true;
                }
            }catch(Throwable ignored){
            }
            put(result, "message", str("已把拆除 " + target.block().name + " 加入拆除队列，位置 (" + target.x + ", " + target.y + ")。单位会在范围内开始拆除。"));
        }
        return true;
    }

    private boolean setPaused(boolean paused, JsonValue result){
        if(Vars.state == null || !Vars.state.isGame()){
            fail(result, "现在不在游戏里");
            return false;
        }
        if(Vars.net != null && Vars.net.active()){
            fail(result, "多人联机时暂停由主机/服务器控制，桥接不直接改暂停状态");
            return false;
        }
        if(paused && Vars.state.rules != null && Vars.state.rules.pauseDisabled){
            fail(result, "当前规则禁止暂停（pauseDisabled）");
            return false;
        }
        Vars.state.set(paused ? GameState.State.paused : GameState.State.playing);
        put(result, "message", str(paused ? "游戏已暂停" : "游戏已继续"));
        return true;
    }

    private boolean actWave(JsonValue result){
        if(Vars.state == null || !Vars.state.isGame() || Vars.logic == null){
            fail(result, "现在不在游戏里");
            return false;
        }
        Vars.logic.runWave();
        put(result, "message", str("已触发下一波，当前波次 " + Vars.state.wave));
        return true;
    }

    private boolean actNewGame(JsonValue args, JsonValue result){
        if(Vars.control == null){
            fail(result, "当前环境没有 Control（headless 服务端不支持开新局）");
            return false;
        }
        if(Vars.net != null && Vars.net.active()){
            fail(result, "多人联机时不开新局，请先在本地单机/主机里操作");
            return false;
        }
        String mapName = args.getString("map", "");
        Map map = findMap(mapName);
        if(map == null){
            fail(result, "找不到地图: " + mapName + "（先 md_maps 看可用地图）");
            return false;
        }
        String modeName = args.getString("mode", "survival");
        Gamemode mode;
        try{
            mode = Gamemode.valueOf(modeName);
        }catch(Throwable t){
            fail(result, "未知模式: " + modeName);
            return false;
        }
        if(mode != Gamemode.survival && mode != Gamemode.sandbox && mode != Gamemode.attack){
            fail(result, "第一版只支持 survival / sandbox / attack 模式");
            return false;
        }
        if(!mode.valid(map)){
            fail(result, "模式 " + mode.name() + " 不适用于地图 " + map.plainName());
            return false;
        }
        clearCommandsOnMain();
        Rules rules = map.applyRules(mode);
        Vars.control.playMap(map, rules);
        put(result, "message", str("正在开始新局: " + map.plainName() + " (" + mode.name() + ")"));
        return true;
    }

    private Unit requireUnit(JsonValue result){
        if(Vars.player == null){
            fail(result, "当前没有本地玩家（可能在主菜单）");
            return null;
        }
        Unit unit = Vars.player.unit();
        if(unit == null || unit.dead()){
            fail(result, "当前没有可控的玩家单位");
            return null;
        }
        return unit;
    }

    private static void fail(JsonValue result, String message){
        put(result, "error", str(message));
    }

    private float[] worldPos(JsonValue args){
        if(args.has("x") && args.has("y")){
            float x = args.getFloat("x", Float.NaN);
            float y = args.getFloat("y", Float.NaN);
            if(Float.isFinite(x) && Float.isFinite(y)) return new float[]{x, y};
        }
        if(args.has("tx") && args.has("ty")){
            int tx = args.getInt("tx", Integer.MIN_VALUE);
            int ty = args.getInt("ty", Integer.MIN_VALUE);
            if(tx != Integer.MIN_VALUE && ty != Integer.MIN_VALUE){
                return new float[]{
                    tx * Vars.tilesize + Vars.tilesize / 2f,
                    ty * Vars.tilesize + Vars.tilesize / 2f
                };
            }
        }
        return null;
    }

    private int[] tilePos(JsonValue args){
        int tx = Integer.MIN_VALUE;
        int ty = Integer.MIN_VALUE;
        if(args.has("tx")) tx = args.getInt("tx", Integer.MIN_VALUE);
        if(args.has("ty")) ty = args.getInt("ty", Integer.MIN_VALUE);
        if((tx == Integer.MIN_VALUE || ty == Integer.MIN_VALUE) && args.has("x") && args.has("y")){
            float x = args.getFloat("x", Float.NaN);
            float y = args.getFloat("y", Float.NaN);
            if(Float.isFinite(x) && Float.isFinite(y)){
                tx = Mathf.floor(x / Vars.tilesize);
                ty = Mathf.floor(y / Vars.tilesize);
            }
        }
        if(tx == Integer.MIN_VALUE || ty == Integer.MIN_VALUE) return null;
        return new int[]{tx, ty};
    }

    private Map findMap(String name){
        if(Vars.maps == null) return null;
        if(name == null || name.trim().isEmpty()) return null;
        String wanted = name.trim();
        for(Map map : Vars.maps.all()){
            if(map == null) continue;
            if(map.plainName().equalsIgnoreCase(wanted) || map.name().equalsIgnoreCase(wanted)) return map;
        }
        return null;
    }

    // ---- JSON helpers --------------------------------------------------------------------

    private static JsonValue obj(){
        return new JsonValue(JsonValue.ValueType.object);
    }

    private static JsonValue arr(){
        return new JsonValue(JsonValue.ValueType.array);
    }

    private static JsonValue str(String value){
        return new JsonValue(value == null ? "" : value);
    }

    private static JsonValue num(double value){
        return new JsonValue(Double.isFinite(value) ? value : 0.0);
    }

    private static JsonValue num(long value){
        return new JsonValue(value);
    }

    private static JsonValue bool(boolean value){
        return new JsonValue(value);
    }

    private static JsonValue nil(){
        return new JsonValue(JsonValue.ValueType.nullValue);
    }

    private static void put(JsonValue object, String name, JsonValue value){
        object.addChild(name, value);
    }

    private static String json(JsonValue value){
        return value.toJson(JsonWriter.OutputType.json);
    }

    private static String message(Throwable t){
        String msg = t.getMessage();
        return msg == null || msg.isEmpty() ? t.getClass().getSimpleName() : msg;
    }

    private static float seconds(float ticks){
        return Math.round(ticks / 60f * 100f) / 100f;
    }

    private static float round(float value){
        return Math.round(value * 10f) / 10f;
    }
}
