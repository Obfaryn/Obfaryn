package com.peco2282.obfaryn.live;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/** Live-server probe: every marker is a log line the verification script looks for. */
public final class LivePlugin extends JavaPlugin {
  @Override public void onEnable() {
    saveDefaultConfig();
    getServer().getPluginManager().registerEvents(new LiveListener(this), this);
    getCommand("obfprobe").setExecutor(new LiveCommand(this));
    getLogger().info("OBFPROBE enabled secret=" + Secrets.secret() + " arithmetic=" + Secrets.arithmetic(6, 7));
    getLogger().info("OBFPROBE config message=" + getConfig().getString("message"));
    Bukkit.getScheduler().runTask(this, () -> getLogger().info("OBFPROBE scheduler task ran"));
  }

  void mark(String text) { getLogger().info("OBFPROBE " + text); }
}
