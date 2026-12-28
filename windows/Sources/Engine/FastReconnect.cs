using System;
using System.Collections.Generic;

namespace GreenRoom.Engine;

/// When and how the engine calls peers.
///
/// By itself it calls every peer without encryption first, also those that support it. So most of
/// the time only encrypted connections are made, and once a minute there is a short time in which
/// the peers that refused are called without encryption. If encryption is required, that never
/// happens.
///
/// The engine also calls a peer again only 60 seconds after the last connection to it. So after pause
/// and resume, or after all connections were renewed, a torrent would wait for a minute
/// although its peers are known. This shortens the wait for a moment.
///
/// The waiting times get longer with every failed attempt, and after 3 of them the engine gives up on a
/// peer. A refused encryption isn't counted as a failure, but a peer that can't be reached is, so
/// the shortest wait is used only right after a start.
///
/// Everything here runs on the thread of the rules.
internal sealed class FastReconnect
{
    /* Seconds */
    private const int NormalWait = 60, RefusedWait = 15, StartWait = 4, ShortWait = 2;
    private const double StartDuration = 15, ShortDuration = 20, EncryptedDuration = 50, AllDuration = 10;

    private readonly SerialQueue queue;
    private readonly Func<bool> isEncryptionRequired;
    private readonly Action<Dictionary<string, object>> apply;
    private SerialQueue.Item? next;
    private bool starting, stopped;

    public FastReconnect(SerialQueue queue, Func<bool> isEncryptionRequired, Action<Dictionary<string, object>> apply)
    {
        this.queue = queue;
        this.isEncryptionRequired = isEncryptionRequired;
        this.apply = apply;
    }

    /// After something was started or resumed, or has stalled
    public void Start()
    {
        if (starting || stopped) return;
        if (isEncryptionRequired()) { AllowAll(); return; }
        starting = true;
        Set(StartWait, true);
        Schedule(StartDuration, AllowAll);
    }

    /// Calls all known peers now, in every way the settings allow
    public void AllowAll()
    {
        starting = false;
        Set(ShortWait, false);
        /* The shorter, the fewer peers are called without encryption that would support it */
        Schedule(isEncryptionRequired() ? ShortDuration : AllDuration, EncryptedOnly);
    }

    public void Stop()
    {
        stopped = true;
        next?.Cancel();
    }

    private void EncryptedOnly()
    {
        Set(NormalWait, true);
        Schedule(EncryptedDuration, AllowRefused);
    }

    private void AllowRefused()
    {
        Set(isEncryptionRequired() ? NormalWait : RefusedWait, false);
        Schedule(AllDuration, EncryptedOnly);
    }

    private void Schedule(double seconds, Action step)
    {
        next?.Cancel();
        if (!stopped) next = queue.After(seconds, step);
    }

    private void Set(int wait, bool encryptedOnly)
    {
        if (stopped) return;
        bool forced = encryptedOnly || isEncryptionRequired();
        apply(new() { ["min_reconnect_time"] = wait, ["out_enc_policy"] = forced ? SessionSettings.Forced : SessionSettings.Enabled });
    }
}
