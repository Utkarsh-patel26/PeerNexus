package com.example.jtorrent.tracker;

import com.example.jtorrent.core.TrackerAnnouncer;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Repeated engine announces in one JVM, driven by the isolated tracker proxy fixture. */
public final class TrackerProxyTrace {
  private TrackerProxyTrace() {
  }

  public static void main(String[] args) throws Exception {
    if (args.length == 1) {
      // Only this disposable JVM trusts the synthetic endpoint. Keep standard hostname verification.
      var anchors = java.security.KeyStore.getInstance("PKCS12");
      anchors.load(null, null);
      try (var certificate = java.nio.file.Files.newInputStream(java.nio.file.Path.of(args[0]))) {
        anchors.setCertificateEntry("fixture", java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(certificate));
      }
      var trust = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
      trust.init(anchors);
      var context = javax.net.ssl.SSLContext.getInstance("TLS");
      context.init(null, trust.getTrustManagers(), null);
      javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(context.getSocketFactory());
    }
    try {
      java.net.InetAddress.getByName("control.invalid");
      throw new AssertionError("Unexpected control resolution");
    } catch (java.net.UnknownHostException expected) {
      if (TraceResolver.queries.getAndSet(0) != 1) {
        throw new AssertionError("Trace resolver was not installed");
      }
    }
    var transport = TrackerAnnouncer.defaultTransport();
    var request = new AnnounceRequest(new byte[20], new byte[20], 6881, 0, 0, 1, AnnounceRequest.Event.STARTED);
    try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
      for (String url; (url = input.readLine()) != null;) {
        String result;
        try {
          result = "interval " + transport.announce(url, request).interval();
        } catch (TrackerException failure) {
          result = failure.getMessage();
        }
        if (TraceResolver.queries.get() != 0) {
          throw new AssertionError("Unexpected local resolver call");
        }
        System.out.println(result);
      }
    }
  }
}
