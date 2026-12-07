package com.peco2282.obfaryn.livepaper;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;

final class LiveListener implements Listener {
  private final LivePaperPlugin plugin;
  LiveListener(LivePaperPlugin plugin) { this.plugin = plugin; }

  @EventHandler public void onServerLoad(ServerLoadEvent event) {
    plugin.mark("listener received ServerLoadEvent type=" + event.getType());
  }
}
