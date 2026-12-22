package com.example.jtorrent.tracker;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/** Registered only by the isolated proxy trace. Never forwards a query to the host resolver. */
public final class TraceResolver extends InetAddressResolverProvider {
  static final AtomicInteger queries = new AtomicInteger();

  @Override
  public String name() {
    return "isolated-tracker-trace";
  }

  @Override
  public InetAddressResolver get(Configuration configuration) {
    return new InetAddressResolver() {
      @Override
      public Stream<InetAddress> lookupByName(String host, LookupPolicy policy) throws UnknownHostException {
        queries.incrementAndGet();
        throw new UnknownHostException();
      }

      @Override
      public String lookupByAddress(byte[] address) throws UnknownHostException {
        queries.incrementAndGet();
        throw new UnknownHostException();
      }
    };
  }
}
