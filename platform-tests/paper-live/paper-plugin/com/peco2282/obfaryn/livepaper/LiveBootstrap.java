package com.peco2282.obfaryn.livepaper;

import com.mojang.brigadier.Command;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;

/** Runs before the plugin exists, in Paper's bootstrap phase, and registers a Brigadier command. */
public final class LiveBootstrap implements PluginBootstrap {
  @Override public void bootstrap(BootstrapContext context) {
    context.getLogger().info("OBFPROBE bootstrap ran");
    context.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
      event.registrar().register(Commands.literal("obfbrig").executes(ctx -> {
        context.getLogger().info("OBFPROBE brigadier command ran value=" + Secrets.arithmetic(3, 5));
        return Command.SINGLE_SUCCESS;
      }).build()));
  }
}
