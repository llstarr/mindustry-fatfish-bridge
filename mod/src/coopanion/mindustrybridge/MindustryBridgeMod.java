package coopanion.mindustrybridge;

import arc.Events;
import arc.util.Log;
import mindustry.Vars;
import mindustry.game.EventType.GameOverEvent;
import mindustry.game.EventType.StateChangeEvent;
import mindustry.game.EventType.Trigger;
import mindustry.game.EventType.WaveEvent;
import mindustry.game.EventType.WorldLoadEvent;
import mindustry.mod.Mod;

/**
 * Mindustry Bridge: a tiny Java mod that exposes a localhost JSON API for Coopanion's
 * Mindustry World extension. All game state is read and changed on the game thread; the
 * HTTP server only hands work to that thread.
 */
public class MindustryBridgeMod extends Mod{
    private BridgeServer bridge;

    @Override
    public void init(){
        bridge = new BridgeServer();
        try{
            bridge.start();
        }catch(Throwable t){
            Log.err("[mindustry-bridge] failed to start HTTP bridge", t);
            return;
        }

        Events.run(Trigger.update, bridge::onUpdate);
        Events.on(WaveEvent.class, e -> bridge.onWave());
        Events.on(GameOverEvent.class, e -> bridge.onGameOver(e.winner));
        Events.on(StateChangeEvent.class, e -> bridge.onStateChange(e.from, e.to));
        Events.on(WorldLoadEvent.class, e -> bridge.onWorldLoad());

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if(bridge != null) bridge.stop();
        }, "mindustry-bridge-shutdown"));
    }
}
