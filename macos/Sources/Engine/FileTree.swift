import Foundation

/// The files of a torrent as folders. Belongs to one thread
public final class FileTree {
    public struct Item: Equatable {
        public var name: String
        /// The number of the file in the torrent, nil for a folder
        public var index: Int?
        public var size: Int64
        public var receivedBytes: Int64
        /// Nil if the files in a folder have different ones
        public var priority: FilePriority?
        /// Share of what other peers have, below 0 if unknown
        public var availability: Double
        public var isFile: Bool { index != nil }
    }

    private final class Node {
        let name: String
        let index: Int?
        weak var parent: Node?
        var size: Int64 = 0
        var children: [String: Node] = [:]
        init(_ name: String, _ index: Int?, _ parent: Node?) {
            self.name = name
            self.index = index
            self.parent = parent
        }
    }

    private let root = Node("", nil, nil)
    private var folder: Node
    private let files: [TorrentFile]
    private var priorities: [FilePriority] = []
    private var received: [Int64] = []
    private var availability: [Double] = []

    public init(_ files: [TorrentFile]) {
        self.files = files
        folder = root
        for file in files {
            let parts = file.path.split(separator: "/").map(String.init)
            var node = root
            node.size += file.size
            for (i, part) in parts.enumerated() {
                let isFile = i == parts.count - 1
                let next = node.children[part] ?? Node(part, isFile ? file.index : nil, node)
                node.children[part] = next
                next.size += file.size
                node = next
            }
        }
    }

    public func update(priorities: [FilePriority]) { self.priorities = priorities }

    /// Shown at once, the engine follows
    public func set(_ indexes: [Int], _ priority: FilePriority) {
        for index in indexes where priorities.indices.contains(index) { priorities[index] = priority }
    }

    public func update(received: [Int64], availability: [Double]) {
        self.received = received
        self.availability = availability
    }

    public var hasParent: Bool { folder.parent != nil }
    public func up() { if let parent = folder.parent { folder = parent } }
    public func enter(_ name: String) { if let next = folder.children[name], next.index == nil { folder = next } }

    private func priority(_ index: Int) -> FilePriority { priorities.indices.contains(index) ? priorities[index] : .normal }

    private func collect(_ node: Node, _ result: inout [Int]) {
        if let index = node.index { result.append(index) }
        for child in node.children.values { collect(child, &result) }
    }

    /// The numbers of all files in these files and folders of the present folder
    public func indexes(_ names: [String]) -> [Int] {
        var result: [Int] = []
        for name in names { if let node = folder.children[name] { collect(node, &result) } }
        return result
    }

    private func item(_ node: Node) -> Item {
        if let index = node.index {
            return Item(name: node.name, index: index, size: node.size,
                        receivedBytes: received.indices.contains(index) ? received[index] : 0,
                        priority: priority(index), availability: availability.indices.contains(index) ? availability[index] : -1)
        }
        let children = node.children.values.map(item)
        var available = 0.0
        var size: Int64 = 0
        for child in children where child.priority != .ignore {
            if child.availability >= 0 { available += child.availability * Double(child.size) }
            size += child.size
        }
        let first = children.first?.priority
        return Item(name: node.name, index: nil, size: node.size, receivedBytes: children.reduce(0) { $0 + $1.receivedBytes },
                    priority: children.allSatisfy { $0.priority == first } ? first : nil,
                    availability: size > 0 ? available / Double(size) : -1)
    }

    /// What is in the present folder
    public var items: [Item] {
        folder.children.values.map(item).sorted {
            let order = $0.name.compare($1.name, options: .caseInsensitive)
            return order == .orderedSame ? $0.name < $1.name : order == .orderedAscending
        }
    }

    public var totalSize: Int64 { root.size }
    public var selectedSize: Int64 { files.reduce(0) { $0 + (priority($1.index) == .ignore ? 0 : $1.size) } }

    /// Inside the download folder
    public func path(_ index: Int) -> String? { files.first { $0.index == index }?.path }
}
