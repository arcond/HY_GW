package com.groupware.authz.security;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * IP 리터럴과 CIDR 목록을 비교한다.
 * - 호스트명은 DNS 조회 없이 무효값으로 처리한다 (헤더 값으로 DNS를 유발하지 않기 위함).
 */
public final class IpCidrMatcher {

    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern IPV6 = Pattern.compile("^[0-9A-Fa-f:.]+$");

    private record Cidr(byte[] network, int prefix) {}

    private final List<Cidr> cidrs;

    private IpCidrMatcher(List<Cidr> cidrs) {
        this.cidrs = cidrs;
    }

    /** "10.0.0.0/8,192.168.1.10" 형식의 쉼표 구분 목록을 파싱한다. 잘못된 항목은 기동 시 예외로 알린다. */
    public static IpCidrMatcher parse(String csv) {
        List<Cidr> list = new ArrayList<>();
        if (csv != null) {
            for (String raw : csv.split(",")) {
                String entry = raw.trim();
                if (entry.isEmpty()) continue;
                String[] parts = entry.split("/", 2);
                byte[] addr = toBytes(parts[0].trim());
                if (addr == null) {
                    throw new IllegalArgumentException("잘못된 CIDR 설정값: " + entry);
                }
                int prefix = parts.length == 2 ? Integer.parseInt(parts[1].trim()) : addr.length * 8;
                if (prefix < 0 || prefix > addr.length * 8) {
                    throw new IllegalArgumentException("잘못된 CIDR 접두 길이: " + entry);
                }
                list.add(new Cidr(addr, prefix));
            }
        }
        return new IpCidrMatcher(List.copyOf(list));
    }

    public boolean isEmpty() {
        return cidrs.isEmpty();
    }

    public boolean matches(String ip) {
        byte[] addr = toBytes(ip);
        if (addr == null) return false;
        for (Cidr c : cidrs) {
            if (c.network().length == addr.length && prefixEquals(c.network(), addr, c.prefix())) {
                return true;
            }
        }
        return false;
    }

    /** IP 리터럴만 바이트로 변환한다. 리터럴이 아니면 null. */
    public static byte[] toBytes(String ip) {
        if (ip == null) return null;
        String s = ip.trim();
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length() - 1);
        int zone = s.indexOf('%');
        if (zone >= 0) s = s.substring(0, zone);
        boolean v4 = IPV4.matcher(s).matches();
        boolean v6 = !v4 && s.contains(":") && IPV6.matcher(s).matches();
        if (!v4 && !v6) return null;
        if (v4 && Arrays.stream(s.split("\\.")).anyMatch(o -> Integer.parseInt(o) > 255)) return null;
        try {
            byte[] bytes = InetAddress.getByName(s).getAddress();
            // IPv4-mapped IPv6(::ffff:a.b.c.d)는 IPv4로 정규화
            if (bytes.length == 16 && isV4Mapped(bytes)) return Arrays.copyOfRange(bytes, 12, 16);
            return bytes;
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean isIpLiteral(String ip) {
        return toBytes(ip) != null;
    }

    private static boolean isV4Mapped(byte[] b) {
        for (int i = 0; i < 10; i++) if (b[i] != 0) return false;
        return (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff;
    }

    private static boolean prefixEquals(byte[] net, byte[] addr, int prefix) {
        int fullBytes = prefix / 8;
        for (int i = 0; i < fullBytes; i++) if (net[i] != addr[i]) return false;
        int rem = prefix % 8;
        if (rem == 0) return true;
        int mask = (0xff << (8 - rem)) & 0xff;
        return (net[fullBytes] & mask) == (addr[fullBytes] & mask);
    }
}
