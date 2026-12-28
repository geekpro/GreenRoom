using System;
using System.Collections.Generic;

namespace GreenRoom.Engine;

internal static class SessionErrors
{
    /// Numbers of Windows: try again later, invalid argument
    private static readonly HashSet<int> Harmless = new() { 10035, 10022 };
    /// Reported by some networks and of no use for anybody: IPv6 or a protocol that isn't there
    private static readonly HashSet<int> Hidden = new() { 10045, 10047 };

    public static bool IsNonCritical(GREvent e) => e.ErrorCode == 0 || Harmless.Contains(e.ErrorCode);
    public static string Message(GREvent e) => $"{e.ErrorMessage.TrimEnd('.')}, code {e.ErrorCode}";
    public static bool Skip(GREvent e) => Hidden.Contains(e.ErrorCode);
}
