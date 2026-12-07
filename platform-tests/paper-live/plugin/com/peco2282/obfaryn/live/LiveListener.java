package com.peco2282.obfaryn.live;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;

/** ServerLoadEvent fires once the server has finished starting, so no player is needed. */
final class LiveListener implements Listener {
  private final LivePlugin plugin;
  LiveListener(LivePlugin plugin) { this.plugin = plugin; }

  @EventHandler public void onServerLoad(ServerLoadEvent event) {
    plugin.mark("listener received ServerLoadEvent type=" + event.getType());
  }
}
