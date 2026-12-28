using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.Sockets;

namespace GreenRoom.Engine;

/// The settings of the engine, one by one as in the Android app
internal sealed record SessionSettings
{
    public const int ConnectionsLimitPerTorrent = 40;
    public const int UploadsLimitPerTorrent = 4;
    /// How many are checked before the last one is taken
    private const int PortAttempts = 50;

    /* Values of libtorrent */
    public const int Forced = 0, Enabled = 1;
    private const int Rc4Only = 2, PreferTcp = 0;

    public int DownloadRateLimit { get; set; }
    public int UploadRateLimit { get; set; }
    public int Port { get; set; }
    public bool EncryptionRequired { get; set; }

    /// Only once, when the engine starts
    public static Dictionary<string, object> StartValues()
    {
        var v = App.Version.Split('.').Select(int.Parse).ToArray();
        return new()
        {
            ["dht_bootstrap_nodes"] = string.Join(",",
                "dht.libtorrent.org:25401",
                "router.bittorrent.com:6881",
                "router.utorrent.com:6881",
                "dht.transmissionbt.com:6881",
                "router.silotis.us:6881" /* For IPv6 */),
            ["enable_ip_notifier"] = false,
            ["alert_queue_size"] = 5000,
            ["announce_to_all_trackers"] = true,
            ["announce_to_all_tiers"] = true,
            /* What trackers and other peers see */
            ["peer_fingerprint"] = GRSession.Fingerprint("Gr", v[0], v[1], v[2]),
            ["user_agent"] = $"{App.Name} {App.Version}",
        };
    }

    public Dictionary<string, object> Values(int uploadAllowance)
    {
        int policy = EncryptionRequired ? Forced : Enabled;
        return new()
        {
            ["active_downloads"] = 4,
            ["active_seeds"] = 100,
            ["active_limit"] = 100,
            ["max_peerlist_size"] = 200,
            ["tick_interval"] = 1000,
            ["inactivity_timeout"] = 60,
            ["connections_limit"] = 200,
            ["listen_interfaces"] = $"0.0.0.0:{Port},[::]:{Port}",
            ["max_retry_port_bind"] = 0,
            ["enable_dht"] = true,
            ["enable_lsd"] = true,
            ["enable_incoming_utp"] = true,
            ["enable_outgoing_utp"] = true,
            ["enable_upnp"] = true,
            ["enable_natpmp"] = true,
            ["in_enc_policy"] = policy,
            ["out_enc_policy"] = policy,
            /* The other level hides only the beginning of a connection and sends the data unencrypted */
            ["allowed_enc_level"] = Rc4Only,
            ["prefer_rc4"] = true,
            ["upload_rate_limit"] = UploadRateLimit > 0 ? UploadRateLimit + uploadAllowance : 0,
            ["download_rate_limit"] = DownloadRateLimit,
            /*
             * By default the engine also charges estimated TCP/IP overhead to the limits. The
             * acknowledgements for a fast download then use up a low upload limit, and the engine
             * slows the download down to keep it.
             */
            ["rate_limit_ip_overhead"] = false,
            /*
             * By default the engine limits all TCP peers together to their share of the connections, as
             * soon as uTP peers are connected too. With many slow uTP peers and a few fast TCP peers the
             * limit follows the falling speed, second by second, down to 30 kB/s, and stays there.
             */
            ["mixed_mode_algorithm"] = PreferTcp,
            /* Use exactly the port that is shown to the user */
            ["listen_system_port_fallback"] = false,
            ["anonymous_mode"] = false,
            ["seeding_outgoing_connections"] = true,
            /* With the certificates that Windows trusts */
            ["validate_https_trackers"] = true,
        };
    }

    public static int RandomPort()
    {
        /* By itself it starts from the clock: two programs started together would get the same port */
        var random = new Random(Guid.NewGuid().GetHashCode());
        int port = 0;
        for (int i = 0; i < PortAttempts; i++)
        {
            port = random.Next(10000, 65536);
            if (IsPortFree(port)) break;
        }
        return port;
    }

    /// For TCP and UDP, IPv4 and IPv6. Windows also keeps whole ranges of ports for itself
    public static bool IsPortFree(int port)
    {
        foreach (var address in new[] { IPAddress.Any, IPAddress.IPv6Any })
        {
            if (address == IPAddress.IPv6Any && !Socket.OSSupportsIPv6) continue;
            foreach (var type in new[] { SocketType.Stream, SocketType.Dgram })
            {
                try
                {
                    using var s = new Socket(address.AddressFamily, type, type == SocketType.Stream ? ProtocolType.Tcp : ProtocolType.Udp);
                    s.ExclusiveAddressUse = true;
                    s.Bind(new IPEndPoint(address, port));
                }
                catch (SocketException) { return false; }
            }
        }
        return true;
    }
}
