package com.example.jtorrent.share;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A share as "My shares" shows it.
 *
 * @param infoHash the share's id (info hash in hex)
 * @param name the file or folder name
 * @param path where it is
 * @param status where it is in its life
 * @param totalBytes its size
 * @param peers the connected peers
 * @param uploadRate bytes per second going out now
 * @param totalUploaded bytes sent since it was started
 * @param copiesDistributed how many connected peers hold all of it
 * @param finishedCount how many peers have been seen holding all of it, however long they stayed
 * @param availability the fewest peers holding any one piece (0: some piece is only here)
 * @param safeToGoOffline whether a whole copy exists elsewhere
 * @param terms when it stops by itself
 * @param privateShare whether the content is shared encrypted
 */
public record ShareInfo(String infoHash, String name, String path, ShareStatus status, long totalBytes,
    List<Peer> peers, double uploadRate, long totalUploaded, int copiesDistributed, int finishedCount,
    int availability, boolean safeToGoOffline, ShareTerms terms, boolean privateShare) {

  /**
   * One connected peer.
   *
   * @param address its address
   * @param via how it is reached (LAN, direct IPv6, direct IPv4, punched, relay)
   * @param uploadRate bytes per second going to it
   * @param percent how much of the share it holds, 0 to 100
   */
  public record Peer(String address, String via, double uploadRate, int percent) {
  }

  static String endpoint(java.net.InetSocketAddress address) {
    String host = address.isUnresolved() ? address.getHostString() : address.getAddress().getHostAddress();
    return (host.contains(":") ? "[" + host + "]" : host) + ":" + address.getPort();
  }

  /**
   * The share as a JSON-ready tree.
   *
   * @return nested maps and lists
   */
  public Map<String, Object> toJson() {
    Map<String, Object> json = new LinkedHashMap<>();
    json.put("id", infoHash);
    json.put("name", name);
    json.put("path", path);
    json.put("status", status.name());
    json.put("totalBytes", totalBytes);
    json.put("uploadRate", uploadRate);
    json.put("totalUploaded", totalUploaded);
    json.put("copiesDistributed", copiesDistributed);
    json.put("finishedCount", finishedCount);
    json.put("availability", availability);
    json.put("safeToGoOffline", safeToGoOffline);
    json.put("private", privateShare);
    json.put("expiresAt", terms.expiresAt() == null ? null : terms.expiresAt().toString());
    json.put("maxCopies", terms.maxCopies());
    List<Object> list = new java.util.ArrayList<>();
    for (Peer peer : peers) {
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("address", peer.address());
      entry.put("via", peer.via());
      entry.put("uploadRate", peer.uploadRate());
      entry.put("percent", peer.percent());
      list.add(entry);
    }
    json.put("peers", list);
    return json;
  }
}
