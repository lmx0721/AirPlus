package net.airplus.via;

import com.viaversion.viaversion.api.Via;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerAddress;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.EnumChatFormatting;

/**
 * The diagnostics behind {@code .via diag [host] [port]} and {@code .via debug on|off}: prints the
 * cross-version state without connecting anywhere, and optionally shows how a server answers a
 * status ping announced as 1.8 and as the newest version. Every line also goes to the log.
 */
public final class ViaDiagCommand {
    private ViaDiagCommand() { }

    /** Turns the connection walk-through in the log on or off. */
    public static void debug(boolean enabled) {
        ViaClient.setDebug(enabled);
        say("§7Via debug: §f" + ViaClient.debugging());
    }

    /**
     * @param host a server address to probe (host, host:port), or null for the state only
     * @param port an explicit port, or null to take it from the address / SRV record
     */
    public static void run(String host, Integer port) {
        say("§8§m                                        ");
        say("§bAirPlus§8 / §bVia diagnostics");

        ViaClient.State state = ViaClient.state();
        say("§7state: §f" + state + "§7  ready: §f" + ViaClient.ready() + "§7  debug: §f" + ViaClient.debugging());
        String problem = ViaClient.problem();
        if (problem != null) say("§cproblem: §f" + problem);
        String disabled = ViaHooks.disabledReason();
        if (disabled != null) say("§cdisabled: §f" + disabled);

        // Do not enter ViaManager while initialization is incomplete or it has been disabled.
        if (ViaClient.ready() && disabled == null) {
            try {
                say("§7versions: §f" + ViaVersions.selectable().size() + "§7  newest: §f" + ViaVersions.newestRelease()
                        + "§7  native: §f" + ViaVersions.nativeVersion());
            } catch (Throwable t) {
                say("§cversions: §f" + t);
            }
            // The chain to the newest version, which is where an unregistered add-on shows up.
            try {
                say("§7path: §f" + ViaVersions.describePath(ViaVersions.newestRelease()));
                say("§7manager initialized: §f" + Via.getManager().isInitialized());
            } catch (Throwable t) {
                say("§cpath: §f" + t);
            }
            say("§7modern resources: §f" + ViaResources.status());
        } else {
            say("§7versions/path: §8unavailable until Via is ready");
        }

        try {
            say("§7global choice: §f" + ViaSettings.global());
        } catch (Throwable t) {
            say("§cglobal choice: §f" + t);
        }

        if (host != null) ping(host, port);
        else say("§8.via diag <host> [port] §7to test a status ping");
        say("§8§m                                        ");
    }

    private static void ping(String inputHost, Integer explicitPort) {
        say("§7status probes for §f" + inputHost + (explicitPort == null ? "" : ":" + explicitPort) + "§7 ...");
        Thread thread = new Thread(() -> {
            try {
                // Match vanilla's host:port/SRV parsing unless a separate port was given.
                ServerAddress parsed = explicitPort == null ? ServerAddress.fromString(inputHost) : null;
                if (explicitPort == null && parsed == null) throw new IllegalArgumentException("Invalid server address");
                String host = parsed == null ? inputHost : parsed.getIP();
                int port = parsed == null ? explicitPort : parsed.getPort();
                if (port < 1 || port > 65535) throw new IllegalArgumentException("Port must be 1..65535");
                java.net.InetAddress address = java.net.InetAddress.getByName(host);
                say("§7input=§f" + inputHost + "§7 handshakeHost=§f" + host + "§7 socket=§f" + address.getHostAddress() + ":" + port);
                ProtocolVersion newest = ViaClient.ready() && ViaHooks.disabledReason() == null ? ViaVersions.newestRelease() : null;

                // Two status responses to different announced protocols. Neither proves that login
                // succeeds or identifies the server's underlying implementation.
                ViaDetect.Reply asNative = ViaDetect.status(address, port, host, 4000, 47);
                say("§7probe as §f1.8 §7-> " + describe(asNative));
                if (newest != null) {
                    ViaDetect.Reply asNewest = ViaDetect.status(address, port, host, 4000, newest.getVersion());
                    say("§7probe as §f" + newest + " §7-> " + describe(asNewest));
                    ProtocolVersion decided = ViaDetect.decide(asNative, asNewest, newest);
                    say("§7auto would join as: §f" + (decided == null ? "1.8 (native)" : decided.getName()));
                } else {
                    say("§7newest-version probe: §8skipped (Via is not ready)");
                }
                say("§7Status responses do not prove login success. Use .via debug on, then reconnect to capture the handshake.");
            } catch (Throwable t) {
                say("§cping failed: §f" + t);
            }
        }, "AirPlus-ViaDiag");
        thread.setDaemon(true);
        thread.start();
    }

    private static String describe(ViaDetect.Reply reply) {
        if (reply == null) return "§fno valid status response";
        String mapped;
        if (reply.protocol == 47) mapped = "1.8.x (native)";
        else if (!ViaClient.ready() || ViaHooks.disabledReason() != null) mapped = "unmapped (Via not ready)";
        else {
            ProtocolVersion version = ViaVersions.fromServerProtocol(reply.protocol);
            mapped = version == null ? "unknown/unreachable" : version.getName();
        }
        return "protocol §f" + reply.protocol + "§7 (§f" + mapped + "§7) name §f" + reply.name;
    }

    private static void say(String line) {
        ViaClient.LOGGER.info("[diag] {}", EnumChatFormatting.getTextWithoutFormattingCodes(line).replace('\r', ' ').replace('\n', ' '));
        Minecraft minecraft = Minecraft.getMinecraft();
        minecraft.addScheduledTask(() -> {
            if (minecraft.ingameGUI != null) minecraft.ingameGUI.getChatGUI().printChatMessage(new ChatComponentText(line));
        });
    }
}
