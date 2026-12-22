package com.pcwatch.backend.ping;

import java.net.InetAddress;

public interface IcmpProbe {
    IcmpProbeResult probeOnce(InetAddress address, int timeoutMs);
}
