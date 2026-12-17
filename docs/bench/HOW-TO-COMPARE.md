# How to compare PeerNexus with another client on your own network

The numbers in `PERF_STATUS.md` come from `scripts/bench/native.py`: both clients on the same computer, one after the other, on
the computer's own network (no container, no extra NAT). This page shows how to run the same test, and how to put Tixati or any
other client next to it by hand.

## 1. PeerNexus against qBittorrent (automatic)

Needs Python 3.9+ with `pip install psutil`, Java 21, `target/peernexus.jar` (`mvn package -DskipTests`), and qBittorrent installed.

```
python scripts/bench/native.py ^
  --jar target/peernexus.jar ^
  --qbittorrent "C:/Program Files/qBittorrent/qbittorrent.exe" ^
  --torrent docs/bench/torrents/ubuntu-24.04.5-live-server-amd64.iso.torrent ^
  --runs 3 --seconds 120 --out docs/bench/runs/my-run
python scripts/bench/summarize.py docs/bench/runs/my-run
```

Every run starts both clients cold: a new profile and an empty download folder. Add `--jfr` to record a Java Flight Recorder profile of each
PeerNexus run (open the `.jfr` file in JDK Mission Control). Use only legal public torrents (Ubuntu, Debian, Fedora ISOs).

Rules that make the result fair:

- one client at a time; close browsers, other downloads and video calls
- the same torrent, the same minute of the day, the same cable or wifi; do the three runs of each client interleaved (the script does)
- the first run of a day pays for cold caches (DNS, the router's NAT table): throw away nothing, but look at all three
- if the numbers of the three runs differ by more than 30 %, the link was busy: repeat

## 2. Another client (Tixati, Spider and so on), by hand

1. Install it, open a fresh profile (or a second user account) and set the same download folder on the same disk as PeerNexus uses.
2. Start `peernexus bench` and the other client **one after the other**, never together:
   `java -jar target/peernexus.jar bench docs/bench/torrents/ubuntu-24.04.5-live-server-amd64.iso.torrent --seconds 120 --csv pn.csv --timeline pn-timeline.csv -o dl -c cfg/config.json`
3. For the other client, write down at these moments after adding the torrent: 5, 10, 30 and 60 seconds
   - how many peers it shows as connected (not "in the swarm")
   - the download rate it shows
   - when the first byte and the first complete piece arrived
   - the CPU and memory in the Task Manager (the client's process, and its children) at 30 and 90 seconds
   - the total downloaded at 120 seconds
4. Put the figures in a table like the one `summarize.py` prints (a row per metric, a column per client) and note the client's version.

## 3. How to read the table

| Row | What it tells you |
|---|---|
| Time to first peer / first piece | how fast the client finds and uses the swarm; trackers and DHT both matter |
| Peers at 10, 30, 60 s | connections made, not peers known |
| Rate at 30 and 60 s | the link's ceiling if two clients show the same figure: then the link is the limit, not the client |
| Downloaded in the window | the number that matters to a person |
| CPU mean, memory peak | what the client costs while it does that |

If both clients reach the same rate, compare CPU and memory; that is where the difference shows.
