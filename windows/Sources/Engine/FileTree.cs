using System;
using System.Collections.Generic;
using System.Linq;

namespace GreenRoom.Engine;

/// The files of a torrent as folders. Belongs to one thread
public sealed class FileTree
{
    public sealed record Item
    {
        public string Name { get; set; } = "";
        /// The number of the file in the torrent, null for a folder
        public int? Index { get; set; }
        public long Size { get; set; }
        public long ReceivedBytes { get; set; }
        /// Null if the files in a folder have different ones
        public FilePriority? Priority { get; set; }
        /// Share of what other peers have, below 0 if unknown
        public double Availability { get; set; }
        public bool IsFile => Index != null;
    }

    private sealed class Node
    {
        public string Name = "";
        public int? Index;
        public Node? Parent;
        public long Size;
        public readonly Dictionary<string, Node> Children = new();
    }

    private readonly Node root = new();
    private Node folder;
    private readonly TorrentFile[] files;
    private FilePriority[] priorities = Array.Empty<FilePriority>();
    private long[] received = Array.Empty<long>();
    private double[] availability = Array.Empty<double>();

    public FileTree(TorrentFile[] files)
    {
        this.files = files;
        folder = root;
        foreach (var file in files)
        {
            var parts = file.Path.Split(new[] { '\\', '/' }, StringSplitOptions.RemoveEmptyEntries);
            var node = root;
            node.Size += file.Size;
            for (int i = 0; i < parts.Length; i++)
            {
                if (!node.Children.TryGetValue(parts[i], out var next))
                    node.Children[parts[i]] = next = new Node { Name = parts[i], Index = i == parts.Length - 1 ? file.Index : null, Parent = node };
                next.Size += file.Size;
                node = next;
            }
        }
    }

    public void Update(FilePriority[] priorities) => this.priorities = (FilePriority[])priorities.Clone();

    /// Shown at once, the engine follows
    public void Set(IEnumerable<int> indexes, FilePriority priority)
    {
        foreach (int i in indexes) if (i < priorities.Length) priorities[i] = priority;
    }

    public void Update(long[] received, double[] availability)
    {
        this.received = received;
        this.availability = availability;
    }

    public bool HasParent => folder.Parent != null;
    public void Up() => folder = folder.Parent ?? folder;
    public void Enter(string name) { if (folder.Children.TryGetValue(name, out var next) && next.Index == null) folder = next; }

    private FilePriority Priority(int index) => index < priorities.Length ? priorities[index] : FilePriority.Normal;

    private static IEnumerable<int> Collect(Node node) =>
        node.Index is { } i ? new[] { i } : node.Children.Values.SelectMany(Collect);

    /// The numbers of all files in these files and folders of the present folder
    public int[] Indexes(IEnumerable<string> names) =>
        names.Where(folder.Children.ContainsKey).SelectMany(n => Collect(folder.Children[n])).ToArray();

    private Item Make(Node node)
    {
        if (node.Index is { } index)
            return new Item
            {
                Name = node.Name, Index = index, Size = node.Size, ReceivedBytes = index < received.Length ? received[index] : 0,
                Priority = Priority(index), Availability = index < availability.Length ? availability[index] : -1
            };
        var children = node.Children.Values.Select(Make).ToArray();
        double available = 0;
        long size = 0;
        foreach (var child in children.Where(c => c.Priority != FilePriority.Ignore))
        {
            if (child.Availability >= 0) available += child.Availability * child.Size;
            size += child.Size;
        }
        var first = children.FirstOrDefault()?.Priority;
        return new Item
        {
            Name = node.Name, Size = node.Size, ReceivedBytes = children.Sum(c => c.ReceivedBytes),
            Priority = children.All(c => c.Priority == first) ? first : null, Availability = size > 0 ? available / size : -1
        };
    }

    /// What is in the present folder
    public Item[] Items => folder.Children.Values.Select(Make)
        .OrderBy(i => i.Name, StringComparer.CurrentCultureIgnoreCase).ThenBy(i => i.Name, StringComparer.Ordinal).ToArray();

    public long TotalSize => root.Size;
    public long SelectedSize => files.Where(f => Priority(f.Index) != FilePriority.Ignore).Sum(f => f.Size);

    /// Inside the download folder
    public string? Path(int index) => files.FirstOrDefault(f => f.Index == index)?.Path;
}
