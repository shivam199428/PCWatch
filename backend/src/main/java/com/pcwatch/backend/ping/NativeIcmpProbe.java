package com.pcwatch.backend.ping;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import org.springframework.stereotype.Component;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Genuine OS-native ICMP Echo Request/Reply probe using JNA.
 * - Windows: Iphlpapi.dll (IcmpSendEcho / Icmp6SendEcho2) — no elevated privileges required.
 * - Linux: libc ICMP datagram socket (SOCK_DGRAM, IPPROTO_ICMP) with SOCK_RAW fallback.
 * Never spawns external ping processes and never falls back to TCP/HTTP.
 */
@Component
public class NativeIcmpProbe implements IcmpProbe {

    private static final byte[] PAYLOAD = "PCWATCH-ICMP-PROBE".getBytes();
    private static final AtomicInteger SEQ_GEN = new AtomicInteger(1);

    @Override
    public IcmpProbeResult probeOnce(InetAddress address, int timeoutMs) {
        if (address == null) {
            return IcmpProbeResult.of(NetworkStatus.UNKNOWN, 1, "Null target address");
        }
        int boundedTimeout = Math.max(200, Math.min(timeoutMs, 10_000));
        if (Platform.isWindows()) {
            return probeWindows(address, boundedTimeout);
        }
        if (Platform.isLinux()) {
            return probeLinux(address, boundedTimeout);
        }
        return IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1,
                "Unsupported server OS for native ICMP: " + System.getProperty("os.name"));
    }

    // ---- Windows Iphlpapi.dll ----

    private interface Iphlpapi extends Library {
        Iphlpapi INSTANCE = Native.load("Iphlpapi", Iphlpapi.class);

        Pointer IcmpCreateFile();

        Pointer Icmp6CreateFile();

        boolean IcmpCloseHandle(Pointer icmpHandle);

        int IcmpSendEcho(
                Pointer icmpHandle,
                int destinationAddress,
                byte[] requestData,
                short requestSize,
                Pointer requestOptions,
                Pointer replyBuffer,
                int replySize,
                int timeout
        );

        int Icmp6SendEcho2(
                Pointer icmpHandle,
                Pointer event,
                Pointer apcRoutine,
                Pointer apcContext,
                byte[] sourceAddress,
                byte[] destinationAddress,
                byte[] requestData,
                short requestSize,
                Pointer requestOptions,
                Pointer replyBuffer,
                int replySize,
                int timeout
        );
    }

    private IcmpProbeResult probeWindows(InetAddress address, int timeoutMs) {
        if (address instanceof Inet4Address) {
            return probeWindowsV4(address.getAddress(), timeoutMs);
        }
        if (address instanceof Inet6Address) {
            return probeWindowsV6(address.getAddress(), timeoutMs);
        }
        return IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1, "Unsupported InetAddress type");
    }

    private IcmpProbeResult probeWindowsV4(byte[] ipv4Bytes, int timeoutMs) {
        Pointer handle = null;
        try {
            handle = Iphlpapi.INSTANCE.IcmpCreateFile();
            if (handle == null || Pointer.nativeValue(handle) == -1L) {
                return IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1,
                        "IcmpCreateFile failed, win32Error=" + Native.getLastError());
            }
            // Windows IcmpSendEcho expects IPAddr in network byte order as a 32-bit int
            int destAddr = ByteBuffer.wrap(ipv4Bytes).order(ByteOrder.LITTLE_ENDIAN).getInt();
            int replyBufSize = 1024;
            Memory replyBuf = new Memory(replyBufSize);
            replyBuf.clear();

            int replies = Iphlpapi.INSTANCE.IcmpSendEcho(
                    handle,
                    destAddr,
                    PAYLOAD,
                    (short) PAYLOAD.length,
                    Pointer.NULL,
                    replyBuf,
                    replyBufSize,
                    timeoutMs);

            if (replies == 0) {
                int lastErr = Native.getLastError();
                return IcmpStatusClassifier.classifyWindowsStatus(lastErr, 0);
            }
            // ICMP_ECHO_REPLY starts with: ULONG Address (0..3), ULONG Status (4..7), ULONG RoundTripTime (8..11)
            int status = replyBuf.getInt(4);
            int rttMs = replyBuf.getInt(8);
            return IcmpStatusClassifier.classifyWindowsStatus(status, rttMs);
        } catch (Throwable ex) {
            return IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1, "Windows ICMP exception: " + ex.getMessage());
        } finally {
            if (handle != null && Pointer.nativeValue(handle) != -1L) {
                try {
                    Iphlpapi.INSTANCE.IcmpCloseHandle(handle);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private IcmpProbeResult probeWindowsV6(byte[] ipv6Bytes, int timeoutMs) {
        Pointer handle = null;
        try {
            handle = Iphlpapi.INSTANCE.Icmp6CreateFile();
            if (handle == null || Pointer.nativeValue(handle) == -1L) {
                return IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1,
                        "Icmp6CreateFile failed, win32Error=" + Native.getLastError());
            }
            // sockaddr_in6 = 28 bytes: sin6_family=23 (AF_INET6)
            byte[] srcSockAddr = new byte[28];
            srcSockAddr[0] = 23;
            byte[] dstSockAddr = new byte[28];
            dstSockAddr[0] = 23;
            System.arraycopy(ipv6Bytes, 0, dstSockAddr, 8, 16);

            int replyBufSize = 1024;
            Memory replyBuf = new Memory(replyBufSize);
            replyBuf.clear();

            int replies = Iphlpapi.INSTANCE.Icmp6SendEcho2(
                    handle,
                    Pointer.NULL,
                    Pointer.NULL,
                    Pointer.NULL,
                    srcSockAddr,
                    dstSockAddr,
                    PAYLOAD,
                    (short) PAYLOAD.length,
                    Pointer.NULL,
                    replyBuf,
                    replyBufSize,
                    timeoutMs);

            if (replies == 0) {
                int lastErr = Native.getLastError();
                return IcmpStatusClassifier.classifyWindowsStatus(lastErr, 0);
            }
            // IPV6_ADDRESS_EX (28 bytes: port(2) + flowinfo(4) + addr(16) + scope_id(4) + pad(2) = 28; or 26+2)
            // Followed by ULONG Status (offset 28) and ULONG RoundTripTime (offset 32)
            int status = replyBuf.getInt(28);
            int rttMs = replyBuf.getInt(32);
            return IcmpStatusClassifier.classifyWindowsStatus(status, rttMs);
        } catch (Throwable ex) {
            return IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1, "Windows ICMPv6 exception: " + ex.getMessage());
        } finally {
            if (handle != null && Pointer.nativeValue(handle) != -1L) {
                try {
                    Iphlpapi.INSTANCE.IcmpCloseHandle(handle);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ---- Linux libc ICMP socket ----

    private interface LibC extends Library {
        LibC INSTANCE = Native.load("c", LibC.class);

        int socket(int domain, int type, int protocol);

        int setsockopt(int sockfd, int level, int optname, Pointer optval, int optlen);

        int sendto(int sockfd, byte[] buf, int len, int flags, byte[] destAddr, int addrLen);

        int recvfrom(int sockfd, byte[] buf, int len, int flags, byte[] srcAddr, int[] addrLen);

        int close(int fd);
    }

    private static final int AF_INET = 2;
    private static final int AF_INET6 = 10;
    private static final int SOCK_DGRAM = 2;
    private static final int SOCK_RAW = 3;
    private static final int IPPROTO_ICMP = 1;
    private static final int IPPROTO_ICMPV6 = 58;
    private static final int SOL_SOCKET = 1;
    private static final int SO_RCVTIMEO = 20;
    private static final int EAGAIN = 11;
    private static final int EACCES = 13;
    private static final int EPERM = 1;

    private IcmpProbeResult probeLinux(InetAddress address, int timeoutMs) {
        boolean isV6 = address instanceof Inet6Address;
        int domain = isV6 ? AF_INET6 : AF_INET;
        int proto = isV6 ? IPPROTO_ICMPV6 : IPPROTO_ICMP;

        int fd = LibC.INSTANCE.socket(domain, SOCK_DGRAM, proto);
        boolean rawMode = false;
        if (fd < 0) {
            fd = LibC.INSTANCE.socket(domain, SOCK_RAW, proto);
            rawMode = fd >= 0;
        }
        if (fd < 0) {
            int err = Native.getLastError();
            String msg = (err == EACCES || err == EPERM)
                    ? "Linux ICMP socket permission denied (enable net.ipv4.ping_group_range or CAP_NET_RAW)"
                    : "Linux ICMP socket failed errno=" + err;
            return IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1, msg);
        }

        try {
            Memory tv = new Memory(16);
            tv.setLong(0, timeoutMs / 1000L);
            tv.setLong(8, (timeoutMs % 1000L) * 1000L);
            LibC.INSTANCE.setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, tv, 16);

            int seq = SEQ_GEN.getAndIncrement() & 0xFFFF;
            byte[] packet = buildIcmpEchoPacket(isV6, seq);
            byte[] destSockAddr = isV6 ? buildSockAddrIn6(address.getAddress()) : buildSockAddrIn4(address.getAddress());

            long startNs = System.nanoTime();
            int sent = LibC.INSTANCE.sendto(fd, packet, packet.length, 0, destSockAddr, destSockAddr.length);
            if (sent < 0) {
                return IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1, "sendto failed errno=" + Native.getLastError());
            }

            byte[] recvBuf = new byte[512];
            byte[] srcAddr = new byte[28];
            int[] addrLen = new int[]{srcAddr.length};
            int received = LibC.INSTANCE.recvfrom(fd, recvBuf, recvBuf.length, 0, srcAddr, addrLen);
            int rttMs = (int) Math.max(0, (System.nanoTime() - startNs) / 1_000_000L);

            if (received < 0) {
                int err = Native.getLastError();
                if (err == EAGAIN) {
                    return IcmpProbeResult.of(NetworkStatus.TIMEOUT, 1, "ICMP receive timed out");
                }
                return IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1, "recvfrom failed errno=" + err);
            }

            int icmpOffset = (!isV6 && rawMode && received >= 20) ? ((recvBuf[0] & 0x0F) * 4) : 0;
            if (received < icmpOffset + 8) {
                return IcmpProbeResult.of(NetworkStatus.NO_REPLY, 1, "Truncated ICMP reply");
            }
            int type = recvBuf[icmpOffset] & 0xFF;
            int code = recvBuf[icmpOffset + 1] & 0xFF;
            return isV6
                    ? IcmpStatusClassifier.classifyIcmpV6(type, code, rttMs)
                    : IcmpStatusClassifier.classifyIcmpV4(type, code, rttMs);
        } finally {
            LibC.INSTANCE.close(fd);
        }
    }

    private static byte[] buildIcmpEchoPacket(boolean isV6, int seq) {
        byte[] pkt = new byte[8 + PAYLOAD.length];
        pkt[0] = isV6 ? (byte) 128 : (byte) 8; // Echo Request
        pkt[1] = 0;
        pkt[4] = 0x13;
        pkt[5] = 0x37;
        pkt[6] = (byte) ((seq >> 8) & 0xFF);
        pkt[7] = (byte) (seq & 0xFF);
        System.arraycopy(PAYLOAD, 0, pkt, 8, PAYLOAD.length);
        if (!isV6) {
            int sum = internetChecksum(pkt);
            pkt[2] = (byte) ((sum >> 8) & 0xFF);
            pkt[3] = (byte) (sum & 0xFF);
        }
        return pkt;
    }

    private static int internetChecksum(byte[] data) {
        long sum = 0;
        for (int i = 0; i < data.length - 1; i += 2) {
            sum += ((data[i] & 0xFF) << 8) | (data[i + 1] & 0xFF);
        }
        if ((data.length & 1) == 1) {
            sum += (data[data.length - 1] & 0xFF) << 8;
        }
        while ((sum >> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >> 16);
        }
        return (int) (~sum & 0xFFFF);
    }

    private static byte[] buildSockAddrIn4(byte[] ip4) {
        byte[] sa = new byte[16];
        sa[0] = AF_INET;
        System.arraycopy(ip4, 0, sa, 4, 4);
        return sa;
    }

    private static byte[] buildSockAddrIn6(byte[] ip6) {
        byte[] sa = new byte[28];
        sa[0] = AF_INET6;
        Arrays.fill(sa, 2, 8, (byte) 0);
        System.arraycopy(ip6, 0, sa, 8, 16);
        return sa;
    }
}
