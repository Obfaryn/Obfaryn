package com.peco2282.obfaryn.livepaper;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class LivePaperPlugin extends JavaPlugin {
  @Override public void onEnable() {
    getServer().getPluginManager().registerEvents(new LiveListener(this), this);
    mark("paper-plugin enabled secret=" + Secrets.secret() + " arithmetic=" + Secrets.arithmetic(6, 7));
    Bukkit.getScheduler().runTask(this, () -> mark("scheduler task ran"));
  }

  void mark(String text) { getLogger().info("OBFPROBE " + text); }
}
