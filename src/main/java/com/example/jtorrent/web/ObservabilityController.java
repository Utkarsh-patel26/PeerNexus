package com.example.jtorrent.web;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.DiagnosticReport;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.logging.PerformanceMetrics;
import com.sun.net.httpserver.HttpExchange;

/** {@code GET /api/metrics} (JSON, or Prometheus text when text/plain is accepted) and {@code GET /api/diagnostics}. */
public class ObservabilityController {

  private static final String TEXT = "text/plain; version=0.0.4; charset=utf-8";

  private final TorrentSessionManager sessionManager;
  private final Config config;
  private final PerformanceMetrics metrics;

  /**
   * Create the controller.
   *
   * @param sessionManager the running torrents
   * @param config settings in effect
   * @param metrics the counters to serve
   */
  public ObservabilityController(TorrentSessionManager sessionManager, Config config, PerformanceMetrics metrics) {
    this.sessionManager = sessionManager;
    this.config = config;
    this.metrics = metrics;
  }

  /**
   * Serve the metrics.
   *
   * @param exchange the request (its Accept header picks the format)
   * @return the body
   */
  public String metrics(HttpExchange exchange) {
    DiagnosticReport.refreshGauges(sessionManager, metrics);
    String accept = exchange.getRequestHeaders().getFirst("Accept");
    if (accept != null && accept.contains("text/plain")) {
      exchange.getResponseHeaders().set("Content-Type", TEXT);
      return metrics.toPrometheus();
    }
    return JsonResponse.success(metrics.toMap());
  }

  /**
   * Serve the diagnostic dump as text.
   *
   * @param exchange the request
   * @return the dump
   */
  public String diagnostics(HttpExchange exchange) {
    exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
    return DiagnosticReport.render("api-requested", sessionManager, config, metrics, Logger.getLogFile(),
        System::getProperty);
  }
}
