using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using GreenRoom.Engine;
using Windows.Data.Xml.Dom;
using Windows.UI.Notifications;

namespace GreenRoom.UI;

internal sealed class Notifier
{
    /// Windows knows the name and the picture for it from the shortcut in the Start menu
    public const string AppId = "GreenRoom.TorrentClient";
    [DllImport("shell32.dll", CharSet = CharSet.Unicode)] private static extern int SetCurrentProcessExplicitAppUserModelID(string id);

    private readonly TorrentEngine engine;
    private readonly ToastNotifier? center;
    /// A click on one that is forgotten wouldn't arrive
    private readonly Dictionary<string, ToastNotification> shown = new();
    /// On any thread. The id of the torrent, or nothing
    public Action<string?> OnOpen = _ => { };

    public Notifier(TorrentEngine engine)
    {
        this.engine = engine;
        SetCurrentProcessExplicitAppUserModelID(AppId);
        try { center = ToastNotificationManager.CreateToastNotifier(AppId); }
        catch (Exception e) { Log.Error($"Notifications: {e.Message}"); }
    }

    /// Before the very first notification Windows doesn't know the app yet, and then the question fails
    private bool IsAllowed
    {
        get { try { return center?.Setting == NotificationSetting.Enabled; } catch (Exception) { return center != null; } }
    }

    public void Finished(Torrent torrent)
    {
        bool sound = engine.Settings.FinishedSound;
        /* The sound doesn't depend on whether notifications are allowed */
        if (!Send(torrent.Id, "Torrent finished", torrent.Name, sound, torrent.Id) && sound) System.Media.SystemSounds.Asterisk.Play();
    }

    public void Handle(EngineEvent e)
    {
        string id = e.Text, name = engine.Torrent(id)?.Name ?? id;
        switch (e.Type)
        {
            case EngineEventType.Failed:
                if (engine.Torrent(id)?.Error is { } error) Send(id, name, $"Error: {error}");
                break;
            case EngineEventType.MetadataLoaded:
                if (!e.Success) Send(id, name, "Error: Not enough free space there to download the selected files.");
                break;
            case EngineEventType.Moving: Send(id, name, $"Please wait while moving {name}…"); break;
            case EngineEventType.Moved: Send(id, name, e.Success ? "Torrent moved" : "Error: Could not move torrent"); break;
            case EngineEventType.SessionError: Send("session", "Session error", $"Error: {e.Text}"); break;
            case EngineEventType.RestoreError: Send(id, name, "Error: Cannot restore torrent from previous session."); break;
            case EngineEventType.NatError: Log.Error($"NAT error: {e.Text}"); break;
        }
    }

    private bool Send(string id, string title, string text, bool sound = false, string? torrent = null)
    {
        if (!IsAllowed) return false;
        try
        {
            var xml = new XmlDocument();
            xml.LoadXml("<toast><visual><binding template=\"ToastGeneric\"><text/><text/></binding></visual><audio/></toast>");
            var texts = xml.GetElementsByTagName("text");
            texts.Item(0).AppendChild(xml.CreateTextNode(Clean(title)));
            texts.Item(1).AppendChild(xml.CreateTextNode(Clean(text)));
            ((XmlElement)xml.GetElementsByTagName("audio").Item(0)).SetAttribute(sound ? "src" : "silent", sound ? "ms-winsoundevent:Notification.Default" : "true");
            /* A newer one about the same torrent replaces the old one */
            var toast = new ToastNotification(xml) { Tag = id.Length > 64 ? id.Substring(0, 64) : id, Group = "torrents" };
            toast.Activated += (_, _) => OnOpen(torrent);
            shown[id] = toast;
            center!.Show(toast);
            return true;
        }
        catch (Exception e)
        {
            Log.Error($"Notification: {e.Message}");
            return false;
        }
    }

    /// Characters that XML doesn't allow
    private static string Clean(string text)
    {
        var chars = text.ToCharArray();
        for (int i = 0; i < chars.Length; i++) if (!System.Xml.XmlConvert.IsXmlChar(chars[i]) && !char.IsSurrogate(chars[i])) chars[i] = ' ';
        return new(chars);
    }
}
