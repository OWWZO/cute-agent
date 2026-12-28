package org.wwz.ai.infrastructure.hotspot.source;

import okhttp3.Dns;
import org.wwz.ai.domain.agent.security.OutboundUrlGuard.HostResolver;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 热点抓取统一出站校验：默认复用仓库已有的公网 SSRF 规则，只对显式私网信源白名单放行。
 */
public final class OutboundUrlGuard {

    private final Set<String> privateHosts;
    private final HostResolver resolver;

    public OutboundUrlGuard() {
        this(Set.of(), InetAddress::getAllByName);
    }

    public OutboundUrlGuard(Set<String> privateHosts) {
        this(privateHosts, InetAddress::getAllByName);
    }

    OutboundUrlGuard(Set<String> privateHosts, HostResolver resolver) {
        this.privateHosts = privateHosts == null ? Set.of() : privateHosts.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(value -> value.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        this.resolver = resolver;
    }

    public Validated resolve(String rawUrl, Set<String> extraPrivateHosts) {
        URI uri = org.wwz.ai.domain.agent.security.OutboundUrlGuard.parseHttpUri(rawUrl);
        String host = normalizeHost(uri.getHost());
        if (allowsPrivate(host, extraPrivateHosts)) {
            try {
                InetAddress[] resolved = resolver.resolve(host);
                if (resolved == null || resolved.length == 0) {
                    throw new IllegalArgumentException("目标域名无法解析: " + host);
                }
                return new Validated(uri, host, List.of(resolved));
            } catch (UnknownHostException e) {
                throw new IllegalArgumentException("目标域名无法解析: " + host, e);
            }
        }
        org.wwz.ai.domain.agent.security.OutboundUrlGuard.ValidatedHttpUrl checked =
                org.wwz.ai.domain.agent.security.OutboundUrlGuard.resolveHttpUrl(rawUrl, resolver);
        return new Validated(checked.uri(), checked.host(), checked.addresses());
    }

    public boolean allowsPrivate(String host, Set<String> extraPrivateHosts) {
        String normalized = normalizeHost(host);
        if (matches(normalized, privateHosts)) {
            return true;
        }
        return extraPrivateHosts != null && extraPrivateHosts.stream()
                .map(value -> normalizeHost(value))
                .anyMatch(pattern -> matches(normalized, Set.of(pattern)));
    }

    public Dns pinnedDns(Validated target) {
        return pinnedDns(target, null);
    }

    public Dns pinnedDns(Validated target, String additionalHost) {
        return hostname -> {
            String normalized = normalizeHost(hostname);
            if (target.host().equals(normalized)) {
                return Arrays.asList(target.addresses().toArray(InetAddress[]::new));
            }
            if (additionalHost != null && normalizeHost(additionalHost).equals(normalized)) {
                InetAddress[] resolved = resolver.resolve(hostname);
                if (resolved == null || resolved.length == 0) {
                    throw new UnknownHostException(hostname);
                }
                return Arrays.asList(resolved);
            }
            throw new UnknownHostException(hostname);
        };
    }

    private static boolean matches(String host, Set<String> patterns) {
        for (String pattern : patterns) {
            if (pattern.equals("*") || host.equals(pattern)) {
                return true;
            }
            if (pattern.startsWith("*.") && host.endsWith(pattern.substring(1))) {
                return true;
            }
            if (pattern.endsWith(".*") && host.startsWith(pattern.substring(0, pattern.length() - 1))) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeHost(String host) {
        String value = host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("[") && value.endsWith("]") && value.length() > 1) {
            value = value.substring(1, value.length() - 1);
        }
        while (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    public record Validated(URI uri, String host, List<InetAddress> addresses) {
    }
}
