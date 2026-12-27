package net.toxiss.autowelcome;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class AutoWelcomeClient implements ClientModInitializer {
	static final Logger LOG = LoggerFactory.getLogger("autowelcome");

	private final JoinDetector detector = new JoinDetector();
	private Settings settings;
	private Set<String> welcomed;

	@Override
	public void onInitializeClient() {
		settings = Settings.load();
		welcomed = Settings.loadWelcomed();

		// GAME = server/plugin messages only. Signed player chat never arrives here.
		ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
			if (!overlay) onMessage(message.getString());
		});

		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> detector.reset());

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
				ClientCommands.literal("autowelcome")
						.executes(ctx -> {
							ctx.getSource().sendFeedback(status());
							return 1;
						})
						.then(ClientCommands.literal("on").executes(ctx -> {
							settings.enabled = true;
							settings.save();
							ctx.getSource().sendFeedback(status());
							return 1;
						}))
						.then(ClientCommands.literal("off").executes(ctx -> {
							settings.enabled = false;
							settings.save();
							ctx.getSource().sendFeedback(status());
							return 1;
						}))
						.then(ClientCommands.literal("reload").executes(ctx -> {
							settings = Settings.load();
							ctx.getSource().sendFeedback(status());
							return 1;
						}))));
	}

	private Component status() {
		return Component.literal("[AutoWelcome] " + (settings.enabled ? "ON" : "OFF"));
	}

	private void onMessage(String text) {
		if (settings.debug) LOG.info("Server message: {}", text.replace("\n", "\\n"));

		Minecraft client = Minecraft.getInstance();
		ServerData server = client.getCurrentServer();
		if (server == null || !settings.allows(server.ip)) return;

		detector.accept(text).ifPresent(name -> welcome(client, server.ip, name));
	}

	private void welcome(Minecraft client, String address, String name) {
		if (!settings.enabled || client.player == null) return;
		if (name.equalsIgnoreCase(client.player.getGameProfile().name())) return;

		String key = address.toLowerCase(Locale.ROOT) + " " + name.toLowerCase(Locale.ROOT);
		if (!welcomed.add(key)) return; // already welcomed, even in an earlier session

		double min = Math.max(0, settings.minDelaySeconds);
		double max = Math.max(min, settings.maxDelaySeconds);
		long delay = (long) ((min + Math.random() * (max - min)) * 1000);
		var connection = client.getConnection();

		CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS, client).execute(() -> {
			// Cancel if you left the server or turned the mod off while waiting.
			if (!settings.enabled || connection == null || client.getConnection() != connection) {
				welcomed.remove(key);
				return;
			}
			connection.sendCommand("welcome " + name); // no leading slash
			Settings.remember(key);
			LOG.info("Welcomed {}", name);
		});
	}
}
