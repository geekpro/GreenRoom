using System;

namespace GreenRoom.Engine;

/// The engine counts everything it sends as upload, also the requests for the data it downloads.
/// A fast download needs more than 25 kB/s for them. With a low upload limit the requests then
/// wait in line and the downloads get slower one after another, although the line isn't full.
///
/// This measures these messages, so that the limit applies to uploaded files only.
internal sealed class UploadOverhead
{
    private const int Reserve = 6000, MinChange = 1500; /* B/s */

    private long lastOverhead = -1;
    private double lastTime, rate;
    public int Allowance { get; private set; } = Reserve * 2;

    /// Returns true if the limit has to be changed
    public bool Update(long sent, long payload, double time)
    {
        long overhead = sent - payload, previous = lastOverhead;
        double elapsed = time - lastTime;
        if (previous >= 0 && elapsed < 0.5) return false;
        lastOverhead = overhead;
        lastTime = time;
        if (previous < 0 || overhead < previous) return false;
        /* Up at once, down slowly */
        rate = Math.Max((overhead - previous) / elapsed, rate * 0.9);
        int wanted = (int)(rate * 1.2) + Reserve;
        if (Math.Abs(wanted - Allowance) < Math.Max(MinChange, Allowance / 10)) return false;
        Allowance = wanted;
        return true;
    }
}
