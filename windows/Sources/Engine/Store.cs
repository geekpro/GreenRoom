using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.Serialization.Json;
using System.Text;

namespace GreenRoom.Engine;

/// The saved list of torrents, and what the engine needs to continue them
public sealed class Store
{
    private readonly Places places;
    private readonly object gate = new();
    private readonly Dictionary<string, Torrent> rows = new();
    /// Everything that is written, one after the other and away from all other threads
    internal readonly SerialQueue Writer = new("Writer", System.Threading.ThreadPriority.BelowNormal);
    private bool saveScheduled;
    internal Action OnChange = () => { };

    public Store(Places places)
    {
        this.places = places;
        if (!File.Exists(places.Torrents)) return;
        try
        {
            using var file = File.OpenRead(places.Torrents);
            foreach (var torrent in (Torrent[])new DataContractJsonSerializer(typeof(Torrent[])).ReadObject(file)) rows[torrent.Id] = torrent;
        }
        catch (Exception e)
        {
            /* Never overwrite what can't be read */
            Log.Error($"The list of torrents can't be read: {e.Message}");
            string kept = Path.Combine(places.Home, $"torrents_unreadable_{DateTimeOffset.UtcNow.ToUnixTimeSeconds()}.json");
            try { File.Move(places.Torrents, kept); } catch (Exception) { }
        }
    }

    /// Oldest first, which is the order in the queue of the engine
    public Torrent[] All
    {
        get { lock (gate) return rows.Values.OrderBy(t => t.DateAdded).ThenBy(t => t.Id, StringComparer.Ordinal).ToArray(); }
    }

    /// Never changed afterwards. A change makes a new one
    public Torrent? this[string id] { get { lock (gate) return rows.TryGetValue(id, out var t) ? t : null; } }

    internal void Add(Torrent torrent)
    {
        lock (gate) rows[torrent.Id] = torrent;
        Save();
    }

    /// Does nothing if the torrent was removed in the meantime. Then the answer is false
    internal bool Update(string id, Action<Torrent> change)
    {
        lock (gate)
        {
            if (!rows.TryGetValue(id, out var before)) return false;
            var after = before with { };
            change(after);
            if (after == before) return true;
            rows[id] = after;
        }
        Save();
        return true;
    }

    internal void Delete(string id)
    {
        lock (gate) rows.Remove(id);
        Save();
        Writer.Async(() => File.Delete(places.Resume(id)));
    }

    private void Save()
    {
        OnChange();
        lock (gate)
        {
            if (saveScheduled) return;
            saveScheduled = true;
        }
        Writer.Async(() =>
        {
            lock (gate) saveScheduled = false;
            try
            {
                using var stream = new MemoryStream();
                using (var writer = JsonReaderWriterFactory.CreateJsonWriter(stream, Encoding.UTF8, false, true))
                    new DataContractJsonSerializer(typeof(Torrent[])).WriteObject(writer, All);
                Files.WriteAtomically(places.Torrents, stream.ToArray());
            }
            catch (Exception e) { Log.Error($"The list of torrents was not saved: {e.Message}"); }
        });
    }

    /* What the engine needs to continue */

    internal byte[]? ResumeData(string id) => Files.TryRead(places.Resume(id));

    /// Only on the writer's thread
    internal void WriteResumeData(string id, byte[] data)
    {
        /* It may have been deleted in the meantime */
        if (this[id] == null) return;
        try { Files.WriteAtomically(places.Resume(id), data); }
        catch (Exception e) { Log.Error($"Resume data of {id} was not saved: {e.Message}"); }
    }

    internal byte[]? EngineState => Files.TryRead(places.EngineState);

    internal void SaveEngineState(byte[] data) => Writer.Async(() => Files.WriteAtomically(places.EngineState, data));

    internal void WaitUntilSaved() => Writer.Sync();
}
