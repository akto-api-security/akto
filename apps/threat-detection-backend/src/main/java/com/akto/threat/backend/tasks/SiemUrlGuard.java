package com.akto.threat.backend.tasks;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import okhttp3.Dns;
import okhttp3.HttpUrl;

/**
 * Decides which addresses Akto's servers may call with a customer-supplied SIEM URL. Private networks are refused
 * unless SIEM_ALLOW_PRIVATE_HOSTS=true (self-hosted Akto); this machine, link-local and cloud metadata always are.
 */
class SiemUrlGuard {

  // metadata services that are not link-local: Alibaba Cloud, and AWS over IPv6
  private static final List<InetAddress> METADATA = Arrays.asList(literal("100.100.100.200"), literal("fd00:ec2::254"));

  private final boolean allowPrivate;

  SiemUrlGuard(boolean allowPrivate) {
    this.allowPrivate = allowPrivate;
  }

  static SiemUrlGuard fromEnv() {
    return new SiemUrlGuard(Boolean.parseBoolean(System.getenv("SIEM_ALLOW_PRIVATE_HOSTS")));
  }

  /** Null if the URL may be called, else why not. */
  String reject(String url) {
    HttpUrl parsed = url == null ? null : HttpUrl.parse(url);
    if (parsed == null || !parsed.isHttps()) return "A valid https:// URL is required";
    if (!parsed.username().isEmpty() || !parsed.password().isEmpty() || parsed.query() != null || parsed.fragment() != null) {
      return "The URL must not contain a username, password, query or fragment";
    }
    try {
      for (InetAddress address : InetAddress.getAllByName(parsed.host())) {
        if (blocked(address)) return "This address is not allowed: " + parsed.host();
      }
      return null;
    } catch (UnknownHostException e) {
      return "Could not resolve host " + parsed.host();
    }
  }

  /** Checks again at connect time, so a name can't change its address after reject() passed it. */
  Dns dnsFor(String targetHost) {
    return hostname -> {
      List<InetAddress> addresses = Dns.SYSTEM.lookup(hostname);
      // only the target: the other name looked up here is a proxy, which may well be private
      if (hostname.equalsIgnoreCase(targetHost) && addresses.stream().anyMatch(this::blocked)) {
        throw new UnknownHostException("This address is not allowed: " + hostname);
      }
      return addresses;
    };
  }

  boolean blocked(InetAddress address) {
    if (address.isLoopbackAddress() || address.isAnyLocalAddress() || address.isLinkLocalAddress()
        || address.isMulticastAddress() || METADATA.contains(address)) {
      return true;
    }
    return !allowPrivate && isPrivate(address);
  }

  private static boolean isPrivate(InetAddress address) {
    if (address.isSiteLocalAddress()) return true;
    byte[] bytes = address.getAddress();
    int first = bytes[0] & 0xff;
    if (bytes.length == 16) return (first & 0xfe) == 0xfc; // IPv6 unique local, fc00::/7
    int second = bytes[1] & 0xff;
    return first == 0 || first == 100 && second >= 64 && second < 128; // "this network" and carrier-grade NAT
  }

  private static InetAddress literal(String address) {
    try {
      return InetAddress.getByName(address);
    } catch (UnknownHostException e) {
      throw new IllegalStateException(e);
    }
  }
}
