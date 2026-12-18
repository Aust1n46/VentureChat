package venture.Aust1n46.chat.initiators.application;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.slf4j.Logger;

import com.google.inject.Inject;
import com.google.inject.Guice;
import com.google.inject.Injector;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent.ForwardResult;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;

import net.md_5.bungee.config.Configuration;
import net.md_5.bungee.config.ConfigurationProvider;
import net.md_5.bungee.config.YamlConfiguration;
import venture.Aust1n46.chat.controllers.ProxyController;
import venture.Aust1n46.chat.controllers.ProxyFlatFileController;
import venture.Aust1n46.chat.model.VentureChatProxyServer;
import venture.Aust1n46.chat.model.VentureChatProxySource;
import venture.Aust1n46.chat.utilities.FormatUtils;

/**
 * VentureChat Minecraft plugin for Velocity.
 *
 * @author Aust1n46
 */
public class VentureChatVelocity implements VentureChatProxySource {
	private final ProxyServer proxyServer;
	private final ChannelIdentifier channelIdentifier = MinecraftChannelIdentifier.create(ProxyController.PLUGIN_MESSAGING_CHANNEL_NAMESPACE,
			ProxyController.PLUGIN_MESSAGING_CHANNEL_NAME);
	private final Logger logger;

	@Inject
	private ProxyFlatFileController proxyFlatFileController;
	@Inject
	private ProxyController proxy;

	@DataDirectory
	private Path dataPath;
	private File velocityPlayerDataDirectory;

	private static Configuration velocityConfig;

	@Inject
	public VentureChatVelocity(ProxyServer server, Logger logger, @DataDirectory Path dataPath) {
		this.proxyServer = server;
		this.logger = logger;
		this.dataPath = dataPath;
		final Injector injector = Guice.createInjector(new com.google.inject.AbstractModule() {
			@Override
			protected void configure() {
				bind(VentureChatVelocity.class).toInstance(VentureChatVelocity.this);
				bind(ProxyServer.class).toInstance(server);
				bind(Logger.class).toInstance(logger);
			}
		});
		injector.injectMembers(this);
	}

	public static Configuration getVelocityConfig() {
		return velocityConfig;
	}

	@Subscribe
	public void onInitialize(ProxyInitializeEvent event) {
		proxyServer.getChannelRegistrar().register(channelIdentifier);

		File dataFolder = dataPath.toFile();
		if (!dataFolder.exists()) {
			dataFolder.mkdir();
		}
		File config = new File(dataFolder, "velocityconfig.yml");
		try {
			if (!config.exists()) {
				Files.copy(getClass().getClassLoader().getResourceAsStream("velocityconfig.yml"), config.toPath());
			}
			velocityConfig = ConfigurationProvider.getProvider(YamlConfiguration.class).load(new File(dataFolder, "velocityconfig.yml"));
		} catch (Exception e) {
			e.printStackTrace();
		}

		velocityPlayerDataDirectory = new File(dataPath.toAbsolutePath().toString() + "/PlayerData");
		proxyFlatFileController.loadProxyPlayerData(velocityPlayerDataDirectory, this);
	}

	@Subscribe
	public void onShutdown(ProxyShutdownEvent event) {
		proxyFlatFileController.saveProxyPlayerData(velocityPlayerDataDirectory, this);
	}

	@Subscribe
	public void onPlayerJoin(ServerPostConnectEvent event) {
		updatePlayerNames();
	}

	@Subscribe
	public void onPlayerQuit(DisconnectEvent event) {
		// Delay sending plugin message to make sure disconnecting player is truly
		// disconnected.
		proxyServer.getScheduler().buildTask(this, () -> {
			updatePlayerNames();
		}).delay(1, TimeUnit.SECONDS).schedule();
	}

	private void updatePlayerNames() {
		try {
			ByteArrayOutputStream outstream = new ByteArrayOutputStream();
			DataOutputStream out = new DataOutputStream(outstream);
			out.writeUTF("PlayerNames");
			out.writeInt(proxyServer.getPlayerCount());
			for (Player player : proxyServer.getAllPlayers()) {
				out.writeUTF(player.getUsername());
			}
			getServers().forEach(send -> {
				if (!send.isEmpty()) {
					sendPluginMessage(send.getName(), outstream.toByteArray());
				}
			});
		} catch (IllegalStateException e) {
			sendConsoleMessage("Velocity being finicky with DisconnectEvent.");
		} catch (IOException e) {
			e.printStackTrace();
		}
	}

	@Subscribe
	public void onPluginMessage(PluginMessageEvent event) {
		String channelIdentifierId = event.getIdentifier().getId();
		if (!channelIdentifierId.equals(ProxyController.PLUGIN_MESSAGING_CHANNEL_STRING) && !channelIdentifierId.contains("viaversion:")) {
			return;
		}
		// Prevent clients from sending or receiving plugin messages on these channels.
		event.setResult(ForwardResult.handled());
		if (!(event.getSource() instanceof ServerConnection)) {
			return;
		}
		String serverName = ((ServerConnection) event.getSource()).getServerInfo().getName();
		proxy.onPluginMessage(event.getData(), serverName, this);
	}

	@Override
	public void sendPluginMessage(String serverName, byte[] data) {
		Optional<RegisteredServer> server = proxyServer.getServer(serverName);
		if (server.isPresent()) {
			server.get().sendPluginMessage(channelIdentifier, data);
		}
	}

	@Override
	public List<VentureChatProxyServer> getServers() {
		return proxyServer.getAllServers().stream()
				.map(velocityServer -> new VentureChatProxyServer(velocityServer.getServerInfo().getName(), velocityServer.getPlayersConnected().isEmpty()))
				.collect(Collectors.toList());
	}

	@Override
	public VentureChatProxyServer getServer(String serverName) {
		RegisteredServer server = proxyServer.getServer(serverName).get();
		return new VentureChatProxyServer(serverName, server.getPlayersConnected().isEmpty());
	}

	@Override
	public void sendConsoleMessage(String message) {
		logger.info(FormatUtils.stripColor(message));
	}

	@Override
	public boolean isOfflineServerAcknowledgementSet() {
		return velocityConfig.getBoolean("offline_server_acknowledgement");
	}
}
