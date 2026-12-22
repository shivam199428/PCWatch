package com.pcwatch.backend.ping;

public final class IcmpStatusClassifier {

    // Windows IP_STATUS constants from ipexport.h
    public static final int WIN_IP_SUCCESS = 0;
    public static final int WIN_IP_DEST_NET_UNREACHABLE = 11002;
    public static final int WIN_IP_DEST_HOST_UNREACHABLE = 11003;
    public static final int WIN_IP_DEST_PROT_UNREACHABLE = 11004;
    public static final int WIN_IP_DEST_PORT_UNREACHABLE = 11005;
    public static final int WIN_IP_NO_RESOURCES = 11006;
    public static final int WIN_IP_BAD_OPTION = 11007;
    public static final int WIN_IP_HW_ERROR = 11008;
    public static final int WIN_IP_PACKET_TOO_BIG = 11009;
    public static final int WIN_IP_REQ_TIMED_OUT = 11010;
    public static final int WIN_IP_BAD_REQ = 11011;
    public static final int WIN_IP_BAD_ROUTE = 11012;
    public static final int WIN_IP_TTL_EXPIRED_TRANSIT = 11013;
    public static final int WIN_IP_GENERAL_FAILURE = 11050;

    private IcmpStatusClassifier() {
    }

    public static IcmpProbeResult classifyWindowsStatus(int ipStatus, int rttMs) {
        return switch (ipStatus) {
            case WIN_IP_SUCCESS -> IcmpProbeResult.reachable(rttMs, 1);
            case WIN_IP_REQ_TIMED_OUT -> IcmpProbeResult.of(NetworkStatus.TIMEOUT, 1, "ICMP request timed out (IP_REQ_TIMED_OUT)");
            case WIN_IP_DEST_HOST_UNREACHABLE -> IcmpProbeResult.of(NetworkStatus.HOST_UNREACHABLE, 1, "Destination host unreachable (11003)");
            case WIN_IP_DEST_NET_UNREACHABLE, WIN_IP_DEST_PROT_UNREACHABLE, WIN_IP_DEST_PORT_UNREACHABLE,
                 WIN_IP_TTL_EXPIRED_TRANSIT -> IcmpProbeResult.of(NetworkStatus.NO_REPLY, 1, "ICMP error status=" + ipStatus);
            case WIN_IP_NO_RESOURCES, WIN_IP_BAD_OPTION, WIN_IP_HW_ERROR, WIN_IP_BAD_REQ,
                 WIN_IP_BAD_ROUTE, WIN_IP_GENERAL_FAILURE -> IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1, "Windows ICMP probe error=" + ipStatus);
            default -> IcmpProbeResult.of(NetworkStatus.NO_REPLY, 1, "ICMP status=" + ipStatus);
        };
    }

    public static IcmpProbeResult classifyIcmpV4(int type, int code, int rttMs) {
        if (type == 0 && code == 0) {
            return IcmpProbeResult.reachable(rttMs, 1);
        }
        if (type == 3) {
            if (code == 13) {
                return IcmpProbeResult.of(NetworkStatus.ICMP_BLOCKED, 1, "ICMPv4 Type 3 Code 13 (Communication Administratively Prohibited)");
            }
            if (code == 1) {
                return IcmpProbeResult.of(NetworkStatus.HOST_UNREACHABLE, 1, "ICMPv4 Type 3 Code 1 (Host Unreachable)");
            }
            return IcmpProbeResult.of(NetworkStatus.NO_REPLY, 1, "ICMPv4 Type 3 Code " + code);
        }
        return IcmpProbeResult.of(NetworkStatus.NO_REPLY, 1, "ICMPv4 Type " + type + " Code " + code);
    }

    public static IcmpProbeResult classifyIcmpV6(int type, int code, int rttMs) {
        if (type == 129 && code == 0) {
            return IcmpProbeResult.reachable(rttMs, 1);
        }
        if (type == 1) {
            if (code == 1) {
                return IcmpProbeResult.of(NetworkStatus.ICMP_BLOCKED, 1, "ICMPv6 Type 1 Code 1 (Communication Administratively Prohibited)");
            }
            if (code == 3) {
                return IcmpProbeResult.of(NetworkStatus.HOST_UNREACHABLE, 1, "ICMPv6 Type 1 Code 3 (Address Unreachable)");
            }
            return IcmpProbeResult.of(NetworkStatus.NO_REPLY, 1, "ICMPv6 Type 1 Code " + code);
        }
        return IcmpProbeResult.of(NetworkStatus.NO_REPLY, 1, "ICMPv6 Type " + type + " Code " + code);
    }

    public static IcmpProbeResult combineAttempts(IcmpProbeResult first, IcmpProbeResult retry) {
        if (first.status() == NetworkStatus.REACHABLE) {
            return new IcmpProbeResult(NetworkStatus.REACHABLE, first.rttMs(), 1, null);
        }
        if (retry.status() == NetworkStatus.REACHABLE) {
            return new IcmpProbeResult(NetworkStatus.REACHABLE, retry.rttMs(), 2, null);
        }
        if (retry.status() == NetworkStatus.ICMP_BLOCKED || retry.status() == NetworkStatus.HOST_UNREACHABLE) {
            return IcmpProbeResult.of(retry.status(), 2, retry.diagnosticError());
        }
        if (first.status() == NetworkStatus.ICMP_BLOCKED || first.status() == NetworkStatus.HOST_UNREACHABLE) {
            return IcmpProbeResult.of(first.status(), 2, first.diagnosticError());
        }
        return IcmpProbeResult.of(retry.status(), 2, retry.diagnosticError());
    }
}
