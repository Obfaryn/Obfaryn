package com.peco2282.obfaryn.live;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;

final class LiveCommand implements CommandExecutor {
  private final LivePlugin plugin;
  LiveCommand(LivePlugin plugin) { this.plugin = plugin; }

  @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
    plugin.mark("command executor ran label=" + label);
    return true;
  }
}
